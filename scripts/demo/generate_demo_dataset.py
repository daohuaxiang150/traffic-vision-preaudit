#!/usr/bin/env python3
from __future__ import annotations

import argparse
import importlib.util
import json
import math
import os
import platform
import shutil
import subprocess
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import cv2
import numpy as np
import piexif
from PIL import Image, ImageDraw, ImageFont

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_OUTPUT_DIR = REPO_ROOT / "scripts" / "demo" / ".cache" / "dataset"
SHANGHAI_TZ = timezone(timedelta(hours=8))


def _load_exif_utils():
    utils_path = Path(__file__).resolve().with_name("exif_utils.py")
    spec = importlib.util.spec_from_file_location("zhengshen_exif_utils", utils_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load exif utils module from {utils_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


decimal_to_dms_rational = _load_exif_utils().decimal_to_dms_rational


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def font_supports_cjk(font_path: Path) -> bool:
    try:
        font = ImageFont.truetype(str(font_path), 28)
    except Exception:
        return False
    bitmaps: list[bytes] = []
    for ch in ("京", "沪", "停"):
        canvas = Image.new("L", (40, 40), 0)
        draw = ImageDraw.Draw(canvas)
        draw.text((4, 4), ch, fill=255, font=font)
        arr = np.asarray(canvas, dtype=np.uint8)
        if int((arr > 32).sum()) < 12:
            return False
        bitmaps.append(arr.tobytes())
    return len(set(bitmaps)) == len(bitmaps)


def find_cjk_font() -> Path:
    env_font = os.environ.get("ZHENGSHEN_CJK_FONT", "").strip()
    if env_font:
        p = Path(env_font)
        if p.is_file() and font_supports_cjk(p):
            return p
        raise RuntimeError(f"ZHENGSHEN_CJK_FONT is missing or lacks CJK glyphs: {env_font}")

    candidates: list[Path] = []
    system = platform.system().lower()
    if system == "windows":
        win_fonts = Path(os.environ.get("WINDIR", r"C:\Windows")) / "Fonts"
        candidates.extend(
            [
                win_fonts / "msyh.ttc",
                win_fonts / "msyhbd.ttc",
                win_fonts / "simhei.ttf",
                win_fonts / "simsun.ttc",
                win_fonts / "Deng.ttf",
            ]
        )
    elif system == "darwin":
        candidates.extend(
            [
                Path("/System/Library/Fonts/PingFang.ttc"),
                Path("/System/Library/Fonts/STHeiti Medium.ttc"),
                Path("/System/Library/Fonts/Hiragino Sans GB.ttc"),
            ]
        )
    else:
        candidates.extend(
            [
                Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"),
                Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"),
                Path("/usr/share/fonts/noto-cjk/NotoSansCJK-Bold.ttc"),
                Path("/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc"),
                Path("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"),
                Path("/usr/share/fonts/truetype/wqy/wqy-microhei.ttc"),
                Path("/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttc"),
                Path("/usr/share/fonts/wqy-microhei/wqy-microhei.ttc"),
            ]
        )

    for candidate in candidates:
        if candidate.is_file() and font_supports_cjk(candidate):
            return candidate

    fc_match = shutil.which("fc-match")
    if fc_match:
        proc = subprocess.run(
            [fc_match, "-f", "%{file}\n", ":lang=zh"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            check=False,
        )
        if proc.returncode == 0:
            matched = Path(proc.stdout.strip().splitlines()[0]) if proc.stdout.strip() else None
            if matched and matched.is_file() and font_supports_cjk(matched):
                return matched

    raise RuntimeError(
        "未找到包含完整中文字形的字体文件（Windows 需 msyh.ttc/simhei.ttf，Linux 需安装 Noto CJK 或 WenQuanYi 字体，或设置 ZHENGSHEN_CJK_FONT 环境变量）。"
    )


def build_exif_bytes(
    capture_dt: datetime,
    gps_lng: float | None,
    gps_lat: float | None,
    camera_make: str = "ZhengShenCam",
    camera_model: str = "ZS-Mobile-Pro",
    software: str | None = None,
) -> bytes:
    local_dt = capture_dt.astimezone(SHANGHAI_TZ)
    dt_str = local_dt.strftime("%Y:%m:%d %H:%M:%S")
    subsec_str = f"{local_dt.microsecond // 1000:03d}"

    zeroth_ifd: dict[int, object] = {
        piexif.ImageIFD.Make: camera_make.encode("ascii"),
        piexif.ImageIFD.Model: camera_model.encode("ascii"),
        piexif.ImageIFD.DateTime: dt_str.encode("ascii"),
    }
    if software:
        zeroth_ifd[piexif.ImageIFD.Software] = software.encode("ascii")

    exif_ifd: dict[int, object] = {
        piexif.ExifIFD.DateTimeOriginal: dt_str.encode("ascii"),
        piexif.ExifIFD.DateTimeDigitized: dt_str.encode("ascii"),
        piexif.ExifIFD.SubSecTimeOriginal: subsec_str.encode("ascii"),
    }

    gps_ifd: dict[int, object] = {}
    if gps_lng is not None and gps_lat is not None:
        gps_ifd = {
            piexif.GPSIFD.GPSVersionID: (2, 3, 0, 0),
            piexif.GPSIFD.GPSLatitudeRef: b"N" if gps_lat >= 0 else b"S",
            piexif.GPSIFD.GPSLatitude: decimal_to_dms_rational(gps_lat),
            piexif.GPSIFD.GPSLongitudeRef: b"E" if gps_lng >= 0 else b"W",
            piexif.GPSIFD.GPSLongitude: decimal_to_dms_rational(gps_lng),
        }

    return piexif.dump({"0th": zeroth_ifd, "Exif": exif_ifd, "GPS": gps_ifd})


def save_jpeg_with_exif(
    image_bgr: np.ndarray,
    output_path: Path,
    capture_dt: datetime,
    gps_lng: float | None,
    gps_lat: float | None,
    quality: int = 92,
) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)
    rgb = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2RGB)
    pil_img = Image.fromarray(rgb)
    exif_bytes = build_exif_bytes(capture_dt, gps_lng, gps_lat)
    pil_img.save(output_path, format="JPEG", quality=quality, exif=exif_bytes)
    ts = capture_dt.timestamp()
    os.utime(output_path, (ts, ts))


def resize_scene(image_bgr: np.ndarray, target_w: int = 640, target_h: int = 360) -> np.ndarray:
    return cv2.resize(image_bgr, (target_w, target_h), interpolation=cv2.INTER_AREA)


def render_street_scene(
    plate_text: str,
    font_path: Path,
    seed: int = 42,
    width: int = 1280,
    height: int = 720,
    camera_shift_x: int = 0,
    car_color_bgr: tuple[int, int, int] = (178, 165, 152),
    draw_no_parking_sign: bool = True,
    timestamp_label: str = "",
) -> np.ndarray:
    rng = np.random.default_rng(seed)
    img = np.zeros((height, width, 3), dtype=np.uint8)

    sky_h = int(height * 0.34)
    for y in range(sky_h):
        t = y / max(1, sky_h - 1)
        b = int(205 - 35 * t)
        g = int(175 - 25 * t)
        r = int(135 - 15 * t)
        img[y, :] = (b, g, r)

    for bx in range(0, width, 110):
        bw = int(rng.integers(72, 108))
        bh = int(rng.integers(90, 210))
        top_y = max(30, sky_h - bh)
        shade = int(rng.integers(105, 155))
        cv2.rectangle(
            img,
            (bx + camera_shift_x // 4, top_y),
            (min(width - 1, bx + bw + camera_shift_x // 4), sky_h + 25),
            (shade + 8, shade, shade - 6),
            -1,
        )
        for wy in range(top_y + 14, sky_h - 12, 26):
            for wx in range(bx + 12 + camera_shift_x // 4, min(width - 16, bx + bw - 10 + camera_shift_x // 4), 24):
                w_tone = int(rng.integers(75, 195))
                cv2.rectangle(img, (wx, wy), (wx + 12, wy + 15), (w_tone + 15, w_tone + 8, w_tone), -1)

    sidewalk_y1 = sky_h
    sidewalk_y2 = int(height * 0.46)
    img[sidewalk_y1:sidewalk_y2, :] = (138, 142, 146)
    for sx in range(0, width, 64):
        cv2.line(img, (sx + camera_shift_x // 2, sidewalk_y1), (sx - 20 + camera_shift_x // 2, sidewalk_y2), (105, 108, 112), 2)

    cv2.rectangle(img, (0, sidewalk_y2 - 8), (width, sidewalk_y2 + 6), (52, 198, 232), -1)

    road_y1 = sidewalk_y2 + 6
    img[road_y1:, :] = (88, 92, 96)

    asphalt_noise = rng.normal(0.0, 14.0, size=(height - road_y1, width, 1))
    road_patch = np.clip(img[road_y1:].astype(np.float32) + asphalt_noise, 0, 255).astype(np.uint8)
    img[road_y1:] = road_patch

    cv2.line(img, (0, int(height * 0.56)), (width, int(height * 0.56)), (45, 205, 235), 7)
    for dx in range(40, width, 160):
        cv2.line(
            img,
            (dx, int(height * 0.88)),
            (min(width - 1, dx + 85), int(height * 0.88)),
            (225, 228, 230),
            6,
        )

    for tx in (120, 1110):
        px = tx + camera_shift_x // 2
        cv2.rectangle(img, (px - 10, sky_h - 40), (px + 10, sidewalk_y2 - 4), (62, 74, 88), -1)
        cv2.circle(img, (px, sky_h - 65), 48, (54, 112, 62), -1)
        cv2.circle(img, (px - 24, sky_h - 52), 34, (46, 98, 56), -1)
        cv2.circle(img, (px + 26, sky_h - 50), 36, (60, 122, 68), -1)

    if draw_no_parking_sign:
        sx = 225 + camera_shift_x // 2
        sy = 210
        cv2.rectangle(img, (sx - 5, sy + 52), (sx + 5, sidewalk_y2 + 4), (165, 170, 175), -1)
        cv2.circle(img, (sx, sy), 56, (240, 240, 240), -1)
        cv2.circle(img, (sx, sy), 52, (36, 36, 224), -1)
        cv2.circle(img, (sx, sy), 34, (200, 108, 28), -1)
        cv2.line(img, (sx - 34, sy - 34), (sx + 34, sy + 34), (36, 36, 224), 11)
        cv2.line(img, (sx + 34, sy - 34), (sx - 34, sy + 34), (36, 36, 224), 11)

    cx = width // 2 + 40 + camera_shift_x
    cy = int(height * 0.62)
    car_w = 500
    car_h = 250
    x1 = cx - car_w // 2
    y1 = cy - car_h // 2
    x2 = cx + car_w // 2
    y2 = cy + car_h // 2

    cv2.ellipse(img, (cx, y2 + 12), (car_w // 2 + 25, 26), 0, 0, 360, (42, 44, 48), -1)

    cv2.rectangle(img, (x1 + 32, y2 - 48), (x1 + 108, y2 + 16), (26, 28, 32), -1)
    cv2.rectangle(img, (x2 - 108, y2 - 48), (x2 - 32, y2 + 16), (26, 28, 32), -1)

    roof_pts = np.array(
        [
            [x1 + 65, y1 + 88],
            [x1 + 120, y1],
            [x2 - 120, y1],
            [x2 - 65, y1 + 88],
        ],
        dtype=np.int32,
    )
    cv2.fillPoly(img, [roof_pts], car_color_bgr)
    cv2.polylines(img, [roof_pts], True, (70, 74, 80), 3)

    glass_pts = np.array(
        [
            [x1 + 82, y1 + 82],
            [x1 + 128, y1 + 14],
            [x2 - 128, y1 + 14],
            [x2 - 82, y1 + 82],
        ],
        dtype=np.int32,
    )
    cv2.fillPoly(img, [glass_pts], (64, 76, 88))
    cv2.line(img, (x1 + 120, y1 + 76), (x1 + 160, y1 + 22), (120, 134, 148), 3)

    cv2.rectangle(img, (x1, y1 + 84), (x2, y2 - 14), car_color_bgr, -1)
    cv2.rectangle(img, (x1, y1 + 84), (x2, y2 - 14), (74, 78, 84), 3)
    cv2.rectangle(img, (x1 + 8, y2 - 58), (x2 - 8, y2 - 14), (82, 86, 92), -1)

    cv2.rectangle(img, (x1 + 16, y1 + 104), (x1 + 92, y1 + 144), (40, 44, 212), -1)
    cv2.rectangle(img, (x2 - 92, y1 + 104), (x2 - 16, y1 + 144), (40, 44, 212), -1)
    cv2.rectangle(img, (x1 + 24, y1 + 114), (x1 + 52, y1 + 132), (80, 175, 240), -1)
    cv2.rectangle(img, (x2 - 52, y1 + 114), (x2 - 24, y1 + 132), (80, 175, 240), -1)

    plate_w = 270
    plate_h = 84
    px1 = cx - plate_w // 2
    py1 = y1 + 122
    px2 = px1 + plate_w
    py2 = py1 + plate_h

    cv2.rectangle(img, (px1 - 4, py1 - 4), (px2 + 4, py2 + 4), (242, 244, 246), -1)
    cv2.rectangle(img, (px1, py1), (px2, py2), (186, 82, 22), -1)
    cv2.rectangle(img, (px1 + 4, py1 + 4), (px2 - 4, py2 - 4), (242, 244, 246), 2)

    pil_img = Image.fromarray(cv2.cvtColor(img, cv2.COLOR_BGR2RGB))
    draw = ImageDraw.Draw(pil_img)
    plate_font = ImageFont.truetype(str(font_path), 48)
    bbox = draw.textbbox((0, 0), plate_text, font=plate_font)
    tw = bbox[2] - bbox[0]
    th = bbox[3] - bbox[1]
    tx = px1 + (plate_w - tw) // 2 - bbox[0]
    ty = py1 + (plate_h - th) // 2 - bbox[1]
    draw.text((tx, ty), plate_text, fill=(255, 255, 255), font=plate_font)

    if timestamp_label:
        ts_font = ImageFont.truetype(str(font_path), 22)
        draw.rectangle([16, height - 48, 390, height - 14], fill=(24, 28, 34))
        draw.text((26, height - 42), timestamp_label, fill=(235, 240, 245), font=ts_font)

    rendered = cv2.cvtColor(np.array(pil_img), cv2.COLOR_RGB2BGR)
    fine_noise = rng.normal(0.0, 4.0, size=rendered.shape)
    rendered = np.clip(rendered.astype(np.float32) + fine_noise, 0, 255).astype(np.uint8)
    return rendered


def make_blur_and_overexposed_scene(
    plate_text: str,
    font_path: Path,
    seed: int,
    camera_shift_x: int = 0,
    timestamp_label: str = "",
) -> np.ndarray:
    base = render_street_scene(
        plate_text=plate_text,
        font_path=font_path,
        seed=seed,
        camera_shift_x=camera_shift_x,
        timestamp_label=timestamp_label,
    )
    h, w = base.shape[:2]
    blurred = cv2.GaussianBlur(base, (7, 7), sigmaX=2.1)

    over_h = int(h * 0.34)
    blurred[:over_h, :] = np.clip(blurred[:over_h, :].astype(np.int32) + 125, 0, 255).astype(np.uint8)
    blurred[: int(h * 0.31), :] = (248, 250, 252)

    cx = w // 2 + 40 + camera_shift_x
    cy = int(h * 0.62)
    y1 = cy - 125
    px1 = cx - 135
    py1 = y1 + 122
    plate_roi = cv2.GaussianBlur(base[py1 - 6 : py1 + 90, px1 - 6 : px1 + 276], (3, 3), sigmaX=0.8)
    blurred[py1 - 6 : py1 + 90, px1 - 6 : px1 + 276] = plate_roi

    sx = 225 + camera_shift_x // 2
    sy = 210
    sign_y1 = max(over_h + 4, sy - 58)
    if sign_y1 < sy + 58:
        blurred[sign_y1 : sy + 58, sx - 58 : sx + 58] = cv2.GaussianBlur(
            base[sign_y1 : sy + 58, sx - 58 : sx + 58], (5, 5), sigmaX=1.2
        )

    return blurred


def make_reshoot_scene(
    plate_text: str,
    font_path: Path,
    seed: int,
    camera_shift_x: int = 0,
    timestamp_label: str = "",
) -> np.ndarray:
    base = render_street_scene(
        plate_text=plate_text,
        font_path=font_path,
        seed=seed,
        camera_shift_x=camera_shift_x,
        timestamp_label=timestamp_label,
    )
    h, w = base.shape[:2]
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    wave1 = np.sin(2.0 * math.pi * (xx / 18.0 + yy / 14.0))
    wave2 = np.sin(2.0 * math.pi * (xx / 16.0 - yy / 15.0))
    moire = (wave1 + wave2) * 26.0
    screen_img = np.clip(base.astype(np.float32) + moire[:, :, None] + 12.0, 0, 255).astype(np.uint8)

    bh = int(h * 0.085)
    bw = int(w * 0.085)
    screen_img[:bh, :] = (16, 17, 19)
    screen_img[h - bh :, :] = (16, 17, 19)
    screen_img[:, :bw] = (16, 17, 19)
    screen_img[:, w - bw :] = (16, 17, 19)
    cv2.rectangle(screen_img, (bw, bh), (w - bw, h - bh), (44, 46, 50), 3)
    return screen_img


def self_check_quality(image_bgr: np.ndarray) -> dict[str, float | bool]:
    gray = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2GRAY)
    hsv = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2HSV)
    v = hsv[:, :, 2]
    h, w = v.shape[:2]

    lap_var = float(cv2.Laplacian(gray, cv2.CV_64F).var())
    over_ratio = float(np.mean(v > 240))
    under_ratio = float(np.mean(v < 35))

    top_slice = v[: max(1, int(h * 0.35)), :]
    lower_slice = v[max(1, int(h * 0.45)) :, :]
    backlight = (
        float(np.mean(top_slice > 220)) > 0.30
        and float(np.mean(top_slice)) > 180.0
        and float(np.mean(lower_slice < 55)) > 0.40
        and (float(np.mean(top_slice)) - float(np.mean(lower_slice))) > 95.0
    )

    bh = max(4, int(h * 0.06))
    bw = max(4, int(w * 0.06))
    edges = [v[:bh, :], v[h - bh :, :], v[:, :bw], v[:, w - bw :]]
    inner = v[bh : h - bh, bw : w - bw]
    edge_means = [float(np.mean(s)) for s in edges]
    edge_stds = [float(np.std(s)) for s in edges]
    has_border = (
        all(m < 55.0 for m in edge_means)
        and all(s < 42.0 for s in edge_stds)
        and (float(np.mean(inner)) - max(edge_means) > 35.0)
    )

    crop = gray[int(h * 0.1) : int(h * 0.9), int(w * 0.1) : int(w * 0.9)]
    resized = cv2.resize(crop, (256, 256), interpolation=cv2.INTER_AREA).astype(np.float32)
    resized = resized - float(np.mean(resized))
    window = np.outer(np.hanning(256), np.hanning(256)).astype(np.float32)
    mag = np.abs(np.fft.fftshift(np.fft.fft2(resized * window)))
    yy, xx = np.ogrid[:256, :256]
    dist = np.sqrt((yy - 128) ** 2 + (xx - 128) ** 2)
    valid = (dist >= 18.0) & (dist <= 115.0) & (np.abs(yy - 128) > 3) & (np.abs(xx - 128) > 3)
    band_vals = mag[valid]
    med = float(np.median(band_vals))
    peak_ratio = float(np.max(band_vals)) / max(med, 1e-6)
    strong_peaks = int(np.sum(band_vals > med * 20.0))
    has_moire = peak_ratio >= 35.0 and strong_peaks >= 2

    hist = np.bincount(gray.ravel(), minlength=256).astype(np.float64)
    probs = hist / float(np.sum(hist))
    probs = probs[probs > 0.0]
    entropy = float(-np.sum(probs * np.log2(probs)))

    return {
        "laplacian_var": round(lap_var, 2),
        "overexposed_ratio": round(over_ratio, 4),
        "underexposed_ratio": round(under_ratio, 4),
        "backlight": backlight,
        "has_border": has_border,
        "has_moire": has_moire,
        "peak_ratio": round(peak_ratio, 2),
        "entropy": round(entropy, 2),
    }


def generate_video_mp4(
    frame_bgr: np.ndarray,
    output_path: Path,
    duration_sec: int,
    creation_dt_utc: datetime,
    fps: int = 10,
) -> None:
    ffmpeg_bin = shutil.which("ffmpeg")
    if not ffmpeg_bin:
        raise RuntimeError("未找到 ffmpeg 可执行文件，无法生成 H.264 演示视频。")

    output_path.parent.mkdir(parents=True, exist_ok=True)
    frame_png = output_path.with_suffix(".frame.png")
    cv2.imwrite(str(frame_png), frame_bgr)
    creation_iso = creation_dt_utc.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    try:
        cmd = [
            ffmpeg_bin,
            "-y",
            "-loop",
            "1",
            "-i",
            str(frame_png),
            "-t",
            str(duration_sec),
            "-r",
            str(fps),
            "-c:v",
            "libx264",
            "-pix_fmt",
            "yuv420p",
            "-movflags",
            "+faststart",
            "-metadata",
            f"creation_time={creation_iso}",
            str(output_path),
        ]
        proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", check=False)
        if proc.returncode != 0:
            raise RuntimeError(f"ffmpeg failed ({proc.returncode}): {proc.stderr[-500:]}")
    finally:
        if frame_png.exists():
            frame_png.unlink()


def generate_all(output_dir: Path) -> dict[str, object]:
    font_path = find_cjk_font()
    output_dir.mkdir(parents=True, exist_ok=True)
    now = datetime.now(SHANGHAI_TZ)

    manifest: dict[str, object] = {
        "generatedAt": now.isoformat(timespec="seconds"),
        "fontUsed": str(font_path),
        "cases": {},
    }
    cases: dict[str, object] = {}

    c1_dir = output_dir / "CASE-01-COMPLIANT"
    c1_t1 = now - timedelta(minutes=5)
    c1_t2 = now - timedelta(minutes=4, seconds=35)
    c1_img1 = resize_scene(
        render_street_scene(
            "京A·T0001", font_path, seed=101, camera_shift_x=0, timestamp_label=c1_t1.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c1_img2 = resize_scene(
        render_street_scene(
            "京A·T0001", font_path, seed=102, camera_shift_x=14, timestamp_label=c1_t2.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c1_q1 = self_check_quality(c1_img1)
    c1_q2 = self_check_quality(c1_img2)
    assert c1_q1["laplacian_var"] >= 150.0 and c1_q2["laplacian_var"] >= 150.0, f"CASE-01 blur check failed: {c1_q1}, {c1_q2}"
    assert c1_q1["overexposed_ratio"] <= 0.20 and c1_q2["overexposed_ratio"] <= 0.20, f"CASE-01 overexposed check failed: {c1_q1}, {c1_q2}"
    assert c1_q1["underexposed_ratio"] <= 0.45 and c1_q2["underexposed_ratio"] <= 0.45, f"CASE-01 underexposed check failed: {c1_q1}, {c1_q2}"
    assert not c1_q1["backlight"] and not c1_q2["backlight"], f"CASE-01 backlight check failed: {c1_q1}, {c1_q2}"
    assert not c1_q1["has_border"] and not c1_q2["has_border"], f"CASE-01 border check failed: {c1_q1}, {c1_q2}"
    assert not c1_q1["has_moire"] and not c1_q2["has_moire"], f"CASE-01 moire check failed: {c1_q1}, {c1_q2}"
    assert c1_q1["entropy"] >= 3.5 and c1_q2["entropy"] >= 3.5
    c1_p1 = c1_dir / "case01_photo_01.jpg"
    c1_p2 = c1_dir / "case01_photo_02.jpg"
    save_jpeg_with_exif(c1_img1, c1_p1, c1_t1, 116.310000, 39.990000)
    save_jpeg_with_exif(c1_img2, c1_p2, c1_t2, 116.310035, 39.990020)
    cases["CASE-01-COMPLIANT"] = {
        "reportedPlate": "京A·T0001",
        "locationText": "北京市海淀区中关村大街北段禁停路段",
        "districtCode": "110108",
        "gpsLng": 116.310000,
        "gpsLat": 39.990000,
        "description": "标准合规双图证据包，间隔25秒，GPS偏移约4米，号牌与禁停标志清晰",
        "expectedTier": "HIGH_PRIORITY",
        "files": [str(c1_p1), str(c1_p2)],
        "quality": [c1_q1, c1_q2],
    }

    c2_dir = output_dir / "CASE-02-INTERVAL-SHORT"
    c2_t1 = now - timedelta(minutes=6)
    c2_t2 = now - timedelta(minutes=5, seconds=52)
    c2_img1 = resize_scene(
        render_street_scene(
            "京B·T0002", font_path, seed=201, camera_shift_x=-8, car_color_bgr=(162, 168, 178), timestamp_label=c2_t1.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c2_img2 = resize_scene(
        render_street_scene(
            "京B·T0002", font_path, seed=202, camera_shift_x=6, car_color_bgr=(162, 168, 178), timestamp_label=c2_t2.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c2_q1 = self_check_quality(c2_img1)
    c2_q2 = self_check_quality(c2_img2)
    assert c2_q1["laplacian_var"] >= 150.0 and c2_q2["laplacian_var"] >= 150.0, f"CASE-02 blur check failed: {c2_q1}, {c2_q2}"
    assert c2_q1["overexposed_ratio"] <= 0.20 and c2_q2["overexposed_ratio"] <= 0.20, f"CASE-02 overexposed check failed: {c2_q1}, {c2_q2}"
    assert c2_q1["underexposed_ratio"] <= 0.45 and c2_q2["underexposed_ratio"] <= 0.45, f"CASE-02 underexposed check failed: {c2_q1}, {c2_q2}"
    assert not c2_q1["backlight"] and not c2_q2["backlight"], f"CASE-02 backlight check failed: {c2_q1}, {c2_q2}"
    assert not c2_q1["has_border"] and not c2_q2["has_border"], f"CASE-02 border check failed: {c2_q1}, {c2_q2}"
    assert not c2_q1["has_moire"] and not c2_q2["has_moire"], f"CASE-02 moire check failed: {c2_q1}, {c2_q2}"
    assert c2_q1["entropy"] >= 3.5 and c2_q2["entropy"] >= 3.5
    c2_p1 = c2_dir / "case02_photo_01.jpg"
    c2_p2 = c2_dir / "case02_photo_02.jpg"
    save_jpeg_with_exif(c2_img1, c2_p1, c2_t1, 116.322000, 39.985000)
    save_jpeg_with_exif(c2_img2, c2_p2, c2_t2, 116.322025, 39.985015)
    cases["CASE-02-INTERVAL-SHORT"] = {
        "reportedPlate": "京B·T0002",
        "locationText": "北京市海淀区知春路西口南侧禁停区",
        "districtCode": "110108",
        "gpsLng": 116.322000,
        "gpsLat": 39.985000,
        "description": "双图间隔仅8秒，用于验证 R02 硬性瑕疵拦截与退回补正闭环",
        "expectedTier": "PROPOSED_REJECT",
        "files": [str(c2_p1), str(c2_p2)],
        "quality": [c2_q1, c2_q2],
    }

    c3_dir = output_dir / "CASE-03-VIDEO-SHORT"
    c3_t1 = now - timedelta(minutes=4)
    c3_short_frame = resize_scene(
        render_street_scene(
            "京C·T0003", font_path, seed=301, camera_shift_x=0, car_color_bgr=(140, 152, 176), timestamp_label=c3_t1.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c3_short_path = c3_dir / "case03_video_short_9s.mp4"
    generate_video_mp4(c3_short_frame, c3_short_path, duration_sec=9, creation_dt_utc=c3_t1)

    c3_ctrl_t = now - timedelta(minutes=3, seconds=30)
    c3_ctrl_frame = resize_scene(
        render_street_scene(
            "京C·T0013", font_path, seed=302, camera_shift_x=10, car_color_bgr=(150, 162, 172), timestamp_label=c3_ctrl_t.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c3_ctrl_path = c3_dir / "case03_video_compliant_15s.mp4"
    generate_video_mp4(c3_ctrl_frame, c3_ctrl_path, duration_sec=15, creation_dt_utc=c3_ctrl_t)

    cases["CASE-03-VIDEO-SHORT"] = {
        "reportedPlate": "京C·T0003",
        "locationText": "北京市朝阳区建国门外大街辅路禁停区",
        "districtCode": "110105",
        "gpsLng": 116.445000,
        "gpsLat": 39.908000,
        "description": "9秒短视频包，验证纯视频仅触发 R03 而不误报 R01/R02",
        "expectedTier": "PROPOSED_REJECT",
        "files": [str(c3_short_path)],
        "controlVideo": str(c3_ctrl_path),
        "controlPlate": "京C·T0013",
    }

    c4_dir = output_dir / "CASE-04-BLUR-AND-OVEREXPOSED"
    c4_t1 = now - timedelta(minutes=7)
    c4_t2 = now - timedelta(minutes=6, seconds=35)
    c4_img1 = cv2.GaussianBlur(
        resize_scene(
            make_blur_and_overexposed_scene(
                "京D·T0004", font_path, seed=401, camera_shift_x=-4, timestamp_label=c4_t1.strftime("%Y-%m-%d %H:%M:%S")
            )
        ),
        (5, 5),
        sigmaX=1.2,
    )
    c4_img2 = cv2.GaussianBlur(
        resize_scene(
            make_blur_and_overexposed_scene(
                "京D·T0004", font_path, seed=402, camera_shift_x=8, timestamp_label=c4_t2.strftime("%Y-%m-%d %H:%M:%S")
            )
        ),
        (5, 5),
        sigmaX=1.2,
    )
    c4_q1 = self_check_quality(c4_img1)
    c4_q2 = self_check_quality(c4_img2)
    assert c4_q1["laplacian_var"] < 85.0 and c4_q2["laplacian_var"] < 85.0, f"CASE-04 blur not triggered: {c4_q1}, {c4_q2}"
    assert 0.29 < c4_q1["overexposed_ratio"] < 0.45 and 0.29 < c4_q2["overexposed_ratio"] < 0.45, f"CASE-04 overexposed out of band: {c4_q1}, {c4_q2}"
    assert not c4_q1["backlight"] and not c4_q2["backlight"], f"CASE-04 unexpected backlight: {c4_q1}, {c4_q2}"
    assert c4_q1["underexposed_ratio"] <= 0.45 and c4_q2["underexposed_ratio"] <= 0.45, f"CASE-04 unexpected underexposed: {c4_q1}, {c4_q2}"
    assert not c4_q1["has_border"] and not c4_q2["has_border"], f"CASE-04 unexpected border: {c4_q1}, {c4_q2}"
    assert c4_q1["entropy"] >= 3.5 and c4_q2["entropy"] >= 3.5, f"CASE-04 low entropy: {c4_q1}, {c4_q2}"
    c4_p1 = c4_dir / "case04_photo_01.jpg"
    c4_p2 = c4_dir / "case04_photo_02.jpg"
    save_jpeg_with_exif(c4_img1, c4_p1, c4_t1, 116.358000, 39.968000)
    save_jpeg_with_exif(c4_img2, c4_p2, c4_t2, 116.358030, 39.968018)
    cases["CASE-04-BLUR-AND-OVEREXPOSED"] = {
        "reportedPlate": "京D·T0004",
        "locationText": "北京市西城区西直门外大街南侧禁停路段",
        "districtCode": "110102",
        "gpsLng": 116.358000,
        "gpsLat": 39.968000,
        "description": "轻度模糊与高光过曝双图包，0 HARD/0 RISK 且含视觉瑕疵框，稳进瑕疵重点核验队列",
        "expectedTier": "MINOR_DEFECT_CHECK",
        "files": [str(c4_p1), str(c4_p2)],
        "quality": [c4_q1, c4_q2],
    }

    c5_dir = output_dir / "CASE-05-GPS-DRIFT-AND-RESHOOT"
    c5_t1 = now - timedelta(minutes=8)
    c5_t2 = now - timedelta(minutes=7, seconds=35)
    c5_img1 = resize_scene(
        make_reshoot_scene(
            "京E·T0005", font_path, seed=501, camera_shift_x=0, timestamp_label=c5_t1.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c5_img2 = resize_scene(
        make_reshoot_scene(
            "京E·T0005", font_path, seed=502, camera_shift_x=10, timestamp_label=c5_t2.strftime("%Y-%m-%d %H:%M:%S")
        )
    )
    c5_q1 = self_check_quality(c5_img1)
    c5_q2 = self_check_quality(c5_img2)
    assert c5_q1["has_border"] and c5_q1["has_moire"], f"CASE-05 reshoot check failed: {c5_q1}"
    assert c5_q2["has_border"] and c5_q2["has_moire"], f"CASE-05 reshoot check failed: {c5_q2}"
    c5_p1 = c5_dir / "case05_photo_01.jpg"
    c5_p2 = c5_dir / "case05_photo_02.jpg"
    save_jpeg_with_exif(c5_img1, c5_p1, c5_t1, 116.310000, 39.990000)
    save_jpeg_with_exif(c5_img2, c5_p2, c5_t2, 116.312110, 39.990000)
    cases["CASE-05-GPS-DRIFT-AND-RESHOOT"] = {
        "reportedPlate": "京E·T0005",
        "locationText": "北京市海淀区学院路东侧禁停区",
        "districtCode": "110108",
        "gpsLng": 116.310000,
        "gpsLat": 39.990000,
        "description": "GPS 偏移约 180m 且含屏幕边框与周期摩尔纹翻拍特征",
        "expectedTier": "PROPOSED_REJECT",
        "files": [str(c5_p1), str(c5_p2)],
        "quality": [c5_q1, c5_q2],
    }

    cases["CASE-06-DUPLICATE"] = {
        "reportedPlate": "京A·T0001",
        "locationText": "北京市海淀区中关村大街北段禁停路段",
        "districtCode": "110108",
        "gpsLng": 116.310000,
        "gpsLat": 39.990000,
        "description": "复用 CASE-01 原始媒体验证 R07 哈希精确查重 HTTP 200 DUPLICATE_BLOCKED",
        "expectedStatus": "DUPLICATE_BLOCKED",
        "files": [str(c1_p1), str(c1_p2)],
    }

    manifest["cases"] = cases
    manifest_path = output_dir / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    return manifest


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="生成 6 类程序化违法停车合成证据测试集")
    parser.add_argument("--output-dir", default=str(DEFAULT_OUTPUT_DIR))
    args = parser.parse_args()

    out_dir = Path(args.output_dir).resolve()
    manifest = generate_all(out_dir)
    print(f"[DATASET] Generated 6 synthetic cases at: {out_dir}")
    print(f"[DATASET] CJK font: {manifest['fontUsed']}")
    for name, info in manifest["cases"].items():
        files_list = info.get("files", [])
        extra = f" | quality={info['quality'][0]}" if "quality" in info else ""
        print(f"  - {name}: {len(files_list)} file(s), plate={info['reportedPlate']}{extra}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
