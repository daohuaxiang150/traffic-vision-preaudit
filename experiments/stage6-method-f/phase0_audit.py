"""方法 F Phase 0 审计：复刻 93.00% 的 warp 口径并实证。

从原始池子抽 20 张（tilt/rotate/green/base 混合），走与 prepare_ccpd.rectified_crop
完全一致的链路：GT 角点 -> order_points（仅原始样本）-> warp 256x80 -> plate_rec.onnx，
核对识别结果；另存 4 张 warp 样本图供人工肉眼核对方向/正倒。
若本审计不过（干净样本识别率明显低于预期），禁止进入 Phase 1/2。
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from rect_common import (  # noqa: E402
    order_points,
    parse_pool_filename,
    resolve_workspace_root,
    warp_to_plate,
)


def main() -> int:
    ws = resolve_workspace_root()
    ap = argparse.ArgumentParser()
    ap.add_argument("--ccpd2019-root", default=f"{ws}/datasets/CCPD2019/CCPD2019")
    ap.add_argument("--green-dir", default=f"{ws}/lpr_rec/pools/green")
    ap.add_argument("--eval-pkg", default=f"{ws}/stage6/eval-pkg")
    ap.add_argument("--lpr-output", default=f"{ws}/lpr_rec_output")
    ap.add_argument("--out", default=f"{ws}/lpr_rect_data/phase0")
    ap.add_argument("--per-subset", type=int, default=5)
    ap.add_argument("--save-per-subset", type=int, default=1)
    args = ap.parse_args()

    sys.path.insert(0, args.eval_pkg)
    sys.path.insert(0, args.lpr_output)
    from ablation_ocr import decode_ccpd_plate  # noqa: E402
    from plate_rec_infer import PlateRecognizer  # noqa: E402

    _p = Path(args.lpr_output)
    rec = PlateRecognizer(str(_p / "plate_rec.onnx"), str(_p / "plate_rec_config.json"))
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)

    pools = {
        "tilt": Path(args.ccpd2019_root) / "ccpd_tilt",
        "rotate": Path(args.ccpd2019_root) / "ccpd_rotate",
        "base": Path(args.ccpd2019_root) / "ccpd_base",
        "green": Path(args.green_dir),
    }
    total = ok = 0
    saved_total = 0
    for sub, d in pools.items():
        if not d.is_dir():
            print(f"[{sub}] 目录不存在，跳过: {d}")
            continue
        files = sorted(d.iterdir())[: args.per_subset * 3]
        got = 0
        sub_saved = 0
        for fp in files:
            if got >= args.per_subset:
                break
            parsed = parse_pool_filename(fp.name)
            if parsed is None:
                continue
            _bbox, verts = parsed
            plate, _ = decode_ccpd_plate(fp.name)
            if plate is None:
                continue
            img = cv2.imread(str(fp), cv2.IMREAD_COLOR)
            if img is None:
                continue
            warped = warp_to_plate(img, order_points(np.array(verts, dtype=np.float32)))
            pred, _conf = rec.predict(warped)
            hit = pred == plate
            total += 1
            ok += int(hit)
            got += 1
            print(f"[{sub}] gt={plate} pred={pred} {'OK' if hit else 'MISS'}")
            if sub_saved < args.save_per_subset:
                cv2.imwrite(str(out / f"warp_{sub}_{got}.png"), warped)
                sub_saved += 1
                saved_total += 1
    print(f"[phase0] GT-warp -> rec: {ok}/{total} = {ok / max(total, 1):.3f}")
    print(f"[phase0] 样本图已存 {saved_total} 张到 {out}（每个子集最多 {args.save_per_subset} 张）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
