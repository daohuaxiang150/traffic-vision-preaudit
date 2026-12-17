"""方法 F Phase 1：正方形大视野缓存构建。

与方法 E 的 prepare 相比，关键差异（任务书防坑 #2）：
- 取消宽高比 sanity 门（它误杀了大角度斜牌，rotate 曾只剩 186 张）；
  只保留基本合法性：四角点构成非退化凸四边形且面积 > 100 px^2。
- 缓存形制（防坑 #3）：以车牌四角点外接框中心为准，裁 1.6*max(w,h) 正方形，
  灰边 114 补齐出界部分；角点顺序在原始样本上用 order_points 定死一次，
  存入标签，后续增强只做矩阵变换、永不重排。
- 防泄漏：剔除 manifest val+test（basename ∪ 三元组键，与 E 同口径），
  并额外剔除 rect_test 留出集（按三元组键，尽力而为并打印命中数）；
  全局按三元组键去重（子集间同图重复）。
"""
from __future__ import annotations

import argparse
import csv
import json
import math
import random
import sys
from collections import Counter
from pathlib import Path

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
from rect_common import (  # noqa: E402
    GRAY,
    order_points,
    parse_pool_filename,
    quad_is_valid,
    resolve_workspace_root,
)


def name_key(filename: str):
    parts = Path(filename).stem.split("-")
    if len(parts) < 7:
        return None
    return parts[4], parts[5], parts[6]


def main() -> int:
    ws = resolve_workspace_root()
    ap = argparse.ArgumentParser()
    ap.add_argument("--ccpd2019-root", default=f"{ws}/datasets/CCPD2019/CCPD2019")
    ap.add_argument("--green-dir", default=f"{ws}/lpr_rec/pools/green")
    ap.add_argument("--sampled-dir", default=f"{ws}/datasets/CCPD2019/sampled")
    ap.add_argument("--rect-test-jsonl", default=f"{ws}/lpr_rec_data/rect_test.jsonl")
    ap.add_argument("--eval-pkg", default=f"{ws}/stage6/eval-pkg")
    ap.add_argument("--out", default=f"{ws}/lpr_rect_data")
    ap.add_argument("--target-total", type=int, default=95000)
    ap.add_argument("--cap-mid", type=int, default=12000, help="blur/db/weather/fn 各自上限")
    ap.add_argument("--min-base", type=int, default=5000, help="ccpd_base 最低保底配额")
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    sys.path.insert(0, args.eval_pkg)
    from ablation_ocr import decode_ccpd_plate  # noqa: E402  (已审计的真值解码)

    out = Path(args.out)
    (out / "cache").mkdir(parents=True, exist_ok=True)

    # ---------- 1) 排除集 ----------
    excl_names: set[str] = set()
    excl_keys: set = set()
    manifest = Path(args.sampled_dir) / "sample_manifest.csv"
    with open(manifest, newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f):
            if row["split"] in ("val", "test"):
                excl_names.add(row["filename"])
                k = name_key(row["filename"])
                if k:
                    excl_keys.add(k)
    print(f"[prepareF] manifest val+test 排除: names={len(excl_names)} keys={len(excl_keys)}")

    rt_keys: set = set()
    rt_plates: set[str] = set()
    rt_path = Path(args.rect_test_jsonl)
    if rt_path.exists():
        with open(rt_path, encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                row = json.loads(line)
                img_ref = row.get("img")
                if img_ref:
                    k = name_key(Path(img_ref).name)
                    if k:
                        rt_keys.add(k)
                plate_val = row.get("plate") or row.get("text") or row.get("label")
                if isinstance(plate_val, str) and plate_val.strip():
                    rt_plates.add(plate_val.strip().upper())
        print(
            f"[prepareF] rect_test 排除集合: keys={len(rt_keys)}, "
            f"plates={len(rt_plates)}（扫描时按 key ∪ 车牌文本剔除）"
        )
    else:
        print("[prepareF] 警告: rect_test.jsonl 不存在，跳过该排除集")

    # ---------- 2) 扫描池子 ----------
    root = Path(args.ccpd2019_root)
    pools: dict[str, Path] = {}
    for sub in ("base", "db", "blur", "weather", "tilt", "rotate", "challenge", "fn"):
        d = root / f"ccpd_{sub}"
        if d.exists():
            pools[sub] = d
    if Path(args.green_dir).exists():
        pools["green"] = Path(args.green_dir)
    print(f"[prepareF] 池子: { {k: str(v) for k, v in pools.items()} }")

    priority = ["challenge", "tilt", "rotate", "blur", "db", "weather", "fn", "green", "base"]
    unlimited = {"challenge", "tilt", "rotate", "green"}
    rng = random.Random(args.seed)
    seen_keys: set = set()
    seen_names: set[str] = set()
    rows: list[dict] = []
    counts: Counter = Counter()
    excl_hits = 0
    rt_excl_hits = 0
    rt_plate_excl_hits = 0
    invalid = 0

    def subset_full(sub: str, kept: int) -> bool:
        if sub in unlimited:
            return False
        if sub == "base":
            return kept >= args.min_base and len(rows) >= args.target_total
        return kept >= args.cap_mid

    for sub in priority:
        d = pools.get(sub)
        if d is None:
            continue
        files = sorted(d.iterdir())
        rng.shuffle(files)
        kept = 0
        for fp in files:
            if subset_full(sub, kept):
                break
            if not fp.is_file() and not fp.is_symlink():
                continue
            name = fp.name
            k = name_key(name)
            if name in excl_names or (k and k in excl_keys):
                excl_hits += 1
                continue
            if k and k in rt_keys:
                rt_excl_hits += 1
                continue
            dedupe_id = k if k else name
            if dedupe_id in seen_keys or name in seen_names:
                continue
            parsed = parse_pool_filename(name)
            if parsed is None:
                invalid += 1
                continue
            _bbox, verts = parsed
            plate, _reason = decode_ccpd_plate(name)
            if plate is None:
                invalid += 1
                continue
            if plate.strip().upper() in rt_plates:
                rt_plate_excl_hits += 1
                continue
            ordered = order_points(np.array(verts, dtype=np.float32))  # 只在此处定序一次
            if not quad_is_valid(ordered):
                invalid += 1
                continue
            img = cv2.imread(str(fp), cv2.IMREAD_COLOR)
            if img is None:
                invalid += 1
                continue
            xs = ordered[:, 0]
            ys = ordered[:, 1]
            bw = float(xs.max() - xs.min())
            bh = float(ys.max() - ys.min())
            side = int(math.ceil(1.6 * max(bw, bh)))
            cx = float(ordered[:, 0].mean())
            cy = float(ordered[:, 1].mean())
            pad = side
            padded = cv2.copyMakeBorder(img, pad, pad, pad, pad, cv2.BORDER_CONSTANT, value=GRAY)
            x0 = int(round(cx + pad - side / 2))
            y0 = int(round(cy + pad - side / 2))
            crop = padded[y0 : y0 + side, x0 : x0 + side]
            if crop.shape[0] != side or crop.shape[1] != side:
                invalid += 1
                continue
            local = ordered - np.array([x0 - pad, y0 - pad], dtype=np.float32)
            out_name = f"{sub}_{kept:06d}.jpg"
            cv2.imwrite(str(out / "cache" / out_name), crop, [cv2.IMWRITE_JPEG_QUALITY, 90])
            rows.append(
                {
                    "img": f"cache/{out_name}",
                    "src": name,
                    "text": plate,
                    "subset": sub,
                    "verts": [[float(a), float(b)] for a, b in local],
                    "side": side,
                    "weight": 2 if sub in ("tilt", "rotate", "green") else 1,
                }
            )
            seen_keys.add(dedupe_id)
            seen_names.add(name)
            kept += 1
            counts[sub] += 1
        print(f"[prepareF] {sub}: kept={kept} (累计 {len(rows)})")

    # ---------- 3) 零重叠断言（保存前逐行复核，非凭构建期保证） ----------
    overlap = 0
    for r in rows:
        k = name_key(r["src"])
        if (
            r["src"] in excl_names
            or (k and k in excl_keys)
            or (k and k in rt_keys)
            or r["text"].strip().upper() in rt_plates
        ):
            overlap += 1
    print(
        f"[prepareF] 排除命中: manifest={excl_hits}, rect_test_key={rt_excl_hits}, "
        f"rect_test_plate={rt_plate_excl_hits}, invalid={invalid}"
    )
    print(f"[prepareF] overlap(train, val+test+rect_test) = {overlap}")
    assert overlap == 0, "防泄漏断言失败：训练缓存与 val/test/rect_test 存在交集"
    assert len(rows) > 0
    with open(out / "labels.jsonl", "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    stats = {
        "total": len(rows),
        "subset_counts": dict(counts),
        "excl_manifest_hits": excl_hits,
        "excl_rect_test_hits": rt_excl_hits,
        "excl_rect_test_plate_hits": rt_plate_excl_hits,
        "invalid_skipped": invalid,
        "note": (
            "排除在构建期逐个执行（basename ∪ 三元组键），overlap=0 by construction；"
            "rect_test 按三元组键 ∪ 车牌文本通道剔除"
        ),
    }
    with open(out / "stats.json", "w", encoding="utf-8") as f:
        json.dump(stats, f, ensure_ascii=False, indent=1)
    print(f"[prepareF] 完成: total={len(rows)} -> {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
