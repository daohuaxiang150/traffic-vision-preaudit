from __future__ import annotations

import base64
import binascii
import io
import logging
import math
import re
import threading
import warnings
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import cv2
import numpy as np
from PIL import Image, UnidentifiedImageError

from app.config import Settings
from app.plate_chain import PlateChainEngine
from app.schemas import (
    MediaAnnotationGroup,
    VisionAnnotation,
    VisionDefectOutput,
    VisionInspectRequest,
    VisionInspectResponse,
    VisionSubScores,
)
from app.vision_quality import ImageQualityResult, inspect_image_quality
from app.yolox_detector import DetectionBox, YoloxDetector

logger = logging.getLogger(__name__)

_PROVINCE_CHARS = "京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼"
_CITY_CHARS = "A-HJ-Z"
CHINESE_PLATE_PATTERN = re.compile(
    rf"(?:"
    rf"[{_PROVINCE_CHARS}][{_CITY_CHARS}]"
    rf"(?:[DF][A-HJ-NP-Z0-9][0-9]{{4}}|[0-9]{{5}}[DF]"
    rf"|[A-HJ-NP-Z0-9]{{4}}[A-HJ-NP-Z0-9挂学警港澳])"
    rf"|(?<![A-Z0-9])[0-9]{{6}}[使领]"
    rf"|[使领][0-9]{{6}}"
    rf")(?![A-Z0-9挂学警港澳使领])"
)

PLATE_CONF_THRESHOLD = 0.55
VEHICLE_CONSISTENCY_THRESHOLD = 0.45
DEFAULT_MAX_IMAGE_PIXELS = 36_000_000
DEFAULT_MAX_TOTAL_DECODED_BYTES = 20 * 1024 * 1024

_NON_RAPIDOCR_KEYWORDS = ("yolox", "plate_rec", "plate_rectify")
_RAPIDOCR_KEYWORDS = ("ocr", "pp-lcnet", "textline_ori")
_RAPIDOCR_REQUIRED_STAGES = ("det", "cls", "rec")


class ClientImageInputError(ValueError):
    pass


def find_missing_rapidocr_stages(cache_dir: Path) -> tuple[str, ...]:
    if not cache_dir.is_dir():
        return _RAPIDOCR_REQUIRED_STAGES
    found: set[str] = set()
    for fp in cache_dir.rglob("*.onnx"):
        if not fp.is_file() or fp.stat().st_size <= 0:
            continue
        name_lower = fp.name.lower()
        if any(bad in name_lower for bad in _NON_RAPIDOCR_KEYWORDS):
            continue
        if not any(good in name_lower for good in _RAPIDOCR_KEYWORDS):
            continue
        tokens = set(re.split(r"[_\-.]+", fp.stem.lower()))
        for stage in _RAPIDOCR_REQUIRED_STAGES:
            if stage in tokens:
                found.add(stage)
    return tuple(stage for stage in _RAPIDOCR_REQUIRED_STAGES if stage not in found)


def check_rapidocr_models_ready(cache_dir: Path) -> bool:
    return len(find_missing_rapidocr_stages(cache_dir)) == 0


def normalize_plate(raw: str | None) -> str:
    if not raw:
        return ""
    cleaned = re.sub(r"[\s·.\-\u2022\u30fb\uff0e\uff0d_]+", "", raw.strip()).upper()
    return cleaned


def extract_chinese_plate(text: str) -> str | None:
    normalized = normalize_plate(text)
    if not normalized:
        return None
    matches = CHINESE_PLATE_PATTERN.findall(normalized)
    if not matches:
        return None
    for candidate in matches:
        if len(candidate) in (7, 8):
            return candidate
    return None


def remap_roi_polygon_to_normalized_bbox(
    polygon: Any,
    roi_offset_x: int,
    roi_offset_y: int,
    full_w: int,
    full_h: int,
) -> tuple[float, float, float, float]:
    try:
        flat = np.asarray(polygon, dtype=np.float64).ravel()
    except (TypeError, ValueError):
        return 0.0, 0.0, 0.0, 0.0
    if flat.size < 2 or flat.size % 2 != 0:
        return 0.0, 0.0, 0.0, 0.0
    pts = flat.reshape(-1, 2)
    if not np.all(np.isfinite(pts)):
        return 0.0, 0.0, 0.0, 0.0
    xs = (pts[:, 0] + float(roi_offset_x)) / float(max(1, full_w))
    ys = (pts[:, 1] + float(roi_offset_y)) / float(max(1, full_h))
    x1 = round(float(np.clip(np.min(xs), 0.0, 1.0)), 6)
    y1 = round(float(np.clip(np.min(ys), 0.0, 1.0)), 6)
    x2 = round(float(np.clip(np.max(xs), x1, 1.0)), 6)
    y2 = round(float(np.clip(np.max(ys), y1, 1.0)), 6)
    w = round(max(0.0, min(1.0 - x1, x2 - x1)), 6)
    h = round(max(0.0, min(1.0 - y1, y2 - y1)), 6)
    if x1 + w > 1.0:
        w = round(max(0.0, w - 1e-6), 6)
    if y1 + h > 1.0:
        h = round(max(0.0, h - 1e-6), 6)
    return x1, y1, w, h


def compute_five_factor_vision_confidence(
    blur: float,
    exposure: float,
    detection: float,
    plate_ocr: float,
    authenticity: float,
) -> tuple[float, VisionSubScores]:
    b = round(max(0.0, min(100.0, blur)), 2)
    e = round(max(0.0, min(100.0, exposure)), 2)
    d = round(max(0.0, min(100.0, detection)), 2)
    p = round(max(0.0, min(100.0, plate_ocr)), 2)
    a = round(max(0.0, min(100.0, authenticity)), 2)
    total = 0.30 * b + 0.20 * e + 0.20 * d + 0.20 * p + 0.10 * a
    clamped = round(max(0.0, min(100.0, total)), 2)
    return clamped, VisionSubScores(
        blur=b,
        exposure=e,
        detection=d,
        plate_ocr=p,
        authenticity=a,
    )


@dataclass(frozen=True)
class OcrCandidate:
    plate: str
    confidence: float
    bbox: tuple[float, float, float, float]
    source: str = "rapidocr"


class PlateOcrEngine:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.engine = settings.ocr_engine
        self._rapidocr: Any = None
        self.ready = False
        self._infer_lock = threading.Lock()

        if self.engine == "mock":
            self.ready = True
            return

        cache_dir: Path = settings.resolve_model_cache_dir()
        if not check_rapidocr_models_ready(cache_dir):
            self.ready = False
            return

        try:
            from rapidocr import RapidOCR

            self._rapidocr = RapidOCR(
                params={
                    "Global.model_root_dir": str(cache_dir),
                    "EngineConfig.onnxruntime.intra_op_num_threads": (
                        settings.effective_intra_op_threads()
                    ),
                    "EngineConfig.onnxruntime.inter_op_num_threads": 1,
                    "EngineConfig.onnxruntime.enable_cpu_mem_arena": False,
                }
            )
            self.ready = True
        except Exception as ex:
            logger.warning("Failed to initialize RapidOCR from %s: %s", cache_dir, ex)
            self._rapidocr = None
            self.ready = False

    def _has_cached_ocr_models(self, cache_dir: Path) -> bool:
        return check_rapidocr_models_ready(cache_dir)

    def recognize_plates(
        self,
        image_bgr: np.ndarray,
        roi_offset_x: int,
        roi_offset_y: int,
        full_w: int,
        full_h: int,
    ) -> list[OcrCandidate]:
        if not self.ready:
            return []
        if self.engine == "mock":
            return []
        if self._rapidocr is None:
            return []

        try:
            with self._infer_lock:
                output = self._rapidocr(image_bgr)
        except Exception as ex:
            logger.warning("RapidOCR inference failed: %s", ex)
            return []

        boxes = getattr(output, "boxes", None)
        txts = getattr(output, "txts", None)
        scores = getattr(output, "scores", None)
        if boxes is None or txts is None or scores is None:
            return []

        candidates: list[OcrCandidate] = []
        for poly, text, score in zip(boxes, txts, scores):
            plate = extract_chinese_plate(str(text))
            if not plate:
                continue
            conf = round(float(min(1.0, max(0.0, float(score)))), 4)
            bbox = remap_roi_polygon_to_normalized_bbox(
                poly, roi_offset_x, roi_offset_y, full_w, full_h
            )
            candidates.append(
                OcrCandidate(plate=plate, confidence=conf, bbox=bbox, source=self.engine)
            )
        candidates.sort(key=lambda c: c.confidence, reverse=True)
        return candidates


def compute_hsv_histogram(crop_bgr: np.ndarray) -> np.ndarray | None:
    if crop_bgr.size == 0 or crop_bgr.shape[0] < 8 or crop_bgr.shape[1] < 8:
        return None
    hsv = cv2.cvtColor(crop_bgr, cv2.COLOR_BGR2HSV)
    hist = cv2.calcHist([hsv], [0, 1, 2], None, [16, 16, 8], [0, 180, 0, 256, 0, 256])
    cv2.normalize(hist, hist, alpha=0, beta=1, norm_type=cv2.NORM_MINMAX)
    return hist


def decode_base64_bytes(image_base64: str) -> bytes:
    raw = image_base64.strip()
    if "," in raw and raw.lower().startswith("data:"):
        raw = raw.split(",", 1)[1].strip()
    if not raw or not raw.isascii():
        raise ClientImageInputError("Invalid base64 image payload")
    try:
        binary = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError) as ex:
        raise ClientImageInputError("Invalid base64 image payload") from ex
    if not binary:
        raise ClientImageInputError("Empty image_base64 payload")
    return binary


def decode_image_bytes(
    binary: bytes,
    max_image_pixels: int = DEFAULT_MAX_IMAGE_PIXELS,
) -> np.ndarray:
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", Image.DecompressionBombWarning)
            with Image.open(io.BytesIO(binary)) as pil_img:
                img_w, img_h = pil_img.size
    except Image.DecompressionBombError as ex:
        raise ClientImageInputError(
            f"Image pixel count exceeds max_image_pixels limit ({max_image_pixels})"
        ) from ex
    except (UnidentifiedImageError, OSError, ValueError) as ex:
        raise ClientImageInputError("Unable to decode image_base64") from ex

    if img_w <= 0 or img_h <= 0:
        raise ClientImageInputError("Invalid image dimensions")
    if img_w * img_h > max_image_pixels:
        raise ClientImageInputError(
            f"Image resolution {img_w}x{img_h} exceeds max_image_pixels limit ({max_image_pixels})"
        )

    arr = np.frombuffer(binary, dtype=np.uint8)
    img = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if img is None or img.size == 0:
        raise ClientImageInputError("Unable to decode image_base64")
    if img.shape[0] * img.shape[1] > max_image_pixels:
        raise ClientImageInputError(
            f"Image resolution {img.shape[1]}x{img.shape[0]} "
            f"exceeds max_image_pixels limit ({max_image_pixels})"
        )
    return img


def decode_base64_image(
    image_base64: str,
    max_image_pixels: int = DEFAULT_MAX_IMAGE_PIXELS,
) -> np.ndarray:
    binary = decode_base64_bytes(image_base64)
    return decode_image_bytes(binary, max_image_pixels=max_image_pixels)


def _normalized_box_iou(
    box_a: tuple[float, float, float, float],
    box_b: tuple[float, float, float, float],
) -> float:
    ax1, ay1, aw, ah = box_a
    bx1, by1, bw, bh = box_b
    ax2, ay2 = ax1 + aw, ay1 + ah
    bx2, by2 = bx1 + bw, by1 + bh
    ix1, iy1 = max(ax1, bx1), max(ay1, by1)
    ix2, iy2 = min(ax2, bx2), min(ay2, by2)
    inter = max(0.0, ix2 - ix1) * max(0.0, iy2 - iy1)
    if inter <= 0.0:
        return 0.0
    union = max(0.0, aw * ah) + max(0.0, bw * bh) - inter
    return inter / union if union > 0.0 else 0.0


class ElementVerifier:
    def __init__(
        self,
        detector: YoloxDetector,
        ocr_engine: PlateOcrEngine,
        max_image_pixels: int = DEFAULT_MAX_IMAGE_PIXELS,
        max_total_decoded_bytes: int = DEFAULT_MAX_TOTAL_DECODED_BYTES,
        plate_chain: PlateChainEngine | None = None,
    ) -> None:
        self.detector = detector
        self.ocr_engine = ocr_engine
        self.plate_chain = plate_chain
        self.max_image_pixels = max_image_pixels
        self.max_total_decoded_bytes = max_total_decoded_bytes

    def inspect_package(self, request: VisionInspectRequest) -> VisionInspectResponse:
        media_annotations: list[MediaAnnotationGroup] = []
        all_defects: list[VisionDefectOutput] = []
        blur_scores: list[float] = []
        exposure_scores: list[float] = []
        detection_scores: list[float] = []
        appearance_hists: list[np.ndarray] = []

        best_plate: OcrCandidate | None = None
        total_vehicle_count = 0
        total_decoded_bytes = 0
        any_reference_visible = False
        any_suspected_reshoot = False

        detector_degraded = self.detector.engine != "mock" and not self.detector.ready
        ocr_degraded = self.ocr_engine.engine != "mock" and not self.ocr_engine.ready
        engine_degraded = detector_degraded or ocr_degraded

        for item in request.images:
            binary = decode_base64_bytes(item.image_base64)
            total_decoded_bytes += len(binary)
            if total_decoded_bytes > self.max_total_decoded_bytes:
                raise ClientImageInputError("Total image payload exceeds 20MB limit")
            image_bgr = decode_image_bytes(binary, max_image_pixels=self.max_image_pixels)
            h, w = image_bgr.shape[:2]

            detections = self.detector.detect(image_bgr)
            quality: ImageQualityResult = inspect_image_quality(
                image_bgr=image_bgr,
                media_id=item.media_id,
                keyframe_index=item.keyframe_index,
                detections=detections,
            )

            blur_scores.append(quality.blur_score)
            exposure_scores.append(quality.exposure_score)
            all_defects.extend(quality.defects)
            if quality.reference_visible:
                any_reference_visible = True
            if quality.suspected_reshoot:
                any_suspected_reshoot = True

            vehicle_boxes = [d for d in detections if d.category == "VEHICLE"]
            total_vehicle_count += len(vehicle_boxes)
            max_vehicle_conf = max((d.confidence for d in vehicle_boxes), default=0.0)

            plate_candidate, matched_plate_idx = self._cascade_plate_ocr(image_bgr, detections)
            has_valid_plate_in_frame = (
                plate_candidate is not None and plate_candidate.confidence >= PLATE_CONF_THRESHOLD
            )
            if has_valid_plate_in_frame and plate_candidate is not None:
                if best_plate is None or plate_candidate.confidence > best_plate.confidence:
                    best_plate = plate_candidate

            frame_det_score = max(
                max_vehicle_conf * 100.0,
                65.0 if has_valid_plate_in_frame else 0.0,
            )
            detection_scores.append(frame_det_score)

            annotations: list[VisionAnnotation] = []
            for det_idx, det in enumerate(detections):
                if has_valid_plate_in_frame and det_idx == matched_plate_idx:
                    continue
                nx, ny, nw, nh = det.to_normalized(w, h)
                annotations.append(
                    VisionAnnotation(
                        x=nx,
                        y=ny,
                        w=nw,
                        h=nh,
                        label=det.formatted_label(),
                        category=det.category,
                        confidence=det.confidence,
                    )
                )
            if has_valid_plate_in_frame and plate_candidate is not None:
                px, py, pw, ph = plate_candidate.bbox
                annotations.append(
                    VisionAnnotation(
                        x=px,
                        y=py,
                        w=pw,
                        h=ph,
                        label=f"plate:{plate_candidate.plate}",
                        category="PLATE",
                        confidence=plate_candidate.confidence,
                    )
                )

            media_annotations.append(
                MediaAnnotationGroup(
                    media_id=item.media_id,
                    keyframe_index=item.keyframe_index,
                    annotations=annotations,
                )
            )

            valid_plate_for_hist = plate_candidate if has_valid_plate_in_frame else None
            hist = self._extract_vehicle_appearance_hist(
                image_bgr, vehicle_boxes, valid_plate_for_hist
            )
            if hist is not None:
                appearance_hists.append(hist)

        vehicle_consistency = self._compute_vehicle_consistency(appearance_hists)
        vehicle_inconsistent = (
            len(appearance_hists) >= 2 and vehicle_consistency < VEHICLE_CONSISTENCY_THRESHOLD
        )

        detected_plate = best_plate.plate if best_plate is not None else None
        plate_confidence = best_plate.confidence if best_plate is not None else 0.0
        has_valid_plate = detected_plate is not None and plate_confidence >= PLATE_CONF_THRESHOLD
        reported_norm = normalize_plate(request.reported_plate)
        plate_matched = bool(has_valid_plate and reported_norm and detected_plate == reported_norm)

        if engine_degraded:
            reasons: list[str] = []
            if detector_degraded:
                reasons.append("YOLOX 目标检测模型未就绪")
            if ocr_degraded:
                reasons.append("RapidOCR 车牌识别模型未就绪")
            all_defects.append(
                VisionDefectOutput(
                    media_id=None,
                    keyframe_index=None,
                    defect_code="AI_SERVICE_DEGRADED",
                    defect_name="视觉 AI 服务降级运行",
                    severity="RISK",
                    detail_message=f"{'、'.join(reasons)}，视觉要素核查已降级，请人工复核",
                    confidence=1.0,
                    bbox=None,
                )
            )

        if not has_valid_plate:
            if not engine_degraded:
                all_defects.append(
                    VisionDefectOutput(
                        media_id=None,
                        keyframe_index=None,
                        defect_code="VISION_PLATE_UNCLEAR",
                        defect_name="车牌模糊或无法有效识别",
                        severity="SOFT",
                        detail_message=(
                            "全包图像均未稳定识别到有效中国机动车号牌（置信度阈值 0.55）"
                        ),
                        confidence=round(1.0 - plate_confidence, 4),
                        bbox=None,
                    )
                )
        elif reported_norm and not plate_matched:
            all_defects.append(
                VisionDefectOutput(
                    media_id=None,
                    keyframe_index=None,
                    defect_code="VISION_PLATE_MISMATCH",
                    defect_name="识别车牌与申报车牌不一致",
                    severity="SOFT",
                    detail_message=(
                        f"OCR 识别车牌({detected_plate})与申报车牌({reported_norm})不一致"
                    ),
                    confidence=plate_confidence,
                    bbox=None,
                )
            )

        if self.detector.ready and total_vehicle_count == 0 and not has_valid_plate:
            all_defects.append(
                VisionDefectOutput(
                    media_id=None,
                    keyframe_index=None,
                    defect_code="VISION_VEHICLE_NOT_DETECTED",
                    defect_name="画面未检出目标车辆",
                    severity="SOFT",
                    detail_message="目标检测未检出机动车且未能识别有效车牌",
                    confidence=0.80,
                    bbox=None,
                )
            )

        if vehicle_inconsistent:
            all_defects.append(
                VisionDefectOutput(
                    media_id=None,
                    keyframe_index=None,
                    defect_code="VISION_VEHICLE_INCONSISTENT",
                    defect_name="多图目标车辆外观不一致",
                    severity="RISK",
                    detail_message=(
                        f"多图车身 HSV 外观相关性为 {vehicle_consistency:.2f}，低于 0.45 阈值"
                    ),
                    confidence=round(1.0 - vehicle_consistency, 4),
                    bbox=None,
                )
            )

        if not any_reference_visible:
            all_defects.append(
                VisionDefectOutput(
                    media_id=None,
                    keyframe_index=None,
                    defect_code="VISION_REFERENCE_MISSING",
                    defect_name="画面缺乏周边参照物或标识线索",
                    severity="SOFT",
                    detail_message="主车辆占屏过高或缺乏周边交通标识、道路标线与背景参照物",
                    confidence=0.78,
                    bbox=None,
                )
            )

        q_blur = float(np.mean(blur_scores)) if blur_scores else 0.0
        q_exposure = float(np.mean(exposure_scores)) if exposure_scores else 0.0
        q_detection = float(np.mean(detection_scores)) if detection_scores else 0.0

        if has_valid_plate:
            q_plate = plate_confidence * 100.0
            if reported_norm and not plate_matched:
                q_plate *= 0.7
        else:
            q_plate = 20.0

        q_auth = 100.0
        if any_suspected_reshoot:
            q_auth -= 50.0
        if vehicle_inconsistent:
            q_auth -= 40.0
        q_auth = max(0.0, q_auth)

        vision_confidence, sub_scores = compute_five_factor_vision_confidence(
            blur=q_blur,
            exposure=q_exposure,
            detection=q_detection,
            plate_ocr=q_plate,
            authenticity=q_auth,
        )
        if engine_degraded:
            vision_confidence = 50.0

        if best_plate is not None and best_plate.source == "plate_chain":
            ocr_engine_used = "plate_chain"
        elif self.plate_chain is not None and self.plate_chain.ready:
            ocr_engine_used = f"plate_chain+{self.ocr_engine.engine}"
        else:
            ocr_engine_used = self.ocr_engine.engine

        return VisionInspectResponse(
            vision_confidence=vision_confidence,
            sub_scores=sub_scores,
            detected_plate=detected_plate,
            plate_confidence=round(plate_confidence, 4),
            plate_matched=plate_matched,
            vehicle_detected=total_vehicle_count > 0,
            vehicle_count=total_vehicle_count,
            vehicle_consistency_score=round(vehicle_consistency, 4),
            reference_visible=any_reference_visible,
            suspected_reshoot=any_suspected_reshoot,
            detector_engine_used=self.detector.engine,
            ocr_engine_used=ocr_engine_used,
            media_annotations=media_annotations,
            defects=all_defects,
        )

    def _find_overlapping_plate_idx(
        self,
        candidate_bbox: tuple[float, float, float, float],
        detections: list[DetectionBox],
        img_w: int,
        img_h: int,
    ) -> int | None:
        best_idx: int | None = None
        best_iou = 0.0
        for det_idx, det in enumerate(detections):
            if det.category != "PLATE":
                continue
            iou = _normalized_box_iou(candidate_bbox, det.to_normalized(img_w, img_h))
            if iou >= 0.3 and iou > best_iou:
                best_iou = iou
                best_idx = det_idx
        return best_idx

    def _recognize_plate_box_with_chain(
        self,
        crop_bgr: np.ndarray,
        box: DetectionBox,
        roi_offset_x: int,
        roi_offset_y: int,
        full_w: int,
        full_h: int,
    ) -> OcrCandidate | None:
        if self.plate_chain is None or not self.plate_chain.ready:
            return None
        result = self.plate_chain.recognize_crop(crop_bgr)
        normalized_raw = normalize_plate(result.text)
        plate = extract_chinese_plate(normalized_raw)
        if not plate or normalized_raw != plate:
            return None
        if not math.isfinite(result.confidence):
            return None
        conf = round(float(min(1.0, max(0.0, result.confidence))), 4)
        if result.rectified and result.corners_px is not None:
            bbox = remap_roi_polygon_to_normalized_bbox(
                result.corners_px, roi_offset_x, roi_offset_y, full_w, full_h
            )
            if bbox[2] <= 0.0 or bbox[3] <= 0.0:
                bbox = box.to_normalized(full_w, full_h)
        else:
            bbox = box.to_normalized(full_w, full_h)
        return OcrCandidate(plate=plate, confidence=conf, bbox=bbox, source="plate_chain")

    def _cascade_plate_ocr(
        self,
        image_bgr: np.ndarray,
        detections: list[DetectionBox],
    ) -> tuple[OcrCandidate | None, int | None]:
        h, w = image_bgr.shape[:2]
        roi_targets: list[tuple[int | None, DetectionBox, float]] = []

        for det_idx, det in enumerate(detections):
            if det.category == "PLATE":
                roi_targets.append((det_idx, det, 0.10))

        vehicle_boxes = [d for d in detections if d.category == "VEHICLE"]
        if vehicle_boxes:
            primary = max(vehicle_boxes, key=lambda d: (d.x2 - d.x1) * (d.y2 - d.y1))
            roi_targets.append((None, primary, 0.05))

        best: OcrCandidate | None = None
        best_plate_det_idx: int | None = None
        for det_idx, box, expand in roi_targets:
            bw = box.x2 - box.x1
            bh = box.y2 - box.y1
            x1 = max(0, int(np.floor(box.x1 - bw * expand)))
            y1 = max(0, int(np.floor(box.y1 - bh * expand)))
            x2 = min(w, int(np.ceil(box.x2 + bw * expand)))
            y2 = min(h, int(np.ceil(box.y2 + bh * expand)))
            if x2 - x1 < 8 or y2 - y1 < 8:
                continue
            crop = image_bgr[y1:y2, x1:x2]
            if det_idx is not None:
                chain_candidate = self._recognize_plate_box_with_chain(
                    crop, box, x1, y1, w, h
                )
                if chain_candidate is not None and (
                    best is None or chain_candidate.confidence > best.confidence
                ):
                    best = chain_candidate
                    best_plate_det_idx = det_idx
                if best is not None and best.confidence >= PLATE_CONF_THRESHOLD:
                    return best, best_plate_det_idx
            candidates = self.ocr_engine.recognize_plates(crop, x1, y1, w, h)
            if candidates and (best is None or candidates[0].confidence > best.confidence):
                best = candidates[0]
                best_plate_det_idx = det_idx
            if best is not None and best.confidence >= PLATE_CONF_THRESHOLD:
                if best_plate_det_idx is None:
                    best_plate_det_idx = self._find_overlapping_plate_idx(
                        best.bbox, detections, w, h
                    )
                return best, best_plate_det_idx

        full_candidates = self.ocr_engine.recognize_plates(image_bgr, 0, 0, w, h)
        if full_candidates and (best is None or full_candidates[0].confidence > best.confidence):
            best = full_candidates[0]
            best_plate_det_idx = None
        if best is not None and best_plate_det_idx is None:
            best_plate_det_idx = self._find_overlapping_plate_idx(best.bbox, detections, w, h)
        return best, best_plate_det_idx

    def _extract_vehicle_appearance_hist(
        self,
        image_bgr: np.ndarray,
        vehicle_boxes: list[DetectionBox],
        plate_candidate: OcrCandidate | None,
    ) -> np.ndarray | None:
        h, w = image_bgr.shape[:2]
        if vehicle_boxes:
            primary = max(vehicle_boxes, key=lambda d: (d.x2 - d.x1) * (d.y2 - d.y1))
            x1 = max(0, int(primary.x1))
            y1 = max(0, int(primary.y1))
            x2 = min(w, int(primary.x2))
            y2 = min(h, int(primary.y2))
            return compute_hsv_histogram(image_bgr[y1:y2, x1:x2])

        if plate_candidate is not None:
            px, py, pw, ph = plate_candidate.bbox
            cx = (px + pw / 2.0) * w
            cy = (py + ph / 2.0) * h
            rx = max(pw * w * 2.5, w * 0.18)
            ry = max(ph * h * 3.0, h * 0.18)
            x1 = max(0, int(cx - rx))
            y1 = max(0, int(cy - ry))
            x2 = min(w, int(cx + rx))
            y2 = min(h, int(cy + ry))
            return compute_hsv_histogram(image_bgr[y1:y2, x1:x2])

        return None

    def _compute_vehicle_consistency(self, hists: list[np.ndarray]) -> float:
        if len(hists) < 2:
            return 1.0
        min_corr = 1.0
        for i in range(len(hists)):
            for j in range(i + 1, len(hists)):
                corr = float(cv2.compareHist(hists[i], hists[j], cv2.HISTCMP_CORREL))
                clamped = max(0.0, min(1.0, corr))
                if clamped < min_corr:
                    min_corr = clamped
        return min_corr
