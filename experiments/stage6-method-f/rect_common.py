"""方法 F 共享几何工具：与跑出 93.00% 的 prepare_ccpd.rectified_crop 严格同口径。

铁律（用户 2026-12-04 提醒）：
- order_points() 只允许在【原始未增强】样本上调用一次，定下 [TL, TR, BR, BL]；
  增强时用同一个仿射/透视矩阵变换这 4 个有序点，绝不二次重排
  （总倾角 > ±45° 时 sum/diff 排序会发生 90° 错位跳变）。
- warp 目标恒为 256x80、默认线性插值，与 rectified_crop 一字不差。
"""
from __future__ import annotations

import os
from pathlib import Path

import cv2
import numpy as np

RECT_W, RECT_H = 256, 80
GRAY = (114, 114, 114)


def resolve_workspace_root() -> str:
    return os.environ.get("CCPD_WORKSPACE_ROOT", "").strip() or "/mnt/workspace"


def order_points(pts):
    """四角点排序为 [左上, 右上, 右下, 左下]。与 prepare_ccpd.py 原样一致。

    警告：只对原始样本调用；增强后的点序靠矩阵变换传递，禁止再调本函数。
    """
    arr = np.asarray(pts, dtype=np.float32).reshape(4, 2)
    center = arr.mean(axis=0)
    angles = np.arctan2(arr[:, 1] - center[1], arr[:, 0] - center[0])
    cw = arr[np.argsort(angles, kind="mergesort")]
    tl_idx = int(np.lexsort((cw[:, 0], cw[:, 1], cw[:, 0] + cw[:, 1]))[0])
    return np.roll(cw, -tl_idx, axis=0).astype(np.float32, copy=True)


def ccpd_vertices_to_tl_tr_br_bl(verts):
    arr = np.asarray(verts, dtype=np.float32).reshape(4, 2)
    return arr[[2, 3, 0, 1]].copy()


def warp_to_plate(img, ordered_pts):
    """把 [TL,TR,BR,BL] 角点 warp 到 256x80。与 rectified_crop 完全一致。"""
    src = np.asarray(ordered_pts, dtype=np.float32)
    dst = np.array(
        [[0, 0], [RECT_W - 1, 0], [RECT_W - 1, RECT_H - 1], [0, RECT_H - 1]],
        dtype=np.float32,
    )
    m = cv2.getPerspectiveTransform(src, dst)
    return cv2.warpPerspective(img, m, (RECT_W, RECT_H))


def quad_area(pts):
    """鞋带公式求四边形面积（pts 为有序 4 点）。"""
    x = pts[:, 0]
    y = pts[:, 1]
    return 0.5 * abs(float(np.dot(x, np.roll(y, 1)) - np.dot(y, np.roll(x, 1))))


def _quad_cross_products(pts) -> np.ndarray:
    crosses = []
    for i in range(4):
        a = pts[i]
        b = pts[(i + 1) % 4]
        c = pts[(i + 2) % 4]
        crosses.append((b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0]))
    return np.asarray(crosses, dtype=np.float64)


def quad_is_convex(pts):
    """有序四点凸性检查：相邻边叉积同号。"""
    crosses = _quad_cross_products(pts)
    return bool(np.all(crosses > 0) or np.all(crosses < 0))


def quad_is_clockwise_convex(pts) -> bool:
    crosses = _quad_cross_products(pts)
    return bool(np.all(crosses > 0))


def quad_is_valid(pts):
    """建缓存时的基本合法性：凸四边形且面积 > 100 px^2（无宽高比门）。"""
    p = np.asarray(pts, dtype=np.float64)
    return quad_is_convex(p) and quad_area(p) > 100.0


def gate_ok(pts_norm, crop_w, crop_h):
    """推理期几何兜底门：预测角点（归一化坐标）合法才 warp，否则退化直喂。

    检查：凸四边形、无自交（凸即不自交）、面积占裁剪图 10%~120%。
    """
    if crop_w <= 0 or crop_h <= 0:
        return False
    raw = np.asarray(pts_norm, dtype=np.float64)
    if raw.size != 8:
        return False
    pts = raw.reshape(4, 2)
    if not np.all(np.isfinite(pts)):
        return False
    w = float(crop_w)
    h = float(crop_h)
    pts_px = pts * np.array([w, h], dtype=np.float64)
    if not quad_is_clockwise_convex(pts_px):
        return False
    if (
        np.any(pts_px[:, 0] < -0.5 * w)
        or np.any(pts_px[:, 0] > 1.5 * w)
        or np.any(pts_px[:, 1] < -0.5 * h)
        or np.any(pts_px[:, 1] > 1.5 * h)
    ):
        return False
    cx = float(pts_px[:, 0].mean())
    cy = float(pts_px[:, 1].mean())
    if not (0.0 <= cx <= w and 0.0 <= cy <= h):
        return False
    ratio = quad_area(pts_px) / (w * h)
    return 0.10 <= ratio <= 1.20


def parse_pool_filename(filename):
    """解析原始 CCPD 文件名的 bbox 与四角点；失败返回 None。与 prepare_ccpd 一致。"""
    parts = Path(filename).stem.split("-")
    if len(parts) < 7:
        return None
    try:
        b = parts[2].split("_")
        x1, y1 = map(int, b[0].split("&"))
        x2, y2 = map(int, b[1].split("&"))
        verts = []
        for tok in parts[3].split("_"):
            vx, vy = map(int, tok.split("&"))
            verts.append((vx, vy))
    except (ValueError, IndexError):
        return None
    if len(verts) != 4:
        return None
    return (x1, y1, x2, y2), verts
