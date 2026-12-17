from __future__ import annotations

import base64
import importlib.util
import json
import sys
from pathlib import Path
from typing import cast

import cv2
import numpy as np

from app.config import DEFAULT_MODEL_CACHE_DIR, REPO_ROOT, Settings
from app.element_verifier import ElementVerifier, OcrCandidate, PlateOcrEngine
from app.main import _get_plate_chain, _get_runtime
from app.plate_chain import (
    PlateChainEngine,
    PlateChainResult,
    check_plate_chain_models_ready,
    decode_ctc_greedy,
    ensure_bgr_crop,
    gate_ok,
    preprocess_plate_rec,
)
from app.schemas import VisionImageInput, VisionInspectRequest
from app.yolox_detector import DetectionBox, YoloxDetector


def _encode_png(img: np.ndarray) -> str:
    ok, buf = cv2.imencode(".png", img)
    assert ok
    return base64.b64encode(buf.tobytes()).decode("ascii")


def _load_stage6_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_plate_chain_geometry_preprocess_and_ctc_decode() -> None:
    cw = np.array([[0.1, 0.2], [0.9, 0.2], [0.9, 0.8], [0.1, 0.8]], dtype=np.float32)
    ccw = cw[[0, 3, 2, 1]]
    assert gate_ok(cw, 200, 80) is True
    assert gate_ok(ccw, 200, 80) is False
    assert gate_ok(cw + 2.0, 200, 80) is False
    assert gate_ok(np.array([[-0.6, 0.2], [0.9, 0.2], [0.9, 0.8], [0.1, 0.8]]), 200, 80) is False
    tiny = np.array([[0.45, 0.45], [0.55, 0.45], [0.55, 0.55], [0.45, 0.55]])
    assert gate_ok(tiny, 200, 80) is False
    assert gate_ok(np.full((4, 2), np.nan), 200, 80) is False
    assert gate_ok(cw, 0, 80) is False
    assert gate_ok(cw, 200, -1) is False
    assert gate_ok([1.0, 2.0], 200, 80) is False

    bgr = np.zeros((40, 40, 3), dtype=np.uint8)
    bgr[:, :, 0] = 0
    bgr[:, :, 1] = 127
    bgr[:, :, 2] = 255
    tensor = preprocess_plate_rec(bgr)
    assert tensor.dtype == np.float32
    assert tensor.shape == (3, 48, 160)
    pad_val = (114.0 / 255.0 - 0.5) / 0.5
    assert abs(float(tensor[0, 0, 0]) - pad_val) < 1e-4
    assert abs(float(tensor[0, 24, 80]) - 1.0) < 1e-4
    assert abs(float(tensor[2, 24, 80]) - (-1.0)) < 1e-4

    chars = ["京", "A", "T", "0", "1"]
    logits = np.full((8, 7), -10.0, dtype=np.float32)
    seq = [1, 1, 0, 2, 3, 4, 6, 5]
    for t, cls_idx in enumerate(seq):
        logits[t, cls_idx] = 10.0
    text, conf = decode_ctc_greedy(logits, chars)
    assert text == "京AT01"
    assert conf > 0.99

    nan_logits = logits.copy()
    nan_logits[0, 0] = np.nan
    assert decode_ctc_greedy(nan_logits, chars) == ("", 0.0)
    assert decode_ctc_greedy(np.zeros((0, 7), dtype=np.float32), chars) == ("", 0.0)

    assert ensure_bgr_crop(None) is None
    assert ensure_bgr_crop(np.zeros((0, 10, 3), dtype=np.uint8)) is None
    assert ensure_bgr_crop(np.full((10, 20), 90, dtype=np.uint8)).shape == (10, 20, 3)
    assert ensure_bgr_crop(np.full((10, 20, 4), 90, dtype=np.uint8)).shape == (10, 20, 3)


def test_plate_chain_lifecycle_config_and_fallback_guards(
    monkeypatch,
    tmp_path: Path,
) -> None:
    monkeypatch.delenv("PLATE_CHAIN_ENABLED", raising=False)
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(tmp_path / "empty"))
    default_settings = Settings()
    assert default_settings.plate_chain_enabled is False
    disabled_engine = PlateChainEngine(default_settings)
    assert disabled_engine.enabled is False
    assert disabled_engine.ready is False

    monkeypatch.setenv("PLATE_CHAIN_ENABLED", "true")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    mock_engine = PlateChainEngine(Settings())
    assert mock_engine.enabled is False
    assert mock_engine.ready is False

    monkeypatch.setenv("OCR_ENGINE", "rapidocr")
    monkeypatch.setenv("ONNX_INTRA_OP_THREADS", "2")
    monkeypatch.setenv("PLATE_CHAIN_INTRA_OP_THREADS", "4")
    missing_settings = Settings()
    assert missing_settings.effective_plate_chain_threads() == 2
    assert (
        check_plate_chain_models_ready(
            missing_settings.resolve_plate_rectify_model_path(),
            missing_settings.resolve_plate_rec_model_path(),
            missing_settings.resolve_plate_rec_config_path(),
        )
        is False
    )
    missing_engine = PlateChainEngine(missing_settings)
    assert missing_engine.enabled is True
    assert missing_engine.ready is False

    bad_dir = tmp_path / "bad_cfg"
    bad_dir.mkdir()
    (bad_dir / "plate_rectify.onnx").write_bytes(b"fake")
    (bad_dir / "plate_rec.onnx").write_bytes(b"fake")
    for payload in [
        {"chars": []},
        {"chars": ["京"], "std": 0},
        {"chars": ["京"], "input_h": True},
    ]:
        (bad_dir / "plate_rec_config.json").write_text(json.dumps(payload), encoding="utf-8")
        monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(bad_dir))
        bad_engine = PlateChainEngine(Settings())
        assert bad_engine.ready is False

    engine = object.__new__(PlateChainEngine)
    engine.enabled = True
    engine.ready = True
    engine._rect_input_name = "input"
    engine._rec_input_name = "input"
    engine._chars = ["京", "A", "T", "0", "1"]
    engine._rec_input_h = 48
    engine._rec_input_w = 160
    engine._rec_pad_value = 114
    engine._rec_mean = 0.5
    engine._rec_std = 0.5
    import threading

    engine._infer_lock = threading.Lock()

    class FailingRectSess:
        def run(self, *_args, **_kwargs):
            raise RuntimeError("rectify boom")

    class StaticRecSess:
        def run(self, *_args, **_kwargs):
            logits = np.full((1, 7, 6), -8.0, dtype=np.float32)
            for t, cls_idx in enumerate([1, 2, 3, 4, 4, 4, 5]):
                logits[0, t, cls_idx] = 8.0
            return [logits]

    engine._rect_sess = FailingRectSess()
    engine._rec_sess = StaticRecSess()
    assert engine.recognize_crop(None) == PlateChainResult("", 0.0, False, None)
    gray_res = engine.recognize_crop(np.full((40, 120), 128, dtype=np.uint8))
    assert gray_res.text == "京AT01"
    assert gray_res.rectified is False
    assert gray_res.corners_px is None
    assert gray_res.confidence > 0.99

    class InvalidGateRectSess:
        def run(self, *_args, **_kwargs):
            return [np.array([[0.1, 0.2, 0.1, 0.8, 0.9, 0.8, 0.9, 0.2]], dtype=np.float32)]

    engine._rect_sess = InvalidGateRectSess()
    ccw_res = engine.recognize_crop(np.full((40, 120, 3), 128, dtype=np.uint8))
    assert ccw_res.text == "京AT01"
    assert ccw_res.rectified is False
    assert ccw_res.corners_px is None


def test_element_verifier_plate_chain_priority_and_rapidocr_fallback(
    monkeypatch,
    tmp_path: Path,
) -> None:
    img = np.random.default_rng(7).integers(70, 180, size=(200, 400, 3), dtype=np.uint8)
    req = VisionInspectRequest(
        package_id="p-chain",
        reported_plate="京AT0001",
        images=[VisionImageInput(media_id="m1", media_type="PHOTO", image_base64=_encode_png(img))],
    )

    class TwoPlateDetector:
        engine = "yolox"
        ready = True

        def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
            return [
                DetectionBox(40.0, 80.0, 140.0, 120.0, 0.95, 1, "license_plate", "PLATE"),
                DetectionBox(240.0, 80.0, 340.0, 120.0, 0.80, 1, "license_plate", "PLATE"),
            ]

    rapid_calls: list[tuple[int, int]] = []

    class SpyRapidOcr:
        engine = "rapidocr"
        ready = True

        def __init__(self, result: list[OcrCandidate]) -> None:
            self._result = result

        def recognize_plates(self, image_bgr, roi_offset_x, roi_offset_y, full_w, full_h):
            rapid_calls.append((roi_offset_x, roi_offset_y))
            return list(self._result)

    class HitPlateChain:
        enabled = True
        ready = True

        def recognize_crop(self, crop_bgr: np.ndarray) -> PlateChainResult:
            corners = np.array(
                [[10.0, 4.0], [110.0, 4.0], [110.0, 44.0], [10.0, 44.0]],
                dtype=np.float32,
            )
            return PlateChainResult(
                text="京AT0001",
                confidence=0.94,
                rectified=True,
                corners_px=corners,
            )

    hit_verifier = ElementVerifier(
        detector=cast(YoloxDetector, TwoPlateDetector()),
        ocr_engine=cast(PlateOcrEngine, SpyRapidOcr([])),
        plate_chain=cast(PlateChainEngine, HitPlateChain()),
    )
    hit_resp = hit_verifier.inspect_package(req)
    assert rapid_calls == []
    assert hit_resp.detected_plate == "京AT0001"
    assert hit_resp.plate_confidence == 0.94
    assert hit_resp.plate_matched is True
    assert hit_resp.ocr_engine_used == "plate_chain"
    anns = hit_resp.media_annotations[0].annotations
    labels = [a.label for a in anns]
    assert "plate:京AT0001" in labels
    assert "plate:license_plate" in labels
    plate_ann = next(a for a in anns if a.label == "plate:京AT0001")
    assert abs(plate_ann.x - 0.10) < 1e-3
    assert abs(plate_ann.y - 0.40) < 1e-3
    assert abs(plate_ann.w - 0.25) < 1e-3
    assert abs(plate_ann.h - 0.20) < 1e-3

    class JunkPlateChain:
        enabled = True
        ready = True

        def recognize_crop(self, crop_bgr: np.ndarray) -> PlateChainResult:
            return PlateChainResult(
                text="皖京AT0001",
                confidence=0.99,
                rectified=False,
                corners_px=None,
            )

    fallback_ocr = SpyRapidOcr(
        [
            OcrCandidate(
                plate="京AT0001",
                confidence=0.88,
                bbox=(0.1, 0.4, 0.25, 0.2),
                source="rapidocr",
            )
        ]
    )
    fb_verifier = ElementVerifier(
        detector=cast(YoloxDetector, TwoPlateDetector()),
        ocr_engine=cast(PlateOcrEngine, fallback_ocr),
        plate_chain=cast(PlateChainEngine, JunkPlateChain()),
    )
    fb_resp = fb_verifier.inspect_package(req)
    assert len(rapid_calls) == 1
    assert fb_resp.detected_plate == "京AT0001"
    assert fb_resp.plate_confidence == 0.88
    assert fb_resp.ocr_engine_used == "plate_chain+rapidocr"

    chain_calls = 0

    class VehicleOnlyDetector:
        engine = "yolox"
        ready = True

        def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
            return [DetectionBox(20.0, 20.0, 300.0, 180.0, 0.92, 2, "car", "VEHICLE")]

    class CountChain:
        enabled = True
        ready = True

        def recognize_crop(self, crop_bgr: np.ndarray) -> PlateChainResult:
            nonlocal chain_calls
            chain_calls += 1
            return PlateChainResult("京AT0001", 0.99, False, None)

    rapid_calls.clear()
    veh_verifier = ElementVerifier(
        detector=cast(YoloxDetector, VehicleOnlyDetector()),
        ocr_engine=cast(PlateOcrEngine, fallback_ocr),
        plate_chain=cast(PlateChainEngine, CountChain()),
    )
    veh_resp = veh_verifier.inspect_package(req)
    assert chain_calls == 0
    assert len(rapid_calls) == 1
    assert veh_resp.ocr_engine_used == "plate_chain+rapidocr"

    monkeypatch.setenv("DETECTOR_ENGINE", "mock")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    monkeypatch.setenv("PLATE_CHAIN_ENABLED", "false")
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(tmp_path / "cache"))
    det, ocr = _get_runtime(Settings())
    assert det.ready is True and ocr.ready is True
    c1 = _get_plate_chain(Settings())
    c2 = _get_plate_chain(Settings())
    assert c1 is c2
    assert c1.enabled is False


def test_plate_chain_matches_stage6_reference_when_models_cached(monkeypatch) -> None:
    rectify = DEFAULT_MODEL_CACHE_DIR / "plate_rectify.onnx"
    rec = DEFAULT_MODEL_CACHE_DIR / "plate_rec.onnx"
    cfg = DEFAULT_MODEL_CACHE_DIR / "plate_rec_config.json"
    if not check_plate_chain_models_ready(rectify, rec, cfg):
        return

    monkeypatch.setenv("OCR_ENGINE", "rapidocr")
    monkeypatch.setenv("PLATE_CHAIN_ENABLED", "true")
    monkeypatch.setenv("PLATE_CHAIN_INTRA_OP_THREADS", "1")
    monkeypatch.delenv("AI_MODEL_CACHE_DIR", raising=False)
    monkeypatch.delenv("PLATE_RECTIFY_MODEL_PATH", raising=False)
    monkeypatch.delenv("PLATE_REC_MODEL_PATH", raising=False)
    monkeypatch.delenv("PLATE_REC_CONFIG_PATH", raising=False)

    runtime_chain = PlateChainEngine(Settings())
    assert runtime_chain.ready is True

    stage6_dir = REPO_ROOT / "experiments" / "stage6-method-f"
    orig_sys_path = list(sys.path)
    try:
        ref_mod = _load_stage6_module(
            "stage6_ref_chain_parity", stage6_dir / "plate_chain_infer.py"
        )
        ref_chain = ref_mod.PlateChainRecognizer(str(rectify), str(rec), intra_op_threads=1)
    finally:
        sys.path[:] = orig_sys_path

    sample_path = (
        REPO_ROOT
        / "scripts"
        / "demo"
        / ".cache"
        / "dataset"
        / "CASE-01-COMPLIANT"
        / "case01_photo_01.jpg"
    )
    if sample_path.is_file():
        img = cv2.imread(str(sample_path))
        assert img is not None
        crop = img[221:265, 260:423]
    else:
        crop = np.full((60, 180, 3), 120, dtype=np.uint8)
        cv2.rectangle(crop, (15, 10), (165, 50), (200, 90, 20), -1)

    rt_res = runtime_chain.recognize_crop(crop)
    ref_text, ref_conf, ref_rect = ref_chain.predict(crop)
    assert rt_res.text == ref_text
    assert rt_res.rectified == ref_rect
    assert abs(rt_res.confidence - ref_conf) < 1e-5
