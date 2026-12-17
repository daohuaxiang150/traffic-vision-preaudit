#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
阶段 6 核心评估脚本：端到端车牌 OCR 消融实验（--mode ablation）与无牌负样本误报评估（--mode negatives）。

与系统契约严格对齐（yushen-lite/ai-service/app/{yolox_detector.py,element_verifier.py,config.py}）：
1. YOLOX ONNX 推理：
   - 预处理：左上角对齐 Letterbox（114 灰边）、BGR float32 原始 [0, 255]、不归一化
   - 解码：strides=(8, 16, 32) 原始网格解码（模型导出不带 --decode_in_inference）
   - 后处理：conf 默认 0.35、按类 NMS 默认 0.45、过滤 <2px 退化框、仅取 0=vehicle 与 1=license_plate
2. 级联裁剪与车牌提取：
   - 最高置信 license_plate 框四边外扩 10%（floor/ceil 并裁剪到图内），与 element_verifier.py 一致
   - 优先使用 rapidocr v3 的 RapidOCR 类；不可用时回退 rapidocr_onnxruntime 并在结果中记录引擎名
   - 对 OCR 文本行去空格与分隔符后用中国车牌正则提取 7/8 位候选串，与 CCPD 真值做全等匹配
"""

from __future__ import annotations

import argparse
import importlib.metadata
import json
import os
import re
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import cv2
import numpy as np
import onnxruntime as ort

# ---------------- 默认路径与常量 ---------------- #
DEFAULT_ONNX_PATH = Path("/mnt/workspace/stage6/exports/ccpd_yolox_s.onnx")
DEFAULT_TEST_DIR = Path("/mnt/workspace/datasets/CCPD2019/sampled/test/images")
DEFAULT_NEGATIVES_DIR = Path("/mnt/workspace/datasets/CCPD2019/negatives_np")
DEFAULT_ABLATION_OUT = Path("/mnt/workspace/stage6/results/ablation_result.json")
DEFAULT_NEGATIVES_OUT = Path("/mnt/workspace/stage6/results/negatives_result.json")

IMAGE_EXTENSIONS: frozenset[str] = frozenset({".jpg", ".jpeg", ".png", ".bmp"})

VEHICLE_CLASS_ID = 0
PLATE_CLASS_ID = 1
TARGET_CLASS_IDS: frozenset[int] = frozenset({VEHICLE_CLASS_ID, PLATE_CLASS_ID})

# CCPD 官方字符索引表（detectRecog/CCPD）
# 第 0 位查 CCPD_PROVINCES，第 1 位查 CCPD_ALPHABETS，第 2..6/7 位查 CCPD_ADS；末尾 "O" 为无字符占位符
CCPD_PROVINCES: tuple[str, ...] = (
    "皖", "沪", "津", "渝", "冀", "晋", "蒙", "辽", "吉", "黑",
    "苏", "浙", "京", "闽", "赣", "鲁", "豫", "鄂", "湘", "粤",
    "桂", "琼", "川", "贵", "云", "藏", "陕", "甘", "青", "宁",
    "新", "警", "学", "O",
)
CCPD_ALPHABETS: tuple[str, ...] = (
    "A", "B", "C", "D", "E", "F", "G", "H", "J", "K",
    "L", "M", "N", "P", "Q", "R", "S", "T", "U", "V",
    "W", "X", "Y", "Z", "O",
)
CCPD_ADS: tuple[str, ...] = (
    "A", "B", "C", "D", "E", "F", "G", "H", "J", "K",
    "L", "M", "N", "P", "Q", "R", "S", "T", "U", "V",
    "W", "X", "Y", "Z", "0", "1", "2", "3", "4", "5",
    "6", "7", "8", "9", "O",
)

# 中国机动车号牌校验正则：
# - 全串严格校验（用于校验 CCPD 文件名解码出的真值：7 位普通/特种牌或 8 位新能源绿牌）
CHINESE_PLATE_FULL_PATTERN = re.compile(
    r"^[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领]"
    r"[A-HJ-NP-Z]"
    r"(?:[A-HJ-NP-Z0-9]{4}[A-HJ-NP-Z0-9挂学警港澳]|[A-HJ-NP-Z0-9]{6})$"
)

# - OCR 文本行提取正则（与 yushen-lite/ai-service/app/element_verifier.py:25-28 一致）
CHINESE_PLATE_EXTRACT_PATTERN = re.compile(
    r"[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领]"
    r"[A-Z][A-HJ-NP-Z0-9]{4,5}[A-HJ-NP-Z0-9挂学警港澳]?"
)

PLATE_SEPARATOR_PATTERN = re.compile(r"[\s·•・.\-_:,，：]+")


# ---------------- CCPD 文件名车牌解码 ---------------- #
def decode_ccpd_plate(filename: str) -> tuple[str | None, str | None]:
    """从 CCPD 文件名第 5 段（索引 4）解码 7 位（2019）或 8 位（2020 绿牌）车牌文本。

    返回 (plate_str, None) 表示成功；返回 (None, reason) 表示解码失败或不合规。
    """
    stem = Path(filename).stem
    parts = stem.split("-")
    if len(parts) < 5:
        return None, f"segment_count_lt_5({len(parts)})"

    plate_seg = parts[4]
    tokens = plate_seg.split("_")
    if len(tokens) not in (7, 8):
        return None, f"unsupported_plate_length({len(tokens)})"

    try:
        indices = [int(tok) for tok in tokens]
    except ValueError:
        return None, f"non_integer_token({plate_seg})"

    prov_idx = indices[0]
    alpha_idx = indices[1]
    ad_indices = indices[2:]

    if not (0 <= prov_idx < len(CCPD_PROVINCES)):
        return None, f"province_idx_out_of_range({prov_idx})"
    if not (0 <= alpha_idx < len(CCPD_ALPHABETS)):
        return None, f"alphabet_idx_out_of_range({alpha_idx})"
    for pos, ad_idx in enumerate(ad_indices, start=2):
        if not (0 <= ad_idx < len(CCPD_ADS)):
            return None, f"ad_idx_out_of_range(pos={pos},val={ad_idx})"

    chars = [CCPD_PROVINCES[prov_idx], CCPD_ALPHABETS[alpha_idx]]
    chars.extend(CCPD_ADS[i] for i in ad_indices)
    plate = "".join(chars)

    if "O" in plate:
        return None, f"placeholder_O_present({plate})"
    if not CHINESE_PLATE_FULL_PATTERN.fullmatch(plate):
        return None, f"regex_validation_failed({plate})"

    return plate, None


# ---------------- 车牌规范化与 OCR 候选提取 ---------------- #
def normalize_plate(raw: str | None) -> str:
    if not raw:
        return ""
    return PLATE_SEPARATOR_PATTERN.sub("", raw.strip()).upper()


def extract_plate_candidates_from_lines(lines: list[str]) -> list[str]:
    """从 OCR 文本行中提取所有 7/8 位中国车牌候选串（保序去重）。"""
    candidates: list[str] = []
    seen: set[str] = set()
    for line in lines:
        normalized = normalize_plate(line)
        if not normalized:
            continue
        for match in CHINESE_PLATE_EXTRACT_PATTERN.findall(normalized):
            if len(match) in (7, 8) and match not in seen:
                seen.add(match)
                candidates.append(match)
    return candidates


# ---------------- YOLOX ONNX 推理（镜像 ai-service/app/yolox_detector.py） ---------------- #
@dataclass(frozen=True)
class DetectionBox:
    x1: float
    y1: float
    x2: float
    y2: float
    confidence: float
    class_id: int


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
    ).astype(np.uint8)
    padded = np.full((input_h, input_w, 3), 114, dtype=np.uint8)
    padded[:resized_h, :resized_w] = resized
    chw = padded.transpose(2, 0, 1)
    tensor = np.ascontiguousarray(chw[np.newaxis, ...], dtype=np.float32)
    return tensor, ratio


def decode_yolox_raw_outputs(
    outputs: np.ndarray,
    input_size: tuple[int, int],
    strides: tuple[int, ...] = (8, 16, 32),
) -> np.ndarray:
    decoded = outputs.copy()
    if decoded.ndim == 3:
        decoded = decoded[0]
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
    decoded[:, :2] = (decoded[:, :2] + grid_cat) * stride_cat
    decoded[:, 2:4] = np.exp(np.clip(decoded[:, 2:4], -20.0, 20.0)) * stride_cat
    return decoded


def nms_boxes(boxes: np.ndarray, scores: np.ndarray, nms_threshold: float) -> list[int]:
    if boxes.shape[0] == 0:
        return []
    x1 = boxes[:, 0]
    y1 = boxes[:, 1]
    x2 = boxes[:, 2]
    y2 = boxes[:, 3]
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
        iou = np.where(union > 0.0, inter / union, 0.0)
        order = rest[iou <= nms_threshold]
    return keep


def postprocess_yolox_outputs(
    raw_outputs: np.ndarray,
    input_size: tuple[int, int],
    ratio: float,
    orig_shape: tuple[int, int],
    conf_threshold: float,
    nms_threshold: float,
) -> list[DetectionBox]:
    preds = raw_outputs[0] if raw_outputs.ndim == 3 else raw_outputs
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
        if cls_int not in TARGET_CLASS_IDS:
            continue
        cls_mask = class_ids == cls_id
        cls_boxes = boxes[cls_mask]
        cls_confs = confidences[cls_mask]
        keep = nms_boxes(cls_boxes, cls_confs, nms_threshold)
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
                )
            )
    results.sort(key=lambda d: d.confidence, reverse=True)
    return results


class YoloxOnnxDetector:
    def __init__(
        self,
        onnx_path: Path,
        conf_threshold: float = 0.35,
        nms_threshold: float = 0.45,
        device: str = "auto",
    ) -> None:
        if not onnx_path.is_file() or onnx_path.stat().st_size == 0:
            raise FileNotFoundError(f"ONNX 模型文件不存在或为空：{onnx_path}")

        available = ort.get_available_providers()
        if device == "cuda":
            if "CUDAExecutionProvider" not in available:
                raise RuntimeError(
                    f"指定了 --device cuda，但当前 onnxruntime 可用 providers={available}"
                )
            providers = ["CUDAExecutionProvider", "CPUExecutionProvider"]
        elif device == "cpu":
            providers = ["CPUExecutionProvider"]
        else:
            providers = (
                ["CUDAExecutionProvider", "CPUExecutionProvider"]
                if "CUDAExecutionProvider" in available
                else ["CPUExecutionProvider"]
            )

        self.session = ort.InferenceSession(str(onnx_path), providers=providers)
        self.active_providers = self.session.get_providers()

        inp = self.session.get_inputs()[0]
        self.input_name: str = inp.name
        if (
            len(inp.shape) == 4
            and isinstance(inp.shape[2], int)
            and isinstance(inp.shape[3], int)
        ):
            self.input_size: tuple[int, int] = (int(inp.shape[2]), int(inp.shape[3]))
        else:
            self.input_size = (640, 640)

        self.conf_threshold = conf_threshold
        self.nms_threshold = nms_threshold

    def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
        tensor, ratio = preprocess_yolox(image_bgr, self.input_size)
        raw_outputs = self.session.run(None, {self.input_name: tensor})[0]
        return postprocess_yolox_outputs(
            raw_outputs=raw_outputs,
            input_size=self.input_size,
            ratio=ratio,
            orig_shape=(image_bgr.shape[0], image_bgr.shape[1]),
            conf_threshold=self.conf_threshold,
            nms_threshold=self.nms_threshold,
        )


# ---------------- RapidOCR 封装（优先 rapidocr v3，回退 rapidocr_onnxruntime） ---------------- #
def _pkg_version(dist_name: str) -> str | None:
    try:
        return importlib.metadata.version(dist_name)
    except importlib.metadata.PackageNotFoundError:
        return None


class RapidOcrWrapper:
    def __init__(self, model_dir: Path | None = None) -> None:
        self.engine_name: str = ""
        self._engine: Any = None
        self._backend: str = ""

        try:
            from rapidocr import RapidOCR  # type: ignore[import-not-found]

            ver = _pkg_version("rapidocr")
            self.engine_name = f"rapidocr=={ver}" if ver else "rapidocr"
            self._backend = "rapidocr_v3"
            if model_dir is not None:
                self._engine = RapidOCR(
                    params={"Global.model_root_dir": str(model_dir)}
                )
            else:
                self._engine = RapidOCR()
            return
        except ImportError:
            pass

        try:
            from rapidocr_onnxruntime import RapidOCR  # type: ignore[import-not-found]

            ver = _pkg_version("rapidocr-onnxruntime")
            self.engine_name = (
                f"rapidocr_onnxruntime=={ver}" if ver else "rapidocr_onnxruntime"
            )
            self._backend = "rapidocr_onnxruntime"
            self._engine = RapidOCR()
            return
        except ImportError as exc:
            raise RuntimeError(
                "未找到可用的 RapidOCR 引擎：请安装 rapidocr（推荐 v3）或 rapidocr_onnxruntime。"
            ) from exc

    def recognize_lines(self, image_bgr: np.ndarray) -> list[str]:
        output = self._engine(image_bgr)
        if output is None:
            return []

        # rapidocr v3: RapidOCROutput 对象，含 .txts 属性
        if hasattr(output, "txts"):
            txts = getattr(output, "txts", None)
            if not txts:
                return []
            return [str(t) for t in txts if t is not None]

        # rapidocr_onnxruntime（或旧版 tuple 返回）：(result_list, elapse)
        if isinstance(output, tuple) and len(output) >= 1:
            items = output[0]
            if not items:
                return []
            lines: list[str] = []
            for item in items:
                if isinstance(item, (list, tuple)) and len(item) >= 2 and item[1] is not None:
                    lines.append(str(item[1]))
            return lines

        return []

    def recognize_plates(self, image_bgr: np.ndarray) -> list[str]:
        lines = self.recognize_lines(image_bgr)
        return extract_plate_candidates_from_lines(lines)


# ---------------- 工具函数 ---------------- #
def collect_images(root_dir: Path, recursive: bool) -> list[Path]:
    if not root_dir.is_dir():
        raise FileNotFoundError(f"图片目录不存在：{root_dir}")
    iterator = root_dir.rglob("*") if recursive else root_dir.iterdir()
    files = [
        p
        for p in iterator
        if p.is_file()
        and not p.name.startswith(".")
        and p.suffix.lower() in IMAGE_EXTENSIONS
    ]
    files.sort(key=lambda p: str(p.relative_to(root_dir)))
    return files


def crop_expanded_box(
    image_bgr: np.ndarray,
    box: DetectionBox,
    expand: float = 0.10,
) -> np.ndarray | None:
    """按系统契约（element_verifier.py:448-457）四边各外扩 expand 比例后裁剪。"""
    h, w = image_bgr.shape[:2]
    bw = box.x2 - box.x1
    bh = box.y2 - box.y1
    x1 = max(0, int(np.floor(box.x1 - bw * expand)))
    y1 = max(0, int(np.floor(box.y1 - bh * expand)))
    x2 = min(w, int(np.ceil(box.x2 + bw * expand)))
    y2 = min(h, int(np.ceil(box.y2 + bh * expand)))
    if x2 - x1 < 8 or y2 - y1 < 8:
        return None
    return image_bgr[y1:y2, x1:x2]


def write_json_atomic(path: Path, payload: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = path.with_suffix(path.suffix + ".tmp")
    with tmp_path.open("w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, indent=2)
    os.replace(tmp_path, path)


# ---------------- 模式 1：消融实验（整图 OCR vs YOLOX+OCR 级联） ---------------- #
def run_ablation(args: argparse.Namespace) -> int:
    test_dir: Path = args.test_dir
    out_path: Path = args.output or DEFAULT_ABLATION_OUT
    images = collect_images(test_dir, recursive=False)
    total_images = len(images)
    if total_images == 0:
        raise RuntimeError(f"test 集图片目录为空：{test_dir}")

    detector = YoloxOnnxDetector(
        onnx_path=args.onnx,
        conf_threshold=args.conf,
        nms_threshold=args.nms,
        device=args.device,
    )
    ocr = RapidOcrWrapper(model_dir=args.ocr_model_dir)

    print(
        f"[ablation] start: images={total_images}, onnx={args.onnx}, "
        f"input_size={detector.input_size}, ort_providers={detector.active_providers}, "
        f"ocr_engine={ocr.engine_name}, conf={args.conf}, nms={args.nms}, expand={args.expand}",
        flush=True,
    )

    t0 = time.monotonic()
    evaluated = 0
    decode_failed = 0
    error_count = 0

    method_a_success = 0
    method_b_success = 0
    plate_detected_count = 0

    both_pass = 0
    both_fail = 0
    a_fail_b_pass = 0
    a_pass_b_fail = 0

    by_len: dict[str, dict[str, int]] = {
        "7": {"evaluated": 0, "a_success": 0, "b_success": 0, "plate_detected": 0},
        "8": {"evaluated": 0, "a_success": 0, "b_success": 0, "plate_detected": 0},
    }

    failure_samples: list[dict[str, Any]] = []
    decode_failed_samples: list[dict[str, str]] = []
    error_samples: list[dict[str, str]] = []

    for idx, img_path in enumerate(images, start=1):
        gt_plate, decode_err = decode_ccpd_plate(img_path.name)
        if gt_plate is None:
            decode_failed += 1
            print(
                f"[WARN] 解码车牌真值失败并跳过 ({decode_err}): {img_path.name}",
                file=sys.stderr,
                flush=True,
            )
            if len(decode_failed_samples) < 20:
                decode_failed_samples.append(
                    {"filename": img_path.name, "reason": decode_err or "unknown"}
                )
        else:
            try:
                image_bgr = cv2.imread(str(img_path), cv2.IMREAD_COLOR)
                if image_bgr is None or image_bgr.size == 0:
                    raise ValueError("cv2.imread 返回空图像")

                # 方法 A：整图直接送 OCR
                a_candidates = ocr.recognize_plates(image_bgr)
                a_ok = gt_plate in a_candidates

                # 方法 B：YOLOX 检出最高置信 license_plate 框 -> 外扩 10% 裁剪 -> OCR
                detections = detector.detect(image_bgr)
                plate_boxes = [d for d in detections if d.class_id == PLATE_CLASS_ID]

                b_plate_detected = len(plate_boxes) > 0
                b_plate_conf: float | None = None
                b_candidates: list[str] = []
                b_ok = False

                if b_plate_detected:
                    top_plate = plate_boxes[0]  # detections 已按置信度降序排列
                    b_plate_conf = top_plate.confidence
                    crop = crop_expanded_box(image_bgr, top_plate, expand=args.expand)
                    if crop is not None:
                        b_candidates = ocr.recognize_plates(crop)
                        b_ok = gt_plate in b_candidates

                evaluated += 1
                len_key = str(len(gt_plate))
                by_len[len_key]["evaluated"] += 1

                if a_ok:
                    method_a_success += 1
                    by_len[len_key]["a_success"] += 1
                if b_plate_detected:
                    plate_detected_count += 1
                    by_len[len_key]["plate_detected"] += 1
                if b_ok:
                    method_b_success += 1
                    by_len[len_key]["b_success"] += 1

                if a_ok and b_ok:
                    both_pass += 1
                elif not a_ok and b_ok:
                    a_fail_b_pass += 1
                elif a_ok and not b_ok:
                    a_pass_b_fail += 1
                else:
                    both_fail += 1

                if not b_ok and len(failure_samples) < 20:
                    failure_samples.append(
                        {
                            "filename": img_path.name,
                            "gt_plate": gt_plate,
                            "a_candidates": a_candidates,
                            "b_candidates": b_candidates,
                            "a_success": a_ok,
                            "b_plate_detected": b_plate_detected,
                            "b_plate_conf": b_plate_conf,
                        }
                    )
            except Exception as exc:
                error_count += 1
                print(
                    f"[WARN] 处理图片异常并跳过 ({img_path.name}): {exc}",
                    file=sys.stderr,
                    flush=True,
                )
                if len(error_samples) < 20:
                    error_samples.append({"filename": img_path.name, "error": str(exc)})

        if idx % args.progress_interval == 0 or idx == total_images:
            elapsed = time.monotonic() - t0
            a_acc = (method_a_success / evaluated) if evaluated else 0.0
            b_acc = (method_b_success / evaluated) if evaluated else 0.0
            det_rate = (plate_detected_count / evaluated) if evaluated else 0.0
            print(
                f"[ablation] {idx}/{total_images} "
                f"(eval={evaluated}, decode_skip={decode_failed}, err={error_count}) | "
                f"A_acc={a_acc:.4f} ({method_a_success}/{evaluated}), "
                f"B_acc={b_acc:.4f} ({method_b_success}/{evaluated}), "
                f"plate_det={det_rate:.4f} | {elapsed:.1f}s",
                flush=True,
            )

    a_accuracy = round(method_a_success / evaluated, 6) if evaluated else 0.0
    b_accuracy = round(method_b_success / evaluated, 6) if evaluated else 0.0
    plate_det_rate = round(plate_detected_count / evaluated, 6) if evaluated else 0.0

    by_plate_length_out: dict[str, dict[str, Any]] = {}
    for k, st in by_len.items():
        n = st["evaluated"]
        by_plate_length_out[k] = {
            "evaluated": n,
            "method_a_success_count": st["a_success"],
            "method_a_accuracy": round(st["a_success"] / n, 6) if n else 0.0,
            "method_b_success_count": st["b_success"],
            "method_b_accuracy": round(st["b_success"] / n, 6) if n else 0.0,
            "plate_detected_count": st["plate_detected"],
            "plate_detection_rate": round(st["plate_detected"] / n, 6) if n else 0.0,
        }

    result: dict[str, Any] = {
        "mode": "ablation",
        "ocr_engine": ocr.engine_name,
        "ort_providers": detector.active_providers,
        "config": {
            "onnx_path": str(args.onnx),
            "test_dir": str(test_dir),
            "input_size": list(detector.input_size),
            "conf_threshold": args.conf,
            "nms_threshold": args.nms,
            "plate_expand_ratio": args.expand,
        },
        "total_images": total_images,
        "evaluated_images": evaluated,
        "decode_failed_count": decode_failed,
        "error_count": error_count,
        "method_a_success_count": method_a_success,
        "method_a_accuracy": a_accuracy,
        "method_b_success_count": method_b_success,
        "method_b_accuracy": b_accuracy,
        "plate_detected_count": plate_detected_count,
        "plate_detection_rate": plate_det_rate,
        "comparison_matrix": {
            "both_pass": both_pass,
            "a_fail_b_pass": a_fail_b_pass,
            "a_pass_b_fail": a_pass_b_fail,
            "both_fail": both_fail,
        },
        "by_plate_length": by_plate_length_out,
        "failure_samples": failure_samples,
        "decode_failed_samples": decode_failed_samples,
        "error_samples": error_samples,
        "elapsed_seconds": round(time.monotonic() - t0, 2),
    }

    write_json_atomic(out_path, result)
    print(f"[ablation] 完成，结果已写入：{out_path}", flush=True)
    return 0


# ---------------- 模式 2：无牌负样本误报评估 ---------------- #
def run_negatives(args: argparse.Namespace) -> int:
    neg_dir: Path = args.negatives_dir
    out_path: Path = args.output or DEFAULT_NEGATIVES_OUT
    images = collect_images(neg_dir, recursive=True)
    total_images = len(images)
    if total_images == 0:
        raise RuntimeError(f"无牌负样本目录为空：{neg_dir}")

    detector = YoloxOnnxDetector(
        onnx_path=args.onnx,
        conf_threshold=args.conf,
        nms_threshold=args.nms,
        device=args.device,
    )

    print(
        f"[negatives] start: images={total_images}, onnx={args.onnx}, "
        f"input_size={detector.input_size}, ort_providers={detector.active_providers}, "
        f"conf={args.conf}, nms={args.nms}",
        flush=True,
    )

    t0 = time.monotonic()
    processed = 0
    error_count = 0
    plate_fp_count = 0
    vehicle_detected_count = 0

    all_fp_records: list[dict[str, Any]] = []
    error_samples: list[dict[str, str]] = []

    for idx, img_path in enumerate(images, start=1):
        rel_name = str(img_path.relative_to(neg_dir))
        try:
            image_bgr = cv2.imread(str(img_path), cv2.IMREAD_COLOR)
            if image_bgr is None or image_bgr.size == 0:
                raise ValueError("cv2.imread 返回空图像")

            detections = detector.detect(image_bgr)
            plate_boxes = [d for d in detections if d.class_id == PLATE_CLASS_ID]
            vehicle_boxes = [d for d in detections if d.class_id == VEHICLE_CLASS_ID]

            processed += 1
            if plate_boxes:
                plate_fp_count += 1
                all_fp_records.append(
                    {
                        "filename": rel_name,
                        "max_confidence": plate_boxes[0].confidence,
                        "plate_box_count": len(plate_boxes),
                    }
                )
            if vehicle_boxes:
                vehicle_detected_count += 1
        except Exception as exc:
            error_count += 1
            print(
                f"[WARN] 处理负样本异常并跳过 ({rel_name}): {exc}",
                file=sys.stderr,
                flush=True,
            )
            if len(error_samples) < 20:
                error_samples.append({"filename": rel_name, "error": str(exc)})

        if idx % args.progress_interval == 0 or idx == total_images:
            elapsed = time.monotonic() - t0
            fp_rate = (plate_fp_count / processed) if processed else 0.0
            veh_rate = (vehicle_detected_count / processed) if processed else 0.0
            print(
                f"[negatives] {idx}/{total_images} "
                f"(proc={processed}, err={error_count}) | "
                f"plate_fp={plate_fp_count}/{processed} ({fp_rate:.4f}), "
                f"vehicle_det={vehicle_detected_count}/{processed} ({veh_rate:.4f}) | "
                f"{elapsed:.1f}s",
                flush=True,
            )

    # 按最高置信度降序保留前 20 条误报样例，便于优先分析高置信误报
    all_fp_records.sort(key=lambda r: (-r["max_confidence"], r["filename"]))
    top20_fp = all_fp_records[:20]

    fp_rate_final = round(plate_fp_count / processed, 6) if processed else 0.0
    veh_rate_final = round(vehicle_detected_count / processed, 6) if processed else 0.0

    result: dict[str, Any] = {
        "mode": "negatives",
        "ort_providers": detector.active_providers,
        "config": {
            "onnx_path": str(args.onnx),
            "negatives_dir": str(neg_dir),
            "input_size": list(detector.input_size),
            "conf_threshold": args.conf,
            "nms_threshold": args.nms,
        },
        "total_images": total_images,
        "processed_images": processed,
        "error_count": error_count,
        "plate_false_positive_count": plate_fp_count,
        "plate_false_positive_rate": fp_rate_final,
        "vehicle_detected_count": vehicle_detected_count,
        "vehicle_detected_rate": veh_rate_final,
        "false_positive_samples": top20_fp,
        "error_samples": error_samples,
        "elapsed_seconds": round(time.monotonic() - t0, 2),
    }

    write_json_atomic(out_path, result)
    print(f"[negatives] 完成，结果已写入：{out_path}", flush=True)
    return 0


# ---------------- CLI 入口 ---------------- #
def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=(
            "阶段 6 评估脚本：--mode ablation（整图 OCR vs YOLOX+OCR 级联消融）或 "
            "--mode negatives（2000 张无牌负样本误报率评估）。"
        )
    )
    parser.add_argument(
        "--mode",
        required=True,
        choices=("ablation", "negatives"),
        help="运行模式：ablation（test 集 OCR 消融）或 negatives（无牌负样本误报统计）",
    )
    parser.add_argument(
        "--onnx",
        type=Path,
        default=DEFAULT_ONNX_PATH,
        help=f"导出的 YOLOX-S ONNX 路径（默认：{DEFAULT_ONNX_PATH}）",
    )
    parser.add_argument(
        "--test-dir",
        type=Path,
        default=DEFAULT_TEST_DIR,
        help=f"test 集图片目录，用于 ablation 模式（默认：{DEFAULT_TEST_DIR}）",
    )
    parser.add_argument(
        "--negatives-dir",
        type=Path,
        default=DEFAULT_NEGATIVES_DIR,
        help=f"无牌负样本根目录，递归扫描，用于 negatives 模式（默认：{DEFAULT_NEGATIVES_DIR}）",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help=(
            f"输出 JSON 路径（默认：ablation -> {DEFAULT_ABLATION_OUT}；"
            f"negatives -> {DEFAULT_NEGATIVES_OUT}）"
        ),
    )
    parser.add_argument(
        "--conf",
        type=float,
        default=0.35,
        help="YOLOX 置信度阈值（默认：0.35，与 ai-service 契约一致）",
    )
    parser.add_argument(
        "--nms",
        type=float,
        default=0.45,
        help="YOLOX 按类 NMS IoU 阈值（默认：0.45，与 ai-service 契约一致）",
    )
    parser.add_argument(
        "--expand",
        type=float,
        default=0.10,
        help="级联模式车牌框四边外扩比例（默认：0.10，与 element_verifier.py 一致）",
    )
    parser.add_argument(
        "--device",
        choices=("auto", "cpu", "cuda"),
        default="auto",
        help="ONNX Runtime 执行设备（默认：auto，优先 CUDA 否则 CPU）",
    )
    parser.add_argument(
        "--ocr-model-dir",
        type=Path,
        default=None,
        help="可选：RapidOCR v3 本地模型根目录（对应 Global.model_root_dir）",
    )
    parser.add_argument(
        "--progress-interval",
        type=int,
        default=100,
        help="进度打印步长（默认每 100 张打印一行）",
    )
    args = parser.parse_args(argv)
    if args.progress_interval < 1:
        parser.error("--progress-interval 必须 >= 1")
    if not (0.0 <= args.conf <= 1.0):
        parser.error("--conf 必须在 [0.0, 1.0] 范围内")
    if not (0.0 <= args.nms <= 1.0):
        parser.error("--nms 必须在 [0.0, 1.0] 范围内")
    if args.expand < 0.0:
        parser.error("--expand 必须 >= 0.0")
    return args


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    if args.mode == "ablation":
        return run_ablation(args)
    return run_negatives(args)


if __name__ == "__main__":
    raise SystemExit(main())
