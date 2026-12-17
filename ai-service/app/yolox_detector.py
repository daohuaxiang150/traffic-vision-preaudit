from __future__ import annotations

import json
import logging
import threading
from dataclasses import dataclass
from functools import lru_cache
from typing import Any, cast

import cv2
import numpy as np
import onnxruntime as ort

from app.config import Settings
from app.schemas import AnnotationCategory

logger = logging.getLogger(__name__)

VALID_CATEGORIES: set[str] = {"VEHICLE", "PLATE", "REFERENCE", "SCREEN"}
CROSS_CLASS_NMS_CATEGORIES: set[str] = {"VEHICLE", "REFERENCE", "SCREEN"}

DEFAULT_COCO_CLASS_MAP: dict[int, tuple[str, AnnotationCategory]] = {
    0: ("person", "REFERENCE"),
    1: ("bicycle", "REFERENCE"),
    2: ("car", "VEHICLE"),
    3: ("motorcycle", "VEHICLE"),
    5: ("bus", "VEHICLE"),
    7: ("truck", "VEHICLE"),
    9: ("traffic_light", "REFERENCE"),
    10: ("fire_hydrant", "REFERENCE"),
    11: ("stop_sign", "REFERENCE"),
    12: ("parking_meter", "REFERENCE"),
    13: ("bench", "REFERENCE"),
    62: ("tv", "SCREEN"),
    63: ("laptop", "SCREEN"),
    67: ("cell_phone", "SCREEN"),
}

VARIANT_INPUT_SIZES: dict[str, tuple[int, int]] = {
    "yolox_tiny": (416, 416),
    "yolox_nano": (416, 416),
    "yolox_s": (640, 640),
}


@dataclass(frozen=True)
class DetectionBox:
    x1: float
    y1: float
    x2: float
    y2: float
    confidence: float
    class_id: int
    label: str
    category: AnnotationCategory

    def to_normalized(self, img_w: int, img_h: int) -> tuple[float, float, float, float]:
        denom_w = float(max(1, img_w))
        denom_h = float(max(1, img_h))
        x = round(max(0.0, min(1.0, self.x1 / denom_w)), 6)
        y = round(max(0.0, min(1.0, self.y1 / denom_h)), 6)
        x2 = round(max(x, min(1.0, self.x2 / denom_w)), 6)
        y2 = round(max(y, min(1.0, self.y2 / denom_h)), 6)
        w = round(max(0.0, min(1.0 - x, x2 - x)), 6)
        h = round(max(0.0, min(1.0 - y, y2 - y)), 6)
        if x + w > 1.0:
            w = round(max(0.0, w - 1e-6), 6)
        if y + h > 1.0:
            h = round(max(0.0, h - 1e-6), 6)
        return x, y, w, h

    def formatted_label(self) -> str:
        return f"{self.category.lower()}:{self.label}"


def parse_class_map(raw_json: str) -> dict[int, tuple[str, AnnotationCategory]]:
    text = (raw_json or "").strip()
    if not text:
        return dict(DEFAULT_COCO_CLASS_MAP)
    parsed: Any = json.loads(text)
    if not isinstance(parsed, dict):
        raise ValueError("YOLOX_CLASS_MAP must be a JSON object")
    result: dict[int, tuple[str, AnnotationCategory]] = {}
    for key, val in parsed.items():
        idx = int(key)
        if idx < 0:
            raise ValueError(f"Class map key must be non-negative: {key}")
        if not isinstance(val, dict):
            raise ValueError(f"Invalid class map entry for key {key}")
        label = str(val.get("label", "")).strip()
        category = str(val.get("category", "")).strip().upper()
        if not label or category not in VALID_CATEGORIES:
            raise ValueError(f"Invalid label/category for key {key}")
        result[idx] = (label, cast(AnnotationCategory, category))
    if not result:
        logger.warning("YOLOX_CLASS_MAP parsed to an empty mapping")
    return result


def preprocess_yolox(
    image_bgr: np.ndarray,
    input_size: tuple[int, int],
) -> tuple[np.ndarray, float]:
    input_h, input_w = input_size
    orig_h, orig_w = image_bgr.shape[:2]
    ratio = min(input_h / float(orig_h), input_w / float(orig_w))
    resized_w = max(1, int(orig_w * ratio))
    resized_h = max(1, int(orig_h * ratio))
    resized = cv2.resize(
        image_bgr,
        (resized_w, resized_h),
        interpolation=cv2.INTER_LINEAR,
    )
    padded = np.full((input_h, input_w, 3), 114, dtype=np.uint8)
    padded[:resized_h, :resized_w] = resized
    chw = padded.transpose(2, 0, 1)
    tensor = np.ascontiguousarray(chw[np.newaxis, ...], dtype=np.float32)
    return tensor, ratio


@lru_cache(maxsize=16)
def _get_yolox_grid_and_strides(
    input_size: tuple[int, int],
    strides: tuple[int, ...] = (8, 16, 32),
) -> tuple[np.ndarray, np.ndarray]:
    input_h, input_w = input_size
    grids: list[np.ndarray] = []
    expanded_strides: list[np.ndarray] = []
    for stride in strides:
        hsize = input_h // stride
        wsize = input_w // stride
        xv, yv = np.meshgrid(np.arange(wsize), np.arange(hsize))
        grid = np.stack((xv, yv), axis=2).reshape(-1, 2)
        grids.append(grid)
        expanded_strides.append(np.full((grid.shape[0], 1), stride, dtype=np.float32))
    grid_cat = np.concatenate(grids, axis=0).astype(np.float32)
    stride_cat = np.concatenate(expanded_strides, axis=0).astype(np.float32)
    grid_cat.setflags(write=False)
    stride_cat.setflags(write=False)
    return grid_cat, stride_cat


def decode_yolox_raw_outputs(
    outputs: np.ndarray,
    input_size: tuple[int, int],
    strides: tuple[int, ...] = (8, 16, 32),
) -> np.ndarray:
    decoded = outputs.copy()
    if decoded.ndim == 3:
        decoded = decoded[0]
    grid_cat, stride_cat = _get_yolox_grid_and_strides(input_size, strides)
    if decoded.ndim != 2 or decoded.shape[0] != grid_cat.shape[0]:
        raise RuntimeError(
            f"YOLOX raw output shape mismatch: got {decoded.shape}, "
            f"expected ({grid_cat.shape[0]}, N) for input_size={input_size}"
        )
    decoded[:, :2] = (decoded[:, :2] + grid_cat) * stride_cat
    decoded[:, 2:4] = np.exp(np.clip(decoded[:, 2:4], -20.0, 20.0)) * stride_cat
    return decoded


def nms_boxes(boxes: np.ndarray, scores: np.ndarray, nms_threshold: float) -> list[int]:
    if boxes.shape[0] == 0:
        return []
    boxes_f = np.asarray(boxes, dtype=np.float64)
    x1 = boxes_f[:, 0]
    y1 = boxes_f[:, 1]
    x2 = boxes_f[:, 2]
    y2 = boxes_f[:, 3]
    areas = np.maximum(0.0, x2 - x1) * np.maximum(0.0, y2 - y1)
    order = scores.argsort()[::-1]
    keep: list[int] = []
    while order.size > 0:
        i = int(order[0])
        keep.append(i)
        if order.size == 1:
            break
        rest = order[1:]
        xx1 = np.maximum(x1[i], x1[rest])
        yy1 = np.maximum(y1[i], y1[rest])
        xx2 = np.minimum(x2[i], x2[rest])
        yy2 = np.minimum(y2[i], y2[rest])
        inter = np.maximum(0.0, xx2 - xx1) * np.maximum(0.0, yy2 - yy1)
        union = areas[i] + areas[rest] - inter
        iou = np.divide(inter, union, out=np.zeros_like(inter), where=union > 0.0)
        order = rest[iou <= nms_threshold]
    return keep


def postprocess_yolox_outputs(
    raw_outputs: np.ndarray,
    input_size: tuple[int, int],
    ratio: float,
    orig_shape: tuple[int, int],
    class_map: dict[int, tuple[str, AnnotationCategory]],
    conf_threshold: float,
    nms_threshold: float,
    already_decoded: bool = False,
) -> list[DetectionBox]:
    if raw_outputs.ndim == 3:
        preds = raw_outputs[0]
    else:
        preds = raw_outputs
    if not already_decoded:
        preds = decode_yolox_raw_outputs(preds, input_size)
    if preds.shape[0] == 0 or preds.shape[1] < 6:
        return []

    obj_conf = preds[:, 4:5]
    cls_scores = preds[:, 5:] * obj_conf
    class_ids = np.argmax(cls_scores, axis=1)
    confidences = np.max(cls_scores, axis=1)

    valid_mask = confidences >= conf_threshold
    if not np.any(valid_mask):
        return []

    preds = preds[valid_mask]
    class_ids = class_ids[valid_mask]
    confidences = confidences[valid_mask]

    cx = preds[:, 0]
    cy = preds[:, 1]
    bw = preds[:, 2]
    bh = preds[:, 3]
    orig_h, orig_w = orig_shape

    x1 = np.clip((cx - bw / 2.0) / ratio, 0.0, float(orig_w))
    y1 = np.clip((cy - bh / 2.0) / ratio, 0.0, float(orig_h))
    x2 = np.clip((cx + bw / 2.0) / ratio, 0.0, float(orig_w))
    y2 = np.clip((cy + bh / 2.0) / ratio, 0.0, float(orig_h))
    boxes = np.stack([x1, y1, x2, y2], axis=1)

    results: list[DetectionBox] = []
    for cls_id in np.unique(class_ids):
        cls_int = int(cls_id)
        if cls_int not in class_map:
            continue
        cls_mask = class_ids == cls_id
        cls_boxes = boxes[cls_mask]
        cls_confs = confidences[cls_mask]
        keep = nms_boxes(cls_boxes, cls_confs, nms_threshold)
        label, category = class_map[cls_int]
        for idx in keep:
            bx1, by1, bx2, by2 = cls_boxes[idx]
            if bx2 - bx1 < 2.0 or by2 - by1 < 2.0:
                continue
            results.append(
                DetectionBox(
                    x1=float(bx1),
                    y1=float(by1),
                    x2=float(bx2),
                    y2=float(by2),
                    confidence=round(float(min(1.0, max(0.0, cls_confs[idx]))), 4),
                    class_id=cls_int,
                    label=label,
                    category=category,
                )
            )
    deduped: list[DetectionBox] = []
    for cat in ("VEHICLE", "REFERENCE", "SCREEN"):
        cat_items = [d for d in results if d.category == cat]
        if len(cat_items) <= 1:
            deduped.extend(cat_items)
            continue
        cat_boxes = np.array([[d.x1, d.y1, d.x2, d.y2] for d in cat_items], dtype=np.float64)
        cat_scores = np.array([d.confidence for d in cat_items], dtype=np.float64)
        for keep_idx in nms_boxes(cat_boxes, cat_scores, nms_threshold):
            deduped.append(cat_items[keep_idx])
    deduped.extend(d for d in results if d.category not in CROSS_CLASS_NMS_CATEGORIES)
    deduped.sort(key=lambda d: d.confidence, reverse=True)
    return deduped


class YoloxDetector:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.engine = settings.detector_engine
        self.variant = settings.yolox_model_variant
        self.class_map: dict[int, tuple[str, AnnotationCategory]] = {}
        self.session: ort.InferenceSession | None = None
        self.input_name: str = "images"
        self.input_size: tuple[int, int] = VARIANT_INPUT_SIZES.get(self.variant, (416, 416))
        self.ready = False
        self._infer_lock = threading.Lock()

        try:
            self.class_map = parse_class_map(settings.yolox_class_map)
        except Exception as ex:
            logger.warning("Invalid YOLOX_CLASS_MAP configuration: %s", ex)
            self.class_map = dict(DEFAULT_COCO_CLASS_MAP)
            if self.engine != "mock":
                self.ready = False
                return

        if self.engine == "mock":
            self.ready = True
            return

        model_path = settings.resolve_yolox_model_path()
        if not model_path.is_file() or model_path.stat().st_size == 0:
            self.ready = False
            return

        try:
            sess_opts = ort.SessionOptions()
            sess_opts.intra_op_num_threads = settings.effective_intra_op_threads()
            sess_opts.inter_op_num_threads = 1
            sess_opts.enable_cpu_mem_arena = False
            sess_opts.enable_mem_pattern = False
            self.session = ort.InferenceSession(
                str(model_path),
                sess_options=sess_opts,
                providers=["CPUExecutionProvider"],
            )
            inp = self.session.get_inputs()[0]
            self.input_name = inp.name
            if (
                len(inp.shape) == 4
                and isinstance(inp.shape[2], int)
                and isinstance(inp.shape[3], int)
            ):
                self.input_size = (int(inp.shape[2]), int(inp.shape[3]))
            self.ready = True
        except Exception as ex:
            logger.warning("Failed to initialize YOLOX ONNX session (%s): %s", model_path, ex)
            self.session = None
            self.ready = False

    def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
        if not self.ready:
            return []
        if self.engine == "mock":
            return self._detect_mock(image_bgr)
        if self.session is None:
            return []
        tensor, ratio = preprocess_yolox(image_bgr, self.input_size)
        with self._infer_lock:
            raw_outputs = self.session.run(None, {self.input_name: tensor})[0]
        return postprocess_yolox_outputs(
            raw_outputs=raw_outputs,
            input_size=self.input_size,
            ratio=ratio,
            orig_shape=(image_bgr.shape[0], image_bgr.shape[1]),
            class_map=self.class_map,
            conf_threshold=self.settings.yolox_conf_threshold,
            nms_threshold=self.settings.yolox_nms_threshold,
            already_decoded=self.settings.yolox_decoded_output,
        )

    def _detect_mock(self, image_bgr: np.ndarray) -> list[DetectionBox]:
        h, w = image_bgr.shape[:2]
        gray = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2GRAY)
        if float(np.std(gray)) < 5.0:
            return []
        return [
            DetectionBox(
                x1=w * 0.18,
                y1=h * 0.30,
                x2=w * 0.76,
                y2=h * 0.80,
                confidence=0.88,
                class_id=2,
                label="car",
                category="VEHICLE",
            )
        ]
