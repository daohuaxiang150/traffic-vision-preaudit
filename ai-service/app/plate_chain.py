from __future__ import annotations

import json
import logging
import math
import threading
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnxruntime as ort

from app.config import Settings

logger = logging.getLogger(__name__)

RECT_INPUT_SIZE = 128
RECT_WARP_W = 256
RECT_WARP_H = 80
DEFAULT_REC_INPUT_H = 48
DEFAULT_REC_INPUT_W = 160
DEFAULT_REC_PAD_VALUE = 114
DEFAULT_REC_MEAN = 0.5
DEFAULT_REC_STD = 0.5


@dataclass(frozen=True)
class PlateChainResult:
    text: str
    confidence: float
    rectified: bool
    corners_px: np.ndarray | None


def ensure_bgr_crop(crop: np.ndarray | None) -> np.ndarray | None:
    if crop is None or not isinstance(crop, np.ndarray) or crop.size == 0:
        return None
    if crop.ndim == 2:
        if crop.shape[0] <= 0 or crop.shape[1] <= 0:
            return None
        return cv2.cvtColor(crop, cv2.COLOR_GRAY2BGR)
    if crop.ndim != 3 or crop.shape[0] <= 0 or crop.shape[1] <= 0:
        return None
    channels = crop.shape[2]
    if channels == 3:
        return crop
    if channels == 4:
        return cv2.cvtColor(crop, cv2.COLOR_BGRA2BGR)
    if channels == 1:
        return cv2.cvtColor(crop, cv2.COLOR_GRAY2BGR)
    return None


def quad_area(pts: np.ndarray) -> float:
    x = pts[:, 0]
    y = pts[:, 1]
    return 0.5 * abs(float(np.dot(x, np.roll(y, 1)) - np.dot(y, np.roll(x, 1))))


def _quad_cross_products(pts: np.ndarray) -> np.ndarray:
    crosses = []
    for i in range(4):
        a = pts[i]
        b = pts[(i + 1) % 4]
        c = pts[(i + 2) % 4]
        crosses.append((b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0]))
    return np.asarray(crosses, dtype=np.float64)


def quad_is_clockwise_convex(pts: np.ndarray) -> bool:
    crosses = _quad_cross_products(pts)
    return bool(np.all(crosses > 0))


def gate_ok(pts_norm: Any, crop_w: int, crop_h: int) -> bool:
    if crop_w <= 0 or crop_h <= 0:
        return False
    try:
        raw = np.asarray(pts_norm, dtype=np.float64)
    except (TypeError, ValueError):
        return False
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


def warp_to_plate(image_bgr: np.ndarray, ordered_pts: np.ndarray) -> np.ndarray:
    src = np.asarray(ordered_pts, dtype=np.float32).reshape(4, 2)
    dst = np.array(
        [[0, 0], [RECT_WARP_W - 1, 0], [RECT_WARP_W - 1, RECT_WARP_H - 1], [0, RECT_WARP_H - 1]],
        dtype=np.float32,
    )
    matrix = cv2.getPerspectiveTransform(src, dst)
    return cv2.warpPerspective(image_bgr, matrix, (RECT_WARP_W, RECT_WARP_H))


def preprocess_plate_rectify(crop_bgr: np.ndarray) -> np.ndarray:
    resized = cv2.resize(crop_bgr, (RECT_INPUT_SIZE, RECT_INPUT_SIZE))
    rgb = cv2.cvtColor(resized, cv2.COLOR_BGR2RGB).astype(np.float32) / np.float32(255.0)
    normed = (rgb - np.float32(0.5)) / np.float32(0.5)
    return np.ascontiguousarray(normed.transpose(2, 0, 1)[np.newaxis, ...], dtype=np.float32)


def preprocess_plate_rec(
    crop_bgr: np.ndarray,
    input_h: int = DEFAULT_REC_INPUT_H,
    input_w: int = DEFAULT_REC_INPUT_W,
    pad_value: int = DEFAULT_REC_PAD_VALUE,
    mean: float = DEFAULT_REC_MEAN,
    std: float = DEFAULT_REC_STD,
) -> np.ndarray:
    h, w = crop_bgr.shape[:2]
    scale = min(input_w / w, input_h / h)
    nw = min(input_w, max(1, round(w * scale)))
    nh = min(input_h, max(1, round(h * scale)))
    resized = cv2.resize(crop_bgr, (nw, nh), interpolation=cv2.INTER_LINEAR)
    canvas = np.full((input_h, input_w, 3), pad_value, dtype=np.uint8)
    y0 = (input_h - nh) // 2
    x0 = (input_w - nw) // 2
    canvas[y0 : y0 + nh, x0 : x0 + nw] = resized
    rgb = cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)
    x = (rgb.astype(np.float32) / np.float32(255.0) - np.float32(mean)) / np.float32(std)
    return np.ascontiguousarray(np.transpose(x, (2, 0, 1)), dtype=np.float32)


def decode_ctc_greedy(logits: np.ndarray, chars: list[str]) -> tuple[str, float]:
    arr = np.asarray(logits, dtype=np.float32)
    if arr.ndim != 2 or arr.shape[0] == 0 or arr.shape[1] < 2 or not chars:
        return "", 0.0
    if not np.all(np.isfinite(arr)):
        return "", 0.0
    shifted = arr - arr.max(axis=1, keepdims=True)
    exp = np.exp(shifted)
    denom = exp.sum(axis=1, keepdims=True)
    probs = np.divide(exp, denom, out=np.zeros_like(exp), where=denom > 0.0)
    best = probs.argmax(axis=1)
    best_p = probs.max(axis=1)
    out_chars: list[str] = []
    confs: list[float] = []
    prev = 0
    num_chars = len(chars)
    for t in range(arr.shape[0]):
        idx = int(best[t])
        if idx != 0 and idx != prev and idx <= num_chars:
            out_chars.append(chars[idx - 1])
            confs.append(float(best_p[t]))
        prev = idx
    if not confs:
        return "", 0.0
    mean_conf = float(np.mean(confs))
    if not math.isfinite(mean_conf):
        return "", 0.0
    return "".join(out_chars), min(1.0, max(0.0, mean_conf))


def check_plate_chain_models_ready(
    rectify_path: Path,
    rec_path: Path,
    config_path: Path,
) -> bool:
    for path in (rectify_path, rec_path, config_path):
        if not path.is_file() or path.stat().st_size <= 0:
            return False
    return True


def _load_rec_config(config_path: Path) -> tuple[list[str], int, int, int, float, float]:
    raw = json.loads(config_path.read_text(encoding="utf-8"))
    if not isinstance(raw, dict):
        raise ValueError("plate_rec_config.json must be a JSON object")
    chars = raw.get("chars")
    if (
        not isinstance(chars, list)
        or not chars
        or not all(isinstance(c, str) and len(c) > 0 for c in chars)
    ):
        raise ValueError("plate_rec_config.json contains invalid chars list")
    input_h = raw.get("input_h", DEFAULT_REC_INPUT_H)
    input_w = raw.get("input_w", DEFAULT_REC_INPUT_W)
    pad_value = raw.get("pad_value", DEFAULT_REC_PAD_VALUE)
    mean = raw.get("mean", DEFAULT_REC_MEAN)
    std = raw.get("std", DEFAULT_REC_STD)
    if (
        isinstance(input_h, bool)
        or not isinstance(input_h, int)
        or input_h <= 0
        or isinstance(input_w, bool)
        or not isinstance(input_w, int)
        or input_w <= 0
        or isinstance(pad_value, bool)
        or not isinstance(pad_value, int)
        or not (0 <= pad_value <= 255)
    ):
        raise ValueError("plate_rec_config.json contains invalid input dimensions or pad_value")
    if (
        isinstance(mean, bool)
        or not isinstance(mean, (int, float))
        or isinstance(std, bool)
        or not isinstance(std, (int, float))
        or not math.isfinite(float(mean))
        or not math.isfinite(float(std))
        or float(std) <= 0.0
    ):
        raise ValueError("plate_rec_config.json contains invalid mean/std")
    return list(chars), input_h, input_w, pad_value, float(mean), float(std)


def _create_cpu_session(model_path: Path, intra_op_threads: int) -> ort.InferenceSession:
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = max(1, min(4, int(intra_op_threads)))
    opts.inter_op_num_threads = 1
    opts.enable_cpu_mem_arena = False
    opts.enable_mem_pattern = False
    return ort.InferenceSession(
        str(model_path),
        sess_options=opts,
        providers=["CPUExecutionProvider"],
    )


class PlateChainEngine:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.enabled = bool(settings.plate_chain_enabled and settings.ocr_engine != "mock")
        self.ready = False
        self._rect_sess: ort.InferenceSession | None = None
        self._rect_input_name = "input"
        self._rec_sess: ort.InferenceSession | None = None
        self._rec_input_name = "input"
        self._chars: list[str] = []
        self._rec_input_h = DEFAULT_REC_INPUT_H
        self._rec_input_w = DEFAULT_REC_INPUT_W
        self._rec_pad_value = DEFAULT_REC_PAD_VALUE
        self._rec_mean = DEFAULT_REC_MEAN
        self._rec_std = DEFAULT_REC_STD
        self._infer_lock = threading.Lock()

        if not self.enabled:
            return

        rectify_path = settings.resolve_plate_rectify_model_path()
        rec_path = settings.resolve_plate_rec_model_path()
        config_path = settings.resolve_plate_rec_config_path()
        if not check_plate_chain_models_ready(rectify_path, rec_path, config_path):
            logger.warning(
                "Plate chain enabled but required files are missing: rectify=%s rec=%s config=%s",
                rectify_path,
                rec_path,
                config_path,
            )
            return

        try:
            (
                self._chars,
                self._rec_input_h,
                self._rec_input_w,
                self._rec_pad_value,
                self._rec_mean,
                self._rec_std,
            ) = _load_rec_config(config_path)
            threads = settings.effective_plate_chain_threads()
            self._rect_sess = _create_cpu_session(rectify_path, threads)
            self._rect_input_name = self._rect_sess.get_inputs()[0].name
            self._rec_sess = _create_cpu_session(rec_path, threads)
            self._rec_input_name = self._rec_sess.get_inputs()[0].name
            self.ready = True
        except Exception as ex:
            logger.warning(
                "Failed to initialize PlateChainEngine (rectify=%s rec=%s): %s",
                rectify_path,
                rec_path,
                ex,
            )
            self._rect_sess = None
            self._rec_sess = None
            self.ready = False

    def _predict_corners_locked(self, bgr: np.ndarray) -> np.ndarray:
        assert self._rect_sess is not None
        x = preprocess_plate_rectify(bgr)
        raw = np.asarray(self._rect_sess.run(None, {self._rect_input_name: x})[0], dtype=np.float32)
        if raw.ndim < 2 or raw.shape[0] < 1 or raw[0].size != 8:
            raise RuntimeError(f"Unexpected plate_rectify output shape: {raw.shape}")
        return raw[0].reshape(4, 2)

    def _predict_rec_locked(self, bgr: np.ndarray) -> tuple[str, float]:
        assert self._rec_sess is not None
        x = preprocess_plate_rec(
            bgr,
            input_h=self._rec_input_h,
            input_w=self._rec_input_w,
            pad_value=self._rec_pad_value,
            mean=self._rec_mean,
            std=self._rec_std,
        )[np.newaxis, ...]
        raw = np.asarray(self._rec_sess.run(None, {self._rec_input_name: x})[0], dtype=np.float32)
        if raw.ndim != 3 or raw.shape[0] < 1:
            return "", 0.0
        return decode_ctc_greedy(raw[0], self._chars)

    def recognize_crop(self, crop_bgr: np.ndarray | None) -> PlateChainResult:
        if not self.ready or self._rect_sess is None or self._rec_sess is None:
            return PlateChainResult("", 0.0, False, None)
        bgr = ensure_bgr_crop(crop_bgr)
        if bgr is None:
            return PlateChainResult("", 0.0, False, None)
        crop_h, crop_w = bgr.shape[:2]
        with self._infer_lock:
            try:
                pred = self._predict_corners_locked(bgr)
                if gate_ok(pred, crop_w, crop_h):
                    scale = np.array([crop_w, crop_h], dtype=np.float32)
                    pts_px = (pred * scale).astype(np.float32)
                    warped = warp_to_plate(bgr, pts_px)
                    text, conf = self._predict_rec_locked(warped)
                    return PlateChainResult(
                        text=text,
                        confidence=conf,
                        rectified=True,
                        corners_px=pts_px,
                    )
            except Exception as ex:
                logger.warning("Plate rectify failed, falling back to direct crop: %s", ex)
            try:
                text, conf = self._predict_rec_locked(bgr)
                return PlateChainResult(
                    text=text,
                    confidence=conf,
                    rectified=False,
                    corners_px=None,
                )
            except Exception as ex:
                logger.warning("Plate recognizer fallback failed: %s", ex)
                return PlateChainResult("", 0.0, False, None)
