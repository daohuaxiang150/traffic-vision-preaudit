from __future__ import annotations

from dataclasses import dataclass

import cv2
import numpy as np

from app.schemas import DefectBbox, VisionDefectOutput
from app.yolox_detector import DetectionBox

_MOIRE_WINDOW: np.ndarray = np.outer(np.hanning(256), np.hanning(256)).astype(np.float32)
_MOIRE_YY, _MOIRE_XX = np.ogrid[:256, :256]
_MOIRE_DIST = np.sqrt((_MOIRE_YY - 128) ** 2 + (_MOIRE_XX - 128) ** 2)
_MOIRE_VALID_BAND: np.ndarray = (
    (_MOIRE_DIST >= 18.0)
    & (_MOIRE_DIST <= 115.0)
    & (np.abs(_MOIRE_YY - 128) > 3)
    & (np.abs(_MOIRE_XX - 128) > 3)
)


def _clamp_bbox_coords(
    x: float,
    y: float,
    w: float,
    h: float,
    decimals: int = 4,
) -> tuple[float, float, float, float]:
    bx = round(max(0.0, min(1.0, x)), decimals)
    by = round(max(0.0, min(1.0, y)), decimals)
    bw = round(max(0.0, min(1.0 - bx, w)), decimals)
    bh = round(max(0.0, min(1.0 - by, h)), decimals)
    step = 10.0 ** (-decimals)
    if bx + bw > 1.0:
        bw = round(max(0.0, bw - step), decimals)
    if by + bh > 1.0:
        bh = round(max(0.0, bh - step), decimals)
    return bx, by, bw, bh


@dataclass(frozen=True)
class ImageQualityResult:
    laplacian_var: float
    blur_score: float
    exposure_score: float
    overexposed_ratio: float
    underexposed_ratio: float
    backlight: bool
    occlusion_risk: bool
    has_screen_border: bool
    has_moire: bool
    suspected_reshoot: bool
    reference_visible: bool
    background_entropy: float
    defects: list[VisionDefectOutput]


def compute_mask_bbox(
    mask: np.ndarray,
    label: str,
    keyframe_index: int | None,
) -> DefectBbox:
    h, w = mask.shape[:2]
    ys, xs = np.where(mask)
    if xs.size == 0 or ys.size == 0:
        return DefectBbox(x=0.1, y=0.1, w=0.8, h=0.8, label=label, keyframe_index=keyframe_index)
    x1 = max(0.0, min(1.0, float(np.min(xs)) / max(1, w)))
    y1 = max(0.0, min(1.0, float(np.min(ys)) / max(1, h)))
    x2 = max(x1, min(1.0, float(np.max(xs) + 1) / max(1, w)))
    y2 = max(y1, min(1.0, float(np.max(ys) + 1) / max(1, h)))
    bx = min(x1, 0.99)
    by = min(y1, 0.99)
    bw = min(max(0.0, 1.0 - bx), max(0.01, x2 - bx))
    bh = min(max(0.0, 1.0 - by), max(0.01, y2 - by))
    cx, cy, cw, ch = _clamp_bbox_coords(bx, by, bw, bh, decimals=4)
    return DefectBbox(
        x=cx,
        y=cy,
        w=cw,
        h=ch,
        label=label,
        keyframe_index=keyframe_index,
    )


def compute_blur_tile_bbox(
    gray: np.ndarray,
    keyframe_index: int | None,
) -> DefectBbox:
    h, w = gray.shape[:2]
    if h < 3 or w < 3:
        return DefectBbox(
            x=0.0,
            y=0.0,
            w=1.0,
            h=1.0,
            label="清晰度偏低区域",
            keyframe_index=keyframe_index,
        )
    rows, cols = 3, 3
    tile_h = max(1, h // rows)
    tile_w = max(1, w // cols)
    min_var = float("inf")
    best = (0.15, 0.15, 0.70, 0.70)
    for r in range(rows):
        for c in range(cols):
            y1 = r * tile_h
            x1 = c * tile_w
            y2 = h if r == rows - 1 else (r + 1) * tile_h
            x2 = w if c == cols - 1 else (c + 1) * tile_w
            patch = gray[y1:y2, x1:x2]
            if patch.size == 0:
                continue
            var = float(cv2.Laplacian(patch, cv2.CV_64F).var())
            if var < min_var:
                min_var = var
                best = (x1 / w, y1 / h, (x2 - x1) / w, (y2 - y1) / h)
    bx, by, bw, bh = _clamp_bbox_coords(best[0], best[1], best[2], best[3], decimals=4)
    return DefectBbox(
        x=bx,
        y=by,
        w=bw,
        h=bh,
        label="清晰度偏低区域",
        keyframe_index=keyframe_index,
    )


def detect_screen_border(hsv: np.ndarray) -> bool:
    v = hsv[:, :, 2]
    h, w = v.shape[:2]
    bh = max(4, int(h * 0.06))
    bw = max(4, int(w * 0.06))
    if h < bh * 4 or w < bw * 4:
        return False

    top = v[:bh, :]
    bottom = v[h - bh :, :]
    left = v[:, :bw]
    right = v[:, w - bw :]
    inner = v[bh : h - bh, bw : w - bw]

    edge_means = [float(np.mean(s)) for s in (top, bottom, left, right)]
    edge_stds = [float(np.std(s)) for s in (top, bottom, left, right)]
    inner_mean = float(np.mean(inner))

    all_dark = all(m < 55.0 for m in edge_means)
    uniform_bezel = all(s < 42.0 for s in edge_stds)
    contrast_ok = inner_mean - max(edge_means) > 35.0
    return all_dark and uniform_bezel and contrast_ok


def detect_moire_pattern(gray: np.ndarray) -> bool:
    h, w = gray.shape[:2]
    y1, y2 = int(h * 0.1), int(h * 0.9)
    x1, x2 = int(w * 0.1), int(w * 0.9)
    crop = gray[y1:y2, x1:x2]
    if crop.shape[0] < 64 or crop.shape[1] < 64:
        return False

    resized = cv2.resize(crop, (256, 256), interpolation=cv2.INTER_AREA).astype(np.float32)
    resized = resized - float(np.mean(resized))
    fft = np.fft.fftshift(np.fft.fft2(resized * _MOIRE_WINDOW))
    mag = np.abs(fft)

    band_vals = mag[_MOIRE_VALID_BAND]
    if band_vals.size == 0:
        return False

    median_val = float(np.median(band_vals))
    if median_val <= 1e-6:
        return False

    peak_ratio = float(np.max(band_vals)) / median_val
    strong_peaks = int(np.sum(band_vals > median_val * 20.0))
    return peak_ratio >= 35.0 and strong_peaks >= 2


def detect_traffic_sign_or_marking_cues(
    hsv: np.ndarray,
    primary_vehicle: DetectionBox | None = None,
) -> bool:
    h, w = hsv.shape[:2]
    total_area = float(h * w)
    if total_area <= 0:
        return False

    bg_mask = np.ones((h, w), dtype=bool)
    if primary_vehicle is not None:
        vx1 = max(0, int(primary_vehicle.x1))
        vy1 = max(0, int(primary_vehicle.y1))
        vx2 = min(w, int(primary_vehicle.x2))
        vy2 = min(h, int(primary_vehicle.y2))
        bg_mask[vy1:vy2, vx1:vx2] = False

    h_ch = hsv[:, :, 0]
    s_ch = hsv[:, :, 1]
    v_ch = hsv[:, :, 2]

    red_mask = (
        (((h_ch <= 10) | (h_ch >= 170)) & (s_ch >= 90) & (v_ch >= 70) & bg_mask).astype(np.uint8)
        * 255
    )
    contours, _ = cv2.findContours(red_mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    for cnt in contours:
        area = cv2.contourArea(cnt)
        if area < total_area * 0.0015 or area > total_area * 0.25:
            continue
        perimeter = cv2.arcLength(cnt, True)
        if perimeter <= 0:
            continue
        circularity = 4.0 * np.pi * area / (perimeter * perimeter)
        if circularity >= 0.45:
            return True

    blue_mask = (
        ((h_ch >= 100) & (h_ch <= 130) & (s_ch >= 95) & (v_ch >= 65) & bg_mask).astype(np.uint8)
        * 255
    )
    contours, _ = cv2.findContours(blue_mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    for cnt in contours:
        area = cv2.contourArea(cnt)
        if area < total_area * 0.002 or area > total_area * 0.25:
            continue
        _, _, bw, bh = cv2.boundingRect(cnt)
        if bw > 0 and bh > 0:
            fill_ratio = area / float(bw * bh)
            aspect = bw / float(bh)
            if fill_ratio >= 0.55 and 0.4 <= aspect <= 2.5:
                return True

    yellow_mask = (
        ((h_ch >= 18) & (h_ch <= 35) & (s_ch >= 95) & (v_ch >= 85) & bg_mask).astype(np.uint8)
        * 255
    )
    contours, _ = cv2.findContours(yellow_mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    for cnt in contours:
        area = cv2.contourArea(cnt)
        if area < total_area * 0.004 or area > total_area * 0.25:
            continue
        _, _, bw, bh = cv2.boundingRect(cnt)
        if bw > 0 and bh > 0:
            aspect = max(bw / float(bh), bh / float(bw))
            if aspect >= 3.0:
                return True

    return False


def compute_background_shannon_entropy(
    gray: np.ndarray,
    primary_vehicle: DetectionBox | None,
) -> float:
    h, w = gray.shape[:2]
    mask = np.ones((h, w), dtype=bool)
    if primary_vehicle is not None:
        x1 = max(0, int(primary_vehicle.x1))
        y1 = max(0, int(primary_vehicle.y1))
        x2 = min(w, int(primary_vehicle.x2))
        y2 = min(h, int(primary_vehicle.y2))
        mask[y1:y2, x1:x2] = False
    bg_pixels = gray[mask]
    if bg_pixels.size < 64:
        bg_pixels = gray.ravel()
    hist = np.bincount(bg_pixels, minlength=256).astype(np.float64)
    probs = hist / float(np.sum(hist))
    probs = probs[probs > 0.0]
    return float(-np.sum(probs * np.log2(probs)))


def _strip_grad_mean(patch_gray: np.ndarray) -> float:
    sobel_x = cv2.Sobel(patch_gray, cv2.CV_32F, 1, 0, ksize=3)
    sobel_y = cv2.Sobel(patch_gray, cv2.CV_32F, 0, 1, ksize=3)
    return float(np.mean(cv2.magnitude(sobel_x, sobel_y)))


def detect_occlusion_risk(gray: np.ndarray) -> tuple[bool, DefectBbox | None]:
    h, w = gray.shape[:2]
    if h < 40 or w < 40:
        return False, None
    strip_h = max(8, int(h * 0.22))
    strip_w = max(8, int(w * 0.22))

    edges = [
        ("左侧遮挡风险", gray[:, :strip_w], (0.0, 0.0, strip_w / w, 1.0), True, True),
        (
            "右侧遮挡风险",
            gray[:, w - strip_w :],
            ((w - strip_w) / w, 0.0, strip_w / w, 1.0),
            True,
            True,
        ),
        (
            "底部遮挡风险",
            gray[h - strip_h :, :],
            (0.0, (h - strip_h) / h, 1.0, strip_h / h),
            True,
            False,
        ),
        ("顶部遮挡风险", gray[:strip_h, :], (0.0, 0.0, 1.0, strip_h / h), False, False),
    ]
    inner_stats: tuple[float, float] | None = None
    for label, patch_gray, (bx, by, bw, bh), allow_bright, allow_mid_solid in edges:
        std_val = float(np.std(patch_gray))
        if std_val >= 4.5:
            continue
        grad_mean = _strip_grad_mean(patch_gray)
        if grad_mean >= 4.0:
            continue
        mean_val = float(np.mean(patch_gray))
        hit = mean_val < 45.0
        if not hit and (allow_bright or allow_mid_solid):
            if inner_stats is None:
                inner = gray[strip_h : h - strip_h, strip_w : w - strip_w]
                if inner.size > 0:
                    inner_stats = (float(np.mean(inner)), float(np.std(inner)))
                else:
                    inner_stats = (mean_val, 0.0)
            inner_mean, inner_std = inner_stats
            if allow_bright and mean_val > 215.0 and inner_std > 10.0:
                hit = True
            elif (
                allow_mid_solid
                and std_val < 2.5
                and grad_mean < 2.5
                and inner_std > 12.0
                and abs(mean_val - inner_mean) > 20.0
            ):
                hit = True
        if hit:
            cx, cy, cw, ch = _clamp_bbox_coords(bx, by, bw, bh, decimals=4)
            return True, DefectBbox(
                x=cx,
                y=cy,
                w=cw,
                h=ch,
                label=label,
                keyframe_index=None,
            )
    return False, None


def inspect_image_quality(
    image_bgr: np.ndarray,
    media_id: str,
    keyframe_index: int | None,
    detections: list[DetectionBox],
) -> ImageQualityResult:
    h, w = image_bgr.shape[:2]
    gray = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2GRAY)
    hsv = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2HSV)
    v = hsv[:, :, 2]

    lap_var = float(cv2.Laplacian(gray, cv2.CV_64F).var())
    blur_score = min(100.0, (lap_var / 150.0) * 100.0)

    over_mask = v > 240
    under_mask = v < 35
    over_ratio = float(np.mean(over_mask))
    under_ratio = float(np.mean(under_mask))

    if h < 2:
        backlight = False
    else:
        top_slice = v[: max(1, int(h * 0.35)), :]
        lower_slice = v[max(1, int(h * 0.45)) :, :]
        if top_slice.size == 0 or lower_slice.size == 0:
            backlight = False
        else:
            top_mean = float(np.mean(top_slice))
            lower_mean = float(np.mean(lower_slice))
            top_bright_ratio = float(np.mean(top_slice > 220))
            lower_dark_ratio = float(np.mean(lower_slice < 55))
            backlight = (
                top_bright_ratio > 0.30
                and top_mean > 180.0
                and lower_dark_ratio > 0.40
                and (top_mean - lower_mean) > 95.0
            )

    defects: list[VisionDefectOutput] = []
    if blur_score < 60.0:
        defects.append(
            VisionDefectOutput(
                media_id=media_id,
                keyframe_index=keyframe_index,
                defect_code="VISION_IMAGE_BLUR",
                defect_name="图像清晰度不足",
                severity="SOFT",
                detail_message=(
                    f"图像清晰度评分 {blur_score:.1f}（Laplacian 方差 {lap_var:.1f} < 90.0）"
                ),
                confidence=round(min(1.0, max(0.5, 1.0 - lap_var / 150.0)), 4),
                bbox=compute_blur_tile_bbox(gray, keyframe_index),
            )
        )

    exposure_hits = 0
    if over_ratio > 0.28:
        exposure_hits += 1
        defects.append(
            VisionDefectOutput(
                media_id=media_id,
                keyframe_index=keyframe_index,
                defect_code="VISION_OVEREXPOSED",
                defect_name="图像高光过曝",
                severity="SOFT",
                detail_message=f"画面高光过曝像素占比 {over_ratio * 100.0:.1f}%，超过 28% 阈值",
                confidence=round(min(1.0, over_ratio), 4),
                bbox=compute_mask_bbox(over_mask, "高光过曝区域", keyframe_index),
            )
        )

    if under_ratio > 0.45:
        exposure_hits += 1
        defects.append(
            VisionDefectOutput(
                media_id=media_id,
                keyframe_index=keyframe_index,
                defect_code="VISION_UNDEREXPOSED",
                defect_name="图像暗光欠曝",
                severity="SOFT",
                detail_message=f"画面暗光欠曝像素占比 {under_ratio * 100.0:.1f}%，超过 45% 阈值",
                confidence=round(min(1.0, under_ratio), 4),
                bbox=compute_mask_bbox(under_mask, "暗光欠曝区域", keyframe_index),
            )
        )

    if backlight:
        exposure_hits += 1
        defects.append(
            VisionDefectOutput(
                media_id=media_id,
                keyframe_index=keyframe_index,
                defect_code="VISION_BACKLIGHT",
                defect_name="图像逆光特征明显",
                severity="SOFT",
                detail_message="画面顶部强光且中下部严重欠曝，存在明显逆光特征",
                confidence=0.80,
                bbox=DefectBbox(
                    x=0.05,
                    y=0.45,
                    w=0.90,
                    h=0.50,
                    label="逆光暗部区域",
                    keyframe_index=keyframe_index,
                ),
            )
        )

    exposure_score = max(0.0, 100.0 - 40.0 * exposure_hits)

    occlusion_risk, occ_bbox = detect_occlusion_risk(gray)
    if occlusion_risk and occ_bbox is not None:
        defects.append(
            VisionDefectOutput(
                media_id=media_id,
                keyframe_index=keyframe_index,
                defect_code="VISION_OCCLUSION_RISK",
                defect_name="画面边缘存在遮挡风险",
                severity="SOFT",
                detail_message="检测到画面边缘大面积低梯度暗色或纯色区域，疑似存在镜头遮挡",
                confidence=0.75,
                bbox=DefectBbox(
                    x=occ_bbox.x,
                    y=occ_bbox.y,
                    w=occ_bbox.w,
                    h=occ_bbox.h,
                    label=occ_bbox.label,
                    keyframe_index=keyframe_index,
                ),
            )
        )

    screen_boxes = [d for d in detections if d.category == "SCREEN"]
    largest_screen: DetectionBox | None = None
    max_screen_area_ratio = 0.0
    for sb in screen_boxes:
        ratio = max(0.0, (sb.x2 - sb.x1) * (sb.y2 - sb.y1)) / float(max(1, h * w))
        if ratio > max_screen_area_ratio:
            max_screen_area_ratio = ratio
            largest_screen = sb

    has_screen_border = detect_screen_border(hsv)
    has_moire = detect_moire_pattern(gray)
    suspected_reshoot = (has_screen_border and has_moire) or (
        max_screen_area_ratio >= 0.35 and (has_screen_border or has_moire)
    )
    if suspected_reshoot:
        if largest_screen is not None:
            sx, sy, sw, sh = largest_screen.to_normalized(w, h)
            rx, ry, rw, rh = _clamp_bbox_coords(sx, sy, sw, sh, decimals=4)
        else:
            rx, ry, rw, rh = 0.05, 0.05, 0.90, 0.90
        if has_moire:
            reshoot_msg = "画面同时检出屏幕边框/高占比屏幕及周期摩尔纹特征，疑似翻拍"
        else:
            reshoot_msg = "画面同时检出高占比屏幕目标及暗色屏幕边框特征，疑似翻拍"
        defects.append(
            VisionDefectOutput(
                media_id=media_id,
                keyframe_index=keyframe_index,
                defect_code="VISION_SUSPECTED_RESHOOT",
                defect_name="疑似屏幕翻拍或截屏",
                severity="RISK",
                detail_message=reshoot_msg,
                confidence=0.86,
                bbox=DefectBbox(
                    x=rx,
                    y=ry,
                    w=rw,
                    h=rh,
                    label="疑似翻拍区域",
                    keyframe_index=keyframe_index,
                ),
            )
        )

    vehicle_boxes = [d for d in detections if d.category == "VEHICLE"]
    primary_vehicle = (
        max(vehicle_boxes, key=lambda d: (d.x2 - d.x1) * (d.y2 - d.y1))
        if vehicle_boxes
        else None
    )
    primary_vehicle_area_ratio = (
        max(
            0.0,
            (primary_vehicle.x2 - primary_vehicle.x1) * (primary_vehicle.y2 - primary_vehicle.y1),
        )
        / float(max(1, h * w))
        if primary_vehicle is not None
        else 0.0
    )

    has_yolox_ref = any(d.category == "REFERENCE" for d in detections)
    if primary_vehicle_area_ratio > 0.85:
        bg_entropy = 0.0
        reference_visible = False
    else:
        bg_entropy = compute_background_shannon_entropy(gray, primary_vehicle)
        has_cv_cues = detect_traffic_sign_or_marking_cues(hsv, primary_vehicle)
        reference_visible = has_yolox_ref or has_cv_cues or (bg_entropy >= 3.5)

    return ImageQualityResult(
        laplacian_var=lap_var,
        blur_score=blur_score,
        exposure_score=exposure_score,
        overexposed_ratio=over_ratio,
        underexposed_ratio=under_ratio,
        backlight=backlight,
        occlusion_risk=occlusion_risk,
        has_screen_border=has_screen_border,
        has_moire=has_moire,
        suspected_reshoot=suspected_reshoot,
        reference_visible=reference_visible,
        background_entropy=bg_entropy,
        defects=defects,
    )
