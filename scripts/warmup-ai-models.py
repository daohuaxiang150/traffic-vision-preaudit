#!/usr/bin/env python3
from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import sys
import urllib.parse
import urllib.request
from pathlib import Path

import numpy as np

REPO_ROOT = Path(__file__).resolve().parents[1]
AI_SERVICE_DIR = REPO_ROOT / "ai-service"
DEFAULT_CACHE_DIR = AI_SERVICE_DIR / ".model_cache"

_FALLBACK_YOLOX_URLS: dict[str, str] = {
    "yolox_tiny": "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_tiny.onnx",
    "yolox_s": "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_s.onnx",
    "yolox_nano": "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_nano.onnx",
}


def _load_default_yolox_urls() -> dict[str, str]:
    ai_dir_str = str(AI_SERVICE_DIR)
    inserted = False
    if ai_dir_str not in sys.path:
        sys.path.insert(0, ai_dir_str)
        inserted = True
    try:
        from app.config import DEFAULT_YOLOX_URLS

        return dict(DEFAULT_YOLOX_URLS)
    except Exception:
        return dict(_FALLBACK_YOLOX_URLS)
    finally:
        if inserted and ai_dir_str in sys.path:
            sys.path.remove(ai_dir_str)


YOLOX_URLS: dict[str, str] = _load_default_yolox_urls()
DEFAULT_YOLOX_SHA256: dict[str, str] = {
    "yolox_tiny": "427cc366d34e27ff7a03e2899b5e3671425c262ea2291f88bb942bc1cc70b0f7",
}

_NON_RAPIDOCR_KEYWORDS = ("yolox", "plate_rec", "plate_rectify")
_RAPIDOCR_KEYWORDS = ("ocr", "pp-lcnet", "textline_ori")
_RAPIDOCR_STAGES = ("det", "cls", "rec")

_FALLBACK_GLYPHS: dict[str, tuple[str, ...]] = {
    "A": (
        "01110",
        "10001",
        "10001",
        "11111",
        "10001",
        "10001",
        "10001",
    ),
    "T": (
        "11111",
        "00100",
        "00100",
        "00100",
        "00100",
        "00100",
        "00100",
    ),
    "0": (
        "01110",
        "10001",
        "10011",
        "10101",
        "11001",
        "10001",
        "01110",
    ),
    "1": (
        "00100",
        "01100",
        "00100",
        "00100",
        "00100",
        "00100",
        "01110",
    ),
}


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def resolve_cache_dir(explicit: str | None = None) -> Path:
    raw = (explicit if explicit is not None else os.environ.get("AI_MODEL_CACHE_DIR", "")).strip()
    if not raw:
        return DEFAULT_CACHE_DIR.resolve()
    candidate = Path(raw)
    if candidate.is_absolute():
        return candidate.resolve()
    return (REPO_ROOT / candidate).resolve()


def _resolve_custom_model_path(raw: str) -> Path:
    candidate = Path(raw)
    if candidate.is_absolute():
        return candidate.resolve()
    return (REPO_ROOT / candidate).resolve()


def _validate_download_url(url: str) -> None:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.netloc:
        raise ValueError(f"Unsupported YOLOX model URL scheme (only http/https allowed): {url}")


def _compute_file_sha256(file_path: Path) -> str:
    digest = hashlib.sha256()
    with open(file_path, "rb") as fp:
        for chunk in iter(lambda: fp.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest().lower()


def _normalize_expected_sha256(raw: str) -> str:
    normalized = raw.strip().lower()
    if not normalized:
        return ""
    if not re.fullmatch(r"[0-9a-f]{64}", normalized):
        raise ValueError(f"Invalid SHA-256 hex digest: {raw}")
    return normalized


def _verify_file_sha256(file_path: Path, expected_sha256: str, label: str) -> None:
    if not expected_sha256:
        return
    actual = _compute_file_sha256(file_path)
    if actual != expected_sha256:
        raise RuntimeError(
            f"SHA-256 mismatch for {label} ({file_path}): expected {expected_sha256}, got {actual}"
        )


def _find_missing_rapidocr_stages(cache_dir: Path) -> tuple[str, ...]:
    if not cache_dir.is_dir():
        return _RAPIDOCR_STAGES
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
        for stage in _RAPIDOCR_STAGES:
            if stage in tokens:
                found.add(stage)
    return tuple(stage for stage in _RAPIDOCR_STAGES if stage not in found)


def _build_dummy_plate_image() -> np.ndarray:
    img = np.full((64, 160, 3), 255, dtype=np.uint8)
    try:
        import cv2

        cv2.rectangle(img, (4, 4), (155, 59), (0, 0, 0), 2)
        cv2.putText(
            img,
            "AT0001",
            (14, 44),
            cv2.FONT_HERSHEY_SIMPLEX,
            1.05,
            (0, 0, 0),
            3,
            cv2.LINE_AA,
        )
        return img
    except Exception:
        img[4:6, 4:156] = 0
        img[58:60, 4:156] = 0
        img[4:60, 4:6] = 0
        img[4:60, 154:156] = 0
        scale = 4
        y0 = 18
        x0 = 14
        for idx, ch in enumerate("AT0001"):
            glyph = _FALLBACK_GLYPHS[ch]
            gx = x0 + idx * (5 * scale + 2)
            for row_i, bits in enumerate(glyph):
                for col_i, bit in enumerate(bits):
                    if bit == "1":
                        ry = y0 + row_i * scale
                        rx = gx + col_i * scale
                        img[ry : ry + scale, rx : rx + scale] = 0
        return img


def warmup_yolox(
    cache_dir: Path,
    variant: str,
    custom_url: str = "",
    custom_model_path: str | None = None,
    expected_sha256: str | None = None,
) -> Path:
    explicit_sha256 = _normalize_expected_sha256(
        expected_sha256 if expected_sha256 is not None else os.environ.get("YOLOX_MODEL_SHA256", "")
    )
    raw_custom_path = (
        custom_model_path
        if custom_model_path is not None
        else os.environ.get("YOLOX_MODEL_PATH", "")
    ).strip()
    if raw_custom_path:
        custom_path = _resolve_custom_model_path(raw_custom_path)
        if custom_path.is_file() and custom_path.stat().st_size > 0:
            _verify_file_sha256(custom_path, explicit_sha256, variant)
            print(f"[YOLOX] using custom model: {custom_path}")
            return custom_path

    cache_dir.mkdir(parents=True, exist_ok=True)
    target = cache_dir / f"{variant}.onnx"
    if target.is_file() and target.stat().st_size > 0:
        _verify_file_sha256(target, explicit_sha256, variant)
        print(f"[YOLOX] cached: {target}")
        return target

    trimmed_custom_url = custom_url.strip()
    url = trimmed_custom_url or YOLOX_URLS[variant]
    _validate_download_url(url)
    download_sha256 = explicit_sha256 or ("" if trimmed_custom_url else DEFAULT_YOLOX_SHA256.get(variant, ""))
    part = cache_dir / f"{variant}.onnx.part"
    print(f"[YOLOX] downloading {url} -> {target}")
    try:
        with urllib.request.urlopen(url, timeout=120) as response, open(part, "wb") as out_file:
            shutil.copyfileobj(response, out_file, length=1024 * 1024)
        if not part.is_file() or part.stat().st_size <= 0:
            raise RuntimeError(f"Downloaded YOLOX model is empty: {url}")
        _verify_file_sha256(part, download_sha256, variant)
        part.replace(target)
    except BaseException:
        part.unlink(missing_ok=True)
        raise
    print(f"[YOLOX] ready: {target} ({target.stat().st_size} bytes)")
    return target


def warmup_rapidocr(cache_dir: Path, ocr_factory=None) -> object:
    cache_dir.mkdir(parents=True, exist_ok=True)
    is_real_factory = ocr_factory is None
    if ocr_factory is None:
        from rapidocr import RapidOCR

        ocr_factory = RapidOCR
    engine = ocr_factory(params={"Global.model_root_dir": str(cache_dir)})
    dummy_image = _build_dummy_plate_image()
    result = engine(dummy_image)

    if is_real_factory:
        load_det = getattr(engine, "_load_det_model", None)
        load_cls = getattr(engine, "_load_cls_model", None)
        load_rec = getattr(engine, "_load_rec_model", None)
        if callable(load_det):
            load_det()
        if callable(load_cls) and callable(load_rec):
            load_cls()
            load_rec()
        else:
            engine(dummy_image, use_det=False, use_cls=True, use_rec=True)
        missing = _find_missing_rapidocr_stages(cache_dir)
        if missing:
            raise RuntimeError(
                f"RapidOCR warmup incomplete in {cache_dir}; missing stages: {', '.join(missing)}"
            )

    print(f"[RapidOCR] warmed up in {cache_dir}")
    return result


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--variant",
        default=os.environ.get("YOLOX_MODEL_VARIANT", "yolox_tiny"),
        choices=sorted(YOLOX_URLS.keys()),
    )
    parser.add_argument("--cache-dir", default=None)
    parser.add_argument("--sha256", default=None)
    parser.add_argument("--skip-yolox", action="store_true")
    parser.add_argument("--skip-ocr", action="store_true")
    args = parser.parse_args()

    cache_dir = resolve_cache_dir(args.cache_dir)
    if not args.skip_yolox:
        warmup_yolox(
            cache_dir,
            args.variant,
            os.environ.get("YOLOX_MODEL_URL", ""),
            os.environ.get("YOLOX_MODEL_PATH", ""),
            args.sha256,
        )
    if not args.skip_ocr:
        warmup_rapidocr(cache_dir)
    print(f"[WARMUP] completed at {cache_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
