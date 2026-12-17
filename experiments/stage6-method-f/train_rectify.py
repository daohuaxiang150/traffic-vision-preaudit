"""方法 F Phase 2：轻量四角点矫正模型训练。

要点：
- 标签顺序只在 prepare 阶段用 order_points 定死一次；本脚本的增强
  （旋转 ±35°、透视抖动）一律用同一变换矩阵搬运 4 个有序点，
  绝不二次调用 order_points（用户 2026-12-04 关键提醒：>±45° 会 90° 跳变）。
- 几何变换边缘填充恒为灰边 114（BORDER_CONSTANT）。
- 模拟 YOLOX 裁剪：变换后 GT bbox 每边外扩 0.02~0.22 随机 + 中心 ±8% 偏移；
  角点标签按裁剪框归一化，允许轻微超出 [0,1]，不 clip。
- 选优（黄金标准）：每 5 轮在 manifest val 上用真实检测框跑端到端
  （预测角点 -> warp 256x80 -> 冻结 plate_rec.onnx），按整牌精确率存 best。
"""
from __future__ import annotations

import argparse
import json
import math
import sys
import time
from pathlib import Path

import cv2
import numpy as np
import torch
import torch.nn as nn
from torch.utils.data import DataLoader, Dataset, WeightedRandomSampler, get_worker_info

sys.path.insert(0, str(Path(__file__).resolve().parent))
from rect_common import GRAY, gate_ok, resolve_workspace_root, warp_to_plate  # noqa: E402

INPUT = 128


# ---------------- 模型 ----------------
def build_model():
    class DSBlock(nn.Module):
        def __init__(self, cin, cout, stride):
            super().__init__()
            self.dw = nn.Conv2d(cin, cin, 3, stride, 1, groups=cin, bias=False)
            self.bn1 = nn.BatchNorm2d(cin)
            self.pw = nn.Conv2d(cin, cout, 1, 1, 0, bias=False)
            self.bn2 = nn.BatchNorm2d(cout)
            self.act = nn.SiLU(inplace=True)

        def forward(self, x):
            return self.act(self.bn2(self.pw(self.act(self.bn1(self.dw(x))))))

    class PlateRectifier(nn.Module):
        def __init__(self):
            super().__init__()
            xs = torch.linspace(-1, 1, INPUT).view(1, 1, 1, INPUT).expand(1, 1, INPUT, INPUT)
            ys = torch.linspace(-1, 1, INPUT).view(1, 1, INPUT, 1).expand(1, 1, INPUT, INPUT)
            self.register_buffer("xs", xs.contiguous())
            self.register_buffer("ys", ys.contiguous())
            self.stem = nn.Sequential(
                nn.Conv2d(5, 32, 3, 2, 1, bias=False), nn.BatchNorm2d(32), nn.SiLU(inplace=True)
            )  # 128 -> 64
            self.b1 = DSBlock(32, 48, 2)  # 32
            self.b2 = DSBlock(48, 64, 2)  # 16
            self.b3 = DSBlock(64, 96, 2)  # 8
            self.b4 = DSBlock(96, 128, 2)  # 4（保留 4x4 空间网格，拒绝 GAP）
            self.reduce = nn.Sequential(
                nn.Conv2d(128, 64, 1, bias=False), nn.BatchNorm2d(64), nn.SiLU(inplace=True)
            )
            self.head = nn.Sequential(
                nn.Flatten(), nn.Linear(64 * 16, 96), nn.SiLU(inplace=True), nn.Linear(96, 8)
            )
            nn.init.zeros_(self.head[-1].weight)
            with torch.no_grad():
                self.head[-1].bias.copy_(
                    torch.tensor([0.12, 0.30, 0.88, 0.30, 0.88, 0.70, 0.12, 0.70])
                )

        def forward(self, x):
            b = x.size(0)
            x = torch.cat([x, self.xs.expand(b, -1, -1, -1), self.ys.expand(b, -1, -1, -1)], 1)
            x = self.stem(x)
            x = self.b1(x)
            x = self.b2(x)
            x = self.b3(x)
            x = self.b4(x)
            x = self.reduce(x)
            return self.head(x)

    return PlateRectifier()


def wing_loss(pred, target, w=10.0, eps=2.0):
    """Wing loss（像素单位，输入为归一化坐标时先乘 INPUT）。"""
    err = (pred - target).abs() * INPUT
    c = w - w * math.log(1 + w / eps)
    return torch.where(err < w, w * torch.log1p(err / eps), err - c).mean()


# ---------------- 数据与增强 ----------------
def crop_with_pad(img, x1, y1, cw, ch):
    """以 (x1,y1) 为左上、cw x ch 的裁剪，出界部分填灰 114。"""
    x1i, y1i = int(math.floor(x1)), int(math.floor(y1))
    x2i = max(x1i + 1, int(math.ceil(x1 + cw)))
    y2i = max(y1i + 1, int(math.ceil(y1 + ch)))
    actual_w = x2i - x1i
    actual_h = y2i - y1i
    canvas = np.full((actual_h, actual_w, 3), 114, dtype=np.uint8)
    sx1, sy1 = max(0, x1i), max(0, y1i)
    sx2, sy2 = min(img.shape[1], x2i), min(img.shape[0], y2i)
    if sx2 > sx1 and sy2 > sy1:
        canvas[sy1 - y1i : sy2 - y1i, sx1 - x1i : sx2 - x1i] = img[sy1:sy2, sx1:sx2]
    return canvas, x1i, y1i, actual_w, actual_h


def augment_sample(img, verts, rng):
    """img: 正方形缓存图；verts: (4,2) 有序角点（缓存坐标）。返回 (128x128 BGR 图, 归一化角点)。"""
    s = img.shape[0]
    # 旋转 ±35°（矩阵搬运有序点，禁止重排）
    ang = rng.uniform(-35, 35)
    m = cv2.getRotationMatrix2D((s / 2, s / 2), ang, 1.0)
    img = cv2.warpAffine(
        img,
        m,
        (s, s),
        flags=cv2.INTER_LINEAR,
        borderMode=cv2.BORDER_CONSTANT,
        borderValue=GRAY,
    )
    verts = verts @ m[:, :2].T + m[:, 2]
    # 轻微透视抖动
    src = np.array([[0, 0], [s - 1, 0], [s - 1, s - 1], [0, s - 1]], dtype=np.float32)
    dst = src + rng.uniform(-0.05 * s, 0.05 * s, src.shape).astype(np.float32)
    mp = cv2.getPerspectiveTransform(src, dst)
    img = cv2.warpPerspective(
        img,
        mp,
        (s, s),
        flags=cv2.INTER_LINEAR,
        borderMode=cv2.BORDER_CONSTANT,
        borderValue=GRAY,
    )
    verts = cv2.perspectiveTransform(verts.reshape(1, -1, 2).astype(np.float32), mp).reshape(4, 2)
    # 光度/质量增强
    if rng.random() < 0.5:
        alpha = rng.uniform(0.7, 1.3)
        beta = rng.uniform(-25, 25)
        img = cv2.convertScaleAbs(img, alpha=alpha, beta=beta)
    if rng.random() < 0.15:
        k = int(rng.integers(0, 2)) * 2 + 3
        img = cv2.GaussianBlur(img, (k, k), 0)
    if rng.random() < 0.10:
        small = cv2.resize(img, (max(1, s // 2), max(1, s // 2)), interpolation=cv2.INTER_AREA)
        img = cv2.resize(small, (s, s), interpolation=cv2.INTER_LINEAR)
    if rng.random() < 0.10:
        noise = rng.normal(0, 6, img.shape)
        img = np.clip(img.astype(np.float32) + noise, 0, 255).astype(np.uint8)
    # 模拟 YOLOX 裁剪框（每边外扩抖动 + 中心偏移）
    x1, y1 = verts.min(axis=0)
    x2, y2 = verts.max(axis=0)
    bw, bh = max(x2 - x1, 4.0), max(y2 - y1, 4.0)
    ex = rng.uniform(0.02, 0.22)
    ey = rng.uniform(0.02, 0.22)
    cw, ch = bw * (1 + 2 * ex), bh * (1 + 2 * ey)
    cx = (x1 + x2) / 2 + rng.uniform(-0.08, 0.08) * bw
    cy = (y1 + y2) / 2 + rng.uniform(-0.08, 0.08) * bh
    ox, oy = cx - cw / 2, cy - ch / 2
    crop, x1i, y1i, actual_w, actual_h = crop_with_pad(img, ox, oy, cw, ch)
    pts = (verts - np.array([x1i, y1i], dtype=np.float64)) / np.array(
        [float(actual_w), float(actual_h)], dtype=np.float64
    )
    crop = cv2.resize(crop, (INPUT, INPUT), interpolation=cv2.INTER_LINEAR)
    return crop, pts.astype(np.float32)


class RectDataset:
    def __init__(self, data_dir: Path):
        self.dir = data_dir
        with open(data_dir / "labels.jsonl", encoding="utf-8") as f:
            self.rows = [json.loads(line) for line in f if line.strip()]
        self.weights = [r.get("weight", 1) for r in self.rows]

    def __len__(self):
        return len(self.rows)

    def get(self, idx, rng):
        r = self.rows[idx]
        img_path = self.dir / r["img"]
        img = cv2.imread(str(img_path), cv2.IMREAD_COLOR)
        if img is None:
            raise FileNotFoundError(f"Failed to read cached image: {img_path}")
        verts = np.array(r["verts"], dtype=np.float64)
        crop, pts = augment_sample(img, verts, rng)
        rgb = cv2.cvtColor(crop, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        tensor = (rgb - 0.5) / 0.5
        return np.ascontiguousarray(tensor.transpose(2, 0, 1), dtype=np.float32), pts


class RectTorchDataset(Dataset):
    """模块级定义，保证 DataLoader 多进程 worker 可用。"""

    def __init__(self, base: RectDataset, seed: int = 42):
        self.base = base
        self.seed = int(seed)
        self._call_counts: dict[int, int] = {}

    def __len__(self):
        return len(self.base)

    def __getitem__(self, idx):
        worker_info = get_worker_info()
        worker_id = worker_info.id if worker_info is not None else 0
        call_n = self._call_counts.get(idx, 0)
        self._call_counts[idx] = call_n + 1
        seq = np.random.SeedSequence([self.seed, worker_id, int(idx), call_n])
        rng = np.random.default_rng(seq)
        x, y = self.base.get(idx, rng)
        return torch.from_numpy(x), torch.from_numpy(y).reshape(-1)


# ---------------- 端到端 val 选优 ----------------
def build_val_cache(args, out_dir: Path):
    """跑一次检测器，缓存 manifest val 的真实检测框 + GT 文本。"""
    cache = out_dir / "val_boxes.json"
    if cache.exists():
        return [tuple(x) for x in json.loads(cache.read_text(encoding="utf-8"))]
    sys.path.insert(0, args.eval_pkg)
    from ablation_ocr import PLATE_CLASS_ID, YoloxOnnxDetector, decode_ccpd_plate

    det = YoloxOnnxDetector(
        Path(args.detector_onnx),
        conf_threshold=0.35,
        nms_threshold=0.45,
        device="cpu",
    )
    val_dir = Path(args.sampled_dir) / "val" / "images"
    items = []
    for fp in sorted(val_dir.iterdir()):
        plate, _ = decode_ccpd_plate(fp.name)
        if plate is None:
            continue
        img = cv2.imread(str(fp), cv2.IMREAD_COLOR)
        if img is None:
            continue
        boxes = [b for b in det.detect(img) if b.class_id == PLATE_CLASS_ID]
        if not boxes:
            continue
        b = max(boxes, key=lambda z: z.confidence)
        items.append((str(fp), [b.x1, b.y1, b.x2, b.y2], plate))
    cache.write_text(json.dumps(items, ensure_ascii=False), encoding="utf-8")
    print(f"[trainF] val 检测框缓存: {len(items)} 张")
    return items


def eval_end_to_end(model, val_items, args, device, rec=None):
    sys.path.insert(0, args.eval_pkg)
    sys.path.insert(0, args.lpr_output)
    from ablation_ocr import DetectionBox, crop_expanded_box

    if rec is None:
        from plate_rec_infer import PlateRecognizer

        rec_cfg = str(Path(args.rec_onnx).with_name("plate_rec_config.json"))
        rec = PlateRecognizer(args.rec_onnx, rec_cfg)
    model.eval()
    ok = total = 0
    with torch.no_grad():
        for path, box, gt in val_items:
            img = cv2.imread(path, cv2.IMREAD_COLOR)
            if img is None:
                continue
            det_box = DetectionBox(*box, class_id=1, confidence=1.0)
            crop = crop_expanded_box(img, det_box, expand=0.10)
            if crop is None:
                continue
            total += 1
            resized = cv2.resize(crop, (INPUT, INPUT))
            rgb = cv2.cvtColor(resized, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
            arr = np.ascontiguousarray(((rgb - 0.5) / 0.5).transpose(2, 0, 1)[None])
            t = torch.from_numpy(arr).to(device)
            pred = model(t)[0].cpu().numpy().reshape(4, 2)
            if gate_ok(pred, crop.shape[1], crop.shape[0]):
                pts_px = pred * np.array([crop.shape[1], crop.shape[0]], dtype=np.float32)
                fed = warp_to_plate(crop, pts_px.astype(np.float32))
            else:
                fed = crop
            text, _conf = rec.predict(fed)
            ok += int(text == gt)
    model.train()
    return ok / max(total, 1), total


# ---------------- 主流程 ----------------
def main() -> int:
    ws = resolve_workspace_root()
    ap = argparse.ArgumentParser()
    ap.add_argument("--data-dir", default=f"{ws}/lpr_rect_data")
    ap.add_argument("--out-dir", default=f"{ws}/lpr_rect_output")
    ap.add_argument("--eval-pkg", default=f"{ws}/stage6/eval-pkg")
    ap.add_argument("--sampled-dir", default=f"{ws}/datasets/CCPD2019/sampled")
    ap.add_argument("--detector-onnx", default=f"{ws}/stage6/exports/ccpd_yolox_s.onnx")
    ap.add_argument("--rec-onnx", default=f"{ws}/lpr_rec_output/plate_rec.onnx")
    ap.add_argument("--lpr-output", default=f"{ws}/lpr_rec_output")
    ap.add_argument("--epochs", type=int, default=45)
    ap.add_argument("--eval-every", type=int, default=5)
    ap.add_argument("--early-stop-patience", type=int, default=0)
    ap.add_argument("--batch", type=int, default=256)
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    torch.manual_seed(args.seed)
    np.random.seed(args.seed)
    device = "cuda" if torch.cuda.is_available() else "cpu"
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    base = RectDataset(Path(args.data_dir))
    print(f"[trainF] 训练样本 {len(base)}，device={device}")

    sampler_gen = torch.Generator().manual_seed(args.seed)
    sampler = WeightedRandomSampler(
        base.weights,
        num_samples=len(base),
        replacement=True,
        generator=sampler_gen,
    )
    loader = DataLoader(
        RectTorchDataset(base, seed=args.seed),
        batch_size=args.batch,
        sampler=sampler,
        num_workers=args.workers,
        drop_last=True,
        persistent_workers=args.workers > 0,
    )

    model = build_model().to(device)
    n_params = sum(p.numel() for p in model.parameters())
    print(f"[trainF] 参数量 {n_params}（约 {n_params * 4 / 1e6:.2f} MB FP32）")
    with torch.no_grad():
        dummy = torch.zeros(2, 3, INPUT, INPUT, device=device)
        out = model(dummy)
        assert out.shape == (2, 8), f"形状断言失败: {tuple(out.shape)} != (2, 8)"
        print(f"[trainF] 形状断言通过: logits {tuple(out.shape)}")
        _l = wing_loss(out, torch.zeros(2, 8, device=device))
        assert torch.isfinite(_l), "wing_loss 自检失败"
        print(f"[trainF] wing_loss 自检通过: {_l.item():.2f}")

    val_items = build_val_cache(args, out_dir)
    sys.path.insert(0, args.lpr_output)
    from plate_rec_infer import PlateRecognizer

    rec_cfg = str(Path(args.rec_onnx).with_name("plate_rec_config.json"))
    rec = PlateRecognizer(args.rec_onnx, rec_cfg)

    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=1e-4)
    steps_per_epoch = len(loader)
    total_steps = steps_per_epoch * args.epochs
    warmup = steps_per_epoch * 2

    def lr_at(step):
        if step < warmup:
            return args.lr * (step + 1) / max(warmup, 1)
        p = (step - warmup) / max(total_steps - warmup, 1)
        return 0.5 * args.lr * (1 + math.cos(math.pi * p))

    scaler = torch.amp.GradScaler("cuda", enabled=(device == "cuda"))
    best = -1.0
    no_improve_evals = 0
    step = 0
    for ep in range(1, args.epochs + 1):
        t0 = time.time()
        tot = 0.0
        for x, y in loader:
            for g in opt.param_groups:
                g["lr"] = lr_at(step)
            x, y = x.to(device), y.to(device)
            opt.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", enabled=(device == "cuda")):
                pred = model(x)
                loss = wing_loss(pred, y)
            scaler.scale(loss).backward()
            scaler.step(opt)
            scaler.update()
            tot += float(loss)
            step += 1
        avg_loss = tot / max(steps_per_epoch, 1)
        msg = f"[trainF] epoch {ep}/{args.epochs} loss={avg_loss:.4f} {time.time() - t0:.0f}s"
        should_stop = False
        if ep % args.eval_every == 0 or ep == args.epochs:
            acc, n = eval_end_to_end(model, val_items, args, device, rec=rec)
            msg += f" val_exact={acc:.4f} (n={n})"
            if acc > best:
                best = acc
                no_improve_evals = 0
                torch.save(model.state_dict(), out_dir / "best_rectify.pth")
                msg += " *best"
            else:
                no_improve_evals += 1
                if args.early_stop_patience > 0 and no_improve_evals >= args.early_stop_patience:
                    should_stop = True
                    msg += " [early-stop]"
        print(msg, flush=True)
        if should_stop:
            break

    print(f"[trainF] best val_exact={best:.4f}")

    # ---------- 导出 ONNX + 一致性 ----------
    state_dict = torch.load(
        out_dir / "best_rectify.pth",
        map_location=device,
        weights_only=True,
    )
    model.load_state_dict(state_dict)
    model.eval()
    onnx_path = out_dir / "plate_rectify.onnx"
    dummy = torch.zeros(1, 3, INPUT, INPUT, device=device)
    torch.onnx.export(
        model,
        dummy,
        str(onnx_path),
        input_names=["input"],
        output_names=["coords"],
        opset_version=13,
        dynamo=False,
    )
    import onnxruntime as ort

    so = ort.SessionOptions()
    so.intra_op_num_threads = 1
    so.inter_op_num_threads = 1
    sess = ort.InferenceSession(str(onnx_path), sess_options=so, providers=["CPUExecutionProvider"])
    rng = np.random.default_rng(0)
    max_err = 0.0
    with torch.no_grad():
        for _ in range(100):
            idx = int(rng.integers(0, len(base)))
            x, _y = base.get(idx, np.random.default_rng(int(rng.integers(1 << 30))))
            t = torch.from_numpy(x[None]).to(device)
            a = model(t)[0].cpu().numpy()
            b = sess.run(None, {"input": np.ascontiguousarray(x[None], dtype=np.float32)})[0][0]
            max_err = max(max_err, float(np.abs(a - b).max()))
    print(f"[trainF] ONNX 一致性: max|torch-ort| = {max_err:.2e}（要求 < 1e-4）")
    assert max_err < 1e-4
    cfg = {
        "input": "input [1,3,128,128] RGB (x/255-0.5)/0.5, CoordConv 在模型内部",
        "output": "coords [1,8] 归一化角点 [TL,TR,BR,BL] x,y 交错",
        "warp": "warp_to_plate 256x80 (rect_common)",
        "gate": "gate_ok: 顺时针凸 + 视野边界 + 面积比 0.10~1.20, 不过则直喂识别器",
        "best_val_exact": best,
        "params": n_params,
    }
    (out_dir / "plate_rectify_config.json").write_text(
        json.dumps(cfg, ensure_ascii=False, indent=1),
        encoding="utf-8",
    )
    print(f"[trainF] 导出完成: {onnx_path} ({onnx_path.stat().st_size} 字节)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
