"""方法 F Phase 3：同口径终极评测（test 1,080 张，一次跑齐 E / F / E*）。

- E ：YOLOX 框外扩 0.10 轴对齐裁剪 -> plate_rec.onnx（复核 60.09% 同口径基线）
- F ：同裁剪 -> plate_rectify.onnx 预测角点 -> 几何兜底门 -> warp 256x80 -> plate_rec.onnx
- E*：GT 角点（order_points 仅用于原始图）-> warp 256x80 -> plate_rec.onnx（同 test 集上界）

三者共用同一批检测框、同一识别器、同一 test 集，论文对比严格同分布。
另测单线程 CPU 串联延迟（rectify + warp + rec）与模型体积。
"""
from __future__ import annotations

import argparse
import csv
import json
import sys
import time
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from rect_common import (  # noqa: E402
    gate_ok,
    order_points,
    parse_pool_filename,
    resolve_workspace_root,
    warp_to_plate,
)

INPUT = 128


def levenshtein(a: str, b: str) -> int:
    m, n = len(a), len(b)
    dp = list(range(n + 1))
    for i in range(1, m + 1):
        prev = dp[0]
        dp[0] = i
        for j in range(1, n + 1):
            cur = dp[j]
            dp[j] = min(dp[j] + 1, dp[j - 1] + 1, prev + (a[i - 1] != b[j - 1]))
            prev = cur
    return dp[n]


def char_acc(pred: str, gt: str) -> float:
    return max(0.0, 1.0 - levenshtein(pred, gt) / max(len(gt), len(pred), 1))


class Rectifier:
    def __init__(self, path: str, intra_op_threads: int = 1):
        import onnxruntime as ort

        so = ort.SessionOptions()
        so.intra_op_num_threads = max(1, min(4, int(intra_op_threads)))
        so.inter_op_num_threads = 1
        self.sess = ort.InferenceSession(path, sess_options=so, providers=["CPUExecutionProvider"])
        self.name = self.sess.get_inputs()[0].name

    def predict(self, crop_bgr: np.ndarray) -> np.ndarray:
        resized = cv2.resize(crop_bgr, (INPUT, INPUT))
        rgb = cv2.cvtColor(resized, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0
        x = np.ascontiguousarray(((rgb - 0.5) / 0.5).transpose(2, 0, 1)[None], dtype=np.float32)
        return self.sess.run(None, {self.name: x})[0][0].reshape(4, 2)


def chain_f(rect: Rectifier, rec, crop: np.ndarray):
    """返回 (文本, 是否走了矫正)。门不过则退化直喂（兜底不崩）。"""
    pred = rect.predict(crop)
    if gate_ok(pred, crop.shape[1], crop.shape[0]):
        pts_px = pred * np.array([crop.shape[1], crop.shape[0]], dtype=np.float32)
        text, _ = rec.predict(warp_to_plate(crop, pts_px.astype(np.float32)))
        return text, True
    text, _ = rec.predict(crop)
    return text, False


def _summarize_latency_ms(latencies_sec: list[float], latency_n: int) -> dict[str, object]:
    if len(latencies_sec) > 100:
        sample = np.asarray(latencies_sec[100 : 100 + latency_n], dtype=np.float64) * 1000.0
        warmup_skipped = 100
    elif latencies_sec:
        sample = np.asarray(latencies_sec[:latency_n], dtype=np.float64) * 1000.0
        warmup_skipped = 0
    else:
        return {
            "n": 0,
            "warmup_skipped": 0,
            "mean": None,
            "p50": None,
            "p95": None,
            "p99": None,
            "note": (
                "F 串联实测（rectify 限线程 + warp + rec），不含检测；"
                "rec 会话线程数由外部 PlateRecognizer 控制"
            ),
        }
    p50, p95, p99 = np.percentile(sample, [50, 95, 99])
    return {
        "n": int(sample.size),
        "warmup_skipped": warmup_skipped,
        "mean": float(np.mean(sample)),
        "p50": float(p50),
        "p95": float(p95),
        "p99": float(p99),
        "note": (
            "F 串联实测（rectify 限线程 + warp + rec），不含检测；"
            "rec 会话线程数由外部 PlateRecognizer 控制"
        ),
    }


def main() -> int:
    ws = resolve_workspace_root()
    ap = argparse.ArgumentParser()
    ap.add_argument("--sampled-dir", default=f"{ws}/datasets/CCPD2019/sampled")
    ap.add_argument("--eval-pkg", default=f"{ws}/stage6/eval-pkg")
    ap.add_argument("--lpr-output", default=f"{ws}/lpr_rec_output")
    ap.add_argument("--detector-onnx", default=f"{ws}/stage6/exports/ccpd_yolox_s.onnx")
    ap.add_argument("--rectify-onnx", default=f"{ws}/lpr_rect_output/plate_rectify.onnx")
    ap.add_argument("--out-dir", default=f"{ws}/lpr_rect_output")
    ap.add_argument("--latency-n", type=int, default=1000)
    ap.add_argument("--intra-op-threads", type=int, default=1)
    args = ap.parse_args()

    sys.path.insert(0, args.eval_pkg)
    sys.path.insert(0, args.lpr_output)
    from ablation_ocr import PLATE_CLASS_ID, YoloxOnnxDetector, crop_expanded_box, decode_ccpd_plate
    from plate_rec_infer import PlateRecognizer

    _p = Path(args.lpr_output)
    rec = PlateRecognizer(str(_p / "plate_rec.onnx"), str(_p / "plate_rec_config.json"))
    rect = Rectifier(args.rectify_onnx, intra_op_threads=args.intra_op_threads)
    det = YoloxOnnxDetector(
        Path(args.detector_onnx),
        conf_threshold=0.35,
        nms_threshold=0.45,
        device="cpu",
    )

    subset_of = {}
    manifest_path = Path(args.sampled_dir) / "sample_manifest.csv"
    with open(manifest_path, newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            if row["split"] == "test":
                subset_of[row["filename"]] = row["subset"]

    test_dir = Path(args.sampled_dir) / "test" / "images"
    all_rows = []
    lat = []
    for fp in sorted(test_dir.iterdir()):
        gt, _ = decode_ccpd_plate(fp.name)
        if gt is None:
            continue
        img = cv2.imread(str(fp), cv2.IMREAD_COLOR)
        if img is None:
            continue

        pred_star = None
        parsed = parse_pool_filename(fp.name)
        if parsed is not None:
            _bb, verts = parsed
            warped = warp_to_plate(img, order_points(np.array(verts, dtype=np.float32)))
            pred_star, _ = rec.predict(warped)

        boxes = [b for b in det.detect(img) if b.class_id == PLATE_CLASS_ID]
        crop = None
        if boxes:
            box = max(boxes, key=lambda z: z.confidence)
            crop = crop_expanded_box(img, box, expand=0.10)

        if crop is None:
            all_rows.append(
                {
                    "file": fp.name,
                    "subset": subset_of.get(fp.name, "?"),
                    "gt": gt,
                    "detected": False,
                    "E": "",
                    "F": "",
                    "F_rectified": False,
                    "Estar": pred_star,
                }
            )
            continue

        pred_e, _ = rec.predict(crop)
        t0 = time.perf_counter()
        pred_f, used_rect = chain_f(rect, rec, crop)
        lat.append(time.perf_counter() - t0)
        all_rows.append(
            {
                "file": fp.name,
                "subset": subset_of.get(fp.name, "?"),
                "gt": gt,
                "detected": True,
                "E": pred_e,
                "F": pred_f,
                "F_rectified": used_rect,
                "Estar": pred_star,
            }
        )

    detected_rows = [r for r in all_rows if r["detected"]]

    def summ(rs, key):
        rs = [r for r in rs if r.get(key) is not None]
        if not rs:
            return {"n": 0, "exact": 0.0, "char_acc": 0.0}
        return {
            "n": len(rs),
            "exact": float(np.mean([r[key] == r["gt"] for r in rs])),
            "char_acc": float(np.mean([char_acc(r[key], r["gt"]) for r in rs])),
        }

    n_all = len(all_rows)
    n_det = len(detected_rows)
    report = {
        "n": n_det,
        "n_all": n_all,
        "n_detected": n_det,
        "missed_detections": n_all - n_det,
        "detection_rate": (n_det / n_all) if n_all else 0.0,
        "E": summ(detected_rows, "E"),
        "F": summ(detected_rows, "F"),
        "Estar": summ(detected_rows, "Estar"),
        "detected_only": {
            "n": n_det,
            "E": summ(detected_rows, "E"),
            "F": summ(detected_rows, "F"),
            "Estar": summ(detected_rows, "Estar"),
        },
        "all_samples": {
            "n": n_all,
            "E": summ(all_rows, "E"),
            "F": summ(all_rows, "F"),
            "Estar": summ(all_rows, "Estar"),
        },
        "F_rectified_rate": (
            float(np.mean([r["F_rectified"] for r in detected_rows])) if detected_rows else 0.0
        ),
        "F_by_subset": {},
        "F_all_by_subset": {},
        "Estar_by_subset": {},
        "latency_chain_ms": _summarize_latency_ms(lat, args.latency_n),
        "sizes": {
            "plate_rectify.onnx": Path(args.rectify_onnx).stat().st_size,
            "plate_rec.onnx": (Path(args.lpr_output) / "plate_rec.onnx").stat().st_size,
        },
    }
    subsets = sorted({r["subset"] for r in all_rows})
    for s in subsets:
        rs_all = [r for r in all_rows if r["subset"] == s]
        rs_det = [r for r in detected_rows if r["subset"] == s]
        report["F_by_subset"][s] = summ(rs_det, "F")
        report["F_all_by_subset"][s] = summ(rs_all, "F")
        report["Estar_by_subset"][s] = summ(rs_det, "Estar")

    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    (out / "eval_f_report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=1),
        encoding="utf-8",
    )
    (out / "eval_f_rows.jsonl").write_text(
        "\n".join(json.dumps(r, ensure_ascii=False) for r in all_rows),
        encoding="utf-8",
    )
    print(json.dumps(report, ensure_ascii=False, indent=1))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
