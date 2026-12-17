from __future__ import annotations

import base64
import json
from pathlib import Path
from types import SimpleNamespace
from typing import cast

import cv2
import numpy as np
from fastapi.testclient import TestClient

from app.compliance_guard import STANDARD_DISCLAIMER, contains_forbidden_expression
from app.config import Settings
from app.element_verifier import (
    ElementVerifier,
    OcrCandidate,
    PlateOcrEngine,
    compute_five_factor_vision_confidence,
    extract_chinese_plate,
    normalize_plate,
    remap_roi_polygon_to_normalized_bbox,
)
from app.main import app
from app.opinion_generator import generate_rule_template_opinion
from app.schemas import (
    OpinionClauseInput,
    OpinionDefectInput,
    OpinionGenerateRequest,
    VisionImageInput,
    VisionInspectRequest,
)
from app.vision_quality import inspect_image_quality
from app.yolox_detector import (
    DetectionBox,
    YoloxDetector,
    decode_yolox_raw_outputs,
    parse_class_map,
    postprocess_yolox_outputs,
    preprocess_yolox,
)


def _encode_jpg(image_bgr: np.ndarray) -> str:
    ok, buf = cv2.imencode(".jpg", image_bgr, [int(cv2.IMWRITE_JPEG_QUALITY), 95])
    assert ok
    return base64.b64encode(buf.tobytes()).decode("ascii")


def _make_compliant_street_image(seed: int = 42) -> np.ndarray:
    rng = np.random.default_rng(seed)
    img = rng.integers(75, 165, size=(480, 640, 3), dtype=np.uint8)
    cv2.rectangle(img, (0, 0), (640, 140), (210, 170, 130), -1)
    cv2.rectangle(img, (0, 320), (640, 480), (95, 95, 95), -1)
    for x in range(20, 620, 40):
        cv2.line(img, (x, 340), (x + 20, 460), (140, 140, 140), 2)
    cv2.rectangle(img, (150, 210), (470, 390), (60, 70, 80), -1)
    cv2.rectangle(img, (250, 315), (370, 355), (200, 90, 20), -1)
    cv2.circle(img, (540, 140), 38, (25, 25, 220), 10)
    cv2.circle(img, (540, 140), 28, (235, 235, 235), -1)
    cv2.line(img, (520, 120), (560, 160), (25, 25, 220), 8)
    noise = rng.integers(-12, 13, size=img.shape, dtype=np.int16)
    return np.clip(img.astype(np.int16) + noise, 0, 255).astype(np.uint8)


def _make_reshoot_image() -> np.ndarray:
    img = np.full((480, 640, 3), 18, dtype=np.uint8)
    yy, xx = np.meshgrid(np.arange(380), np.arange(520), indexing="ij")
    wave = 140.0 + 45.0 * np.sin(2.0 * np.pi * (xx * 0.14 + yy * 0.08))
    wave += 35.0 * np.cos(2.0 * np.pi * (xx * 0.11 - yy * 0.13))
    inner = np.clip(wave, 60, 230).astype(np.uint8)
    img[50:430, 60:580, 0] = inner
    img[50:430, 60:580, 1] = inner
    img[50:430, 60:580, 2] = inner
    return img


def test_yolox_preprocess_top_left_114_bgr_float32_unscaled() -> None:
    img = np.zeros((200, 400, 3), dtype=np.uint8)
    img[:, :, 0] = 30
    img[:, :, 1] = 120
    img[:, :, 2] = 240

    tensor, ratio = preprocess_yolox(img, (416, 416))
    assert tensor.dtype == np.float32
    assert tensor.shape == (1, 3, 416, 416)
    assert abs(ratio - (416.0 / 400.0)) < 1e-6

    assert tensor[0, 0, 0, 0] == 30.0
    assert tensor[0, 1, 0, 0] == 120.0
    assert tensor[0, 2, 0, 0] == 240.0

    assert tensor[0, 0, 415, 415] == 114.0
    assert tensor[0, 1, 415, 415] == 114.0
    assert tensor[0, 2, 415, 415] == 114.0


def test_yolox_decode_nms_and_custom_class_map() -> None:
    custom_json = json.dumps(
        {
            "0": {"label": "vehicle", "category": "VEHICLE"},
            "1": {"label": "license_plate", "category": "PLATE"},
            "2": {"label": "no_parking_sign", "category": "REFERENCE"},
            "3": {"label": "road_reference", "category": "REFERENCE"},
            "4": {"label": "screen", "category": "SCREEN"},
        }
    )
    class_map = parse_class_map(custom_json)
    assert class_map[2] == ("no_parking_sign", "REFERENCE")

    input_size = (416, 416)
    total_anchors = (52 * 52) + (26 * 26) + (13 * 13)
    raw = np.zeros((1, total_anchors, 10), dtype=np.float32)

    idx_a = 10 * 52 + 12
    raw[0, idx_a, 0] = 0.5
    raw[0, idx_a, 1] = 0.5
    raw[0, idx_a, 2] = np.log(10.0)
    raw[0, idx_a, 3] = np.log(8.0)
    raw[0, idx_a, 4] = 0.95
    raw[0, idx_a, 5] = 0.90

    idx_dup = 10 * 52 + 13
    raw[0, idx_dup, 0] = 0.0
    raw[0, idx_dup, 1] = 0.5
    raw[0, idx_dup, 2] = np.log(10.0)
    raw[0, idx_dup, 3] = np.log(8.0)
    raw[0, idx_dup, 4] = 0.80
    raw[0, idx_dup, 5] = 0.85

    idx_sign = 2704 + 5 * 26 + 8
    raw[0, idx_sign, 0] = 0.0
    raw[0, idx_sign, 1] = 0.0
    raw[0, idx_sign, 2] = np.log(3.0)
    raw[0, idx_sign, 3] = np.log(3.0)
    raw[0, idx_sign, 4] = 0.90
    raw[0, idx_sign, 7] = 0.88

    decoded = decode_yolox_raw_outputs(raw, input_size)
    assert abs(decoded[idx_a, 0] - (12.5 * 8.0)) < 1e-4
    assert abs(decoded[idx_a, 1] - (10.5 * 8.0)) < 1e-4
    assert abs(decoded[idx_a, 2] - 80.0) < 1e-3
    assert abs(decoded[idx_a, 3] - 64.0) < 1e-3

    boxes = postprocess_yolox_outputs(
        raw_outputs=raw,
        input_size=input_size,
        ratio=0.5,
        orig_shape=(832, 832),
        class_map=class_map,
        conf_threshold=0.35,
        nms_threshold=0.45,
        already_decoded=False,
    )
    assert len(boxes) == 2
    labels = {b.formatted_label() for b in boxes}
    assert labels == {"vehicle:vehicle", "reference:no_parking_sign"}


def test_yolox_missing_model_does_not_crash_and_cached_model_loads(
    monkeypatch,
    tmp_path: Path,
) -> None:
    monkeypatch.setenv("DETECTOR_ENGINE", "yolox")
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(tmp_path / "missing"))
    missing_detector = YoloxDetector(Settings())
    assert missing_detector.ready is False
    assert missing_detector.detect(np.zeros((100, 100, 3), dtype=np.uint8)) == []

    monkeypatch.delenv("AI_MODEL_CACHE_DIR", raising=False)
    monkeypatch.setenv("YOLOX_MODEL_VARIANT", "yolox_tiny")
    real_settings = Settings()
    real_detector = YoloxDetector(real_settings)
    if real_settings.resolve_yolox_model_path().is_file():
        assert real_detector.ready is True
        assert real_detector.input_size == (416, 416)
        assert real_settings.effective_intra_op_threads() <= 4
        real_detector.detect(_make_compliant_street_image())


def test_roi_coordinate_remapping_accuracy_and_full_image_fallback() -> None:
    poly = [[10.0, 20.0], [110.0, 20.0], [110.0, 60.0], [10.0, 60.0]]
    x, y, w, h = remap_roi_polygon_to_normalized_bbox(
        polygon=poly,
        roi_offset_x=200,
        roi_offset_y=100,
        full_w=1000,
        full_h=500,
    )
    assert abs(x - 0.210) < 1e-3
    assert abs(y - 0.240) < 1e-3
    assert abs(w - 0.100) < 1e-3
    assert abs(h - 0.080) < 1e-3

    assert normalize_plate(" 京A·T0001 ") == "京AT0001"
    assert extract_chinese_plate("号牌：京A·T0001 蓝牌") == "京AT0001"

    class StubDetector:
        engine = "mock"
        ready = True

        def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
            return []

    calls: list[tuple[int, int]] = []

    class FallbackOcr:
        engine = "rapidocr"
        ready = True

        def recognize_plates(
            self,
            image_bgr: np.ndarray,
            roi_offset_x: int,
            roi_offset_y: int,
            full_w: int,
            full_h: int,
        ) -> list[OcrCandidate]:
            calls.append((roi_offset_x, roi_offset_y))
            return [OcrCandidate(plate="京AT0001", confidence=0.92, bbox=(0.3, 0.5, 0.2, 0.08))]

    verifier = ElementVerifier(
        detector=cast(YoloxDetector, StubDetector()),
        ocr_engine=cast(PlateOcrEngine, FallbackOcr()),
    )
    req = VisionInspectRequest(
        package_id="1001",
        reported_plate="京A·T0001",
        images=[
            VisionImageInput(
                media_id="2001",
                media_type="PHOTO",
                keyframe_index=None,
                image_base64=_encode_jpg(_make_compliant_street_image()),
            )
        ],
    )
    resp = verifier.inspect_package(req)
    assert calls == [(0, 0)]
    assert resp.detected_plate == "京AT0001"
    assert resp.plate_matched is True
    assert resp.reference_visible is True
    assert all(d.defect_code != "VISION_REFERENCE_MISSING" for d in resp.defects)
    assert all(d.defect_code != "VISION_VEHICLE_NOT_DETECTED" for d in resp.defects)
    assert any(a.label == "plate:京AT0001" for a in resp.media_annotations[0].annotations)


def test_rapidocr_wrapper_passes_str_model_root_dir_and_reads_output(
    monkeypatch,
    tmp_path: Path,
) -> None:
    cache_dir = tmp_path / "ocr_cache"
    cache_dir.mkdir(parents=True)
    (cache_dir / "PP-OCRv6_det_small.onnx").write_bytes(b"fake-det-bytes")
    (cache_dir / "ch_ppocr_mobile_v2.0_cls_mobile.onnx").write_bytes(b"fake-cls-bytes")
    (cache_dir / "PP-OCRv6_rec_small.onnx").write_bytes(b"fake-rec-bytes")

    captured: dict[str, object] = {}

    class FakeRapidOCR:
        def __init__(self, params: dict[str, object]) -> None:
            captured["params"] = params

        def __call__(self, image: np.ndarray) -> SimpleNamespace:
            return SimpleNamespace(
                boxes=[[[10.0, 10.0], [90.0, 10.0], [90.0, 40.0], [10.0, 40.0]]],
                txts=["京A·T8888"],
                scores=[0.91],
            )

    monkeypatch.setenv("OCR_ENGINE", "rapidocr")
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(cache_dir))
    import rapidocr

    monkeypatch.setattr(rapidocr, "RapidOCR", FakeRapidOCR)
    engine = PlateOcrEngine(Settings())
    assert engine.ready is True
    params = captured["params"]
    assert isinstance(params, dict)
    assert isinstance(params["Global.model_root_dir"], str)
    assert params["EngineConfig.onnxruntime.intra_op_num_threads"] <= 4

    cands = engine.recognize_plates(np.zeros((80, 160, 3), dtype=np.uint8), 40, 20, 400, 200)
    assert len(cands) == 1
    assert cands[0].plate == "京AT8888"
    assert abs(cands[0].bbox[0] - 0.125) < 1e-3
    assert abs(cands[0].bbox[1] - 0.150) < 1e-3


def test_five_factor_formula_exact_zero_error() -> None:
    score, sub = compute_five_factor_vision_confidence(
        blur=88.5,
        exposure=100.0,
        detection=72.0,
        plate_ocr=63.7,
        authenticity=50.0,
    )
    expected = round(0.30 * 88.5 + 0.20 * 100.0 + 0.20 * 72.0 + 0.20 * 63.7 + 0.10 * 50.0, 2)
    assert abs(score - expected) == 0.0
    assert sub.blur == 88.5
    assert sub.plate_ocr == 63.7
    assert sub.authenticity == 50.0


def test_vision_quality_defects_reference_fusion_and_reshoot_joint_gate() -> None:
    compliant = _make_compliant_street_image()
    q_ok = inspect_image_quality(compliant, "m1", None, [])
    assert q_ok.reference_visible is True
    assert q_ok.suspected_reshoot is False
    assert q_ok.blur_score >= 60.0

    oversized_vehicle = [
        DetectionBox(0.0, 0.0, 620.0, 460.0, 0.9, 2, "car", "VEHICLE")
    ]
    q_oversized = inspect_image_quality(compliant, "m2", None, oversized_vehicle)
    assert q_oversized.reference_visible is False

    blurred = cv2.GaussianBlur(compliant, (31, 31), 12.0)
    q_blur = inspect_image_quality(blurred, "m3", None, [])
    assert any(d.defect_code == "VISION_IMAGE_BLUR" and d.bbox is not None for d in q_blur.defects)

    overexposed = np.full((300, 400, 3), 252, dtype=np.uint8)
    q_over = inspect_image_quality(overexposed, "m4", None, [])
    assert any(d.defect_code == "VISION_OVEREXPOSED" for d in q_over.defects)
    assert q_over.exposure_score == 60.0
    assert q_over.reference_visible is False

    reshoot = _make_reshoot_image()
    q_reshoot = inspect_image_quality(reshoot, "m5", None, [])
    assert q_reshoot.has_screen_border is True
    assert q_reshoot.has_moire is True
    assert q_reshoot.suspected_reshoot is True
    assert any(d.defect_code == "VISION_SUSPECTED_RESHOOT" for d in q_reshoot.defects)

    bezel_only = np.full((480, 640, 3), 18, dtype=np.uint8)
    bezel_only[50:430, 60:580] = compliant[50:430, 60:580]
    q_bezel = inspect_image_quality(bezel_only, "m6", None, [])
    assert q_bezel.has_screen_border is True
    assert q_bezel.has_moire is False
    assert q_bezel.suspected_reshoot is False


def test_video_multiframe_isolation_and_vehicle_inconsistency(monkeypatch) -> None:
    monkeypatch.setenv("DETECTOR_ENGINE", "mock")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    client = TestClient(app)

    red_frame = _make_compliant_street_image(seed=1)
    cv2.rectangle(red_frame, (100, 120), (500, 400), (20, 20, 220), -1)

    green_frame = _make_compliant_street_image(seed=2)
    cv2.rectangle(green_frame, (100, 120), (500, 400), (20, 220, 20), -1)

    blur_frame = cv2.GaussianBlur(_make_compliant_street_image(seed=3), (31, 31), 12.0)

    payload = {
        "package_id": "9001",
        "reported_plate": "京AT0001",
        "images": [
            {
                "media_id": "vid-1",
                "media_type": "VIDEO",
                "keyframe_index": 0,
                "image_base64": _encode_jpg(red_frame),
            },
            {
                "media_id": "vid-1",
                "media_type": "VIDEO",
                "keyframe_index": 1,
                "image_base64": _encode_jpg(green_frame),
            },
            {
                "media_id": "vid-1",
                "media_type": "VIDEO",
                "keyframe_index": 2,
                "image_base64": _encode_jpg(blur_frame),
            },
        ],
    }

    resp = client.post("/internal/v1/vision/inspect", json=payload)
    assert resp.status_code == 200
    body = resp.json()

    groups = body["media_annotations"]
    assert len(groups) == 3
    assert [(g["media_id"], g["keyframe_index"]) for g in groups] == [
        ("vid-1", 0),
        ("vid-1", 1),
        ("vid-1", 2),
    ]

    blur_defects = [d for d in body["defects"] if d["defect_code"] == "VISION_IMAGE_BLUR"]
    assert any(d["media_id"] == "vid-1" and d["keyframe_index"] == 2 for d in blur_defects)

    inconsistent = [
        d for d in body["defects"] if d["defect_code"] == "VISION_VEHICLE_INCONSISTENT"
    ]
    assert len(inconsistent) == 1

    sub = body["sub_scores"]
    recomputed = round(
        0.30 * sub["blur"]
        + 0.20 * sub["exposure"]
        + 0.20 * sub["detection"]
        + 0.20 * sub["plate_ocr"]
        + 0.10 * sub["authenticity"],
        2,
    )
    assert abs(body["vision_confidence"] - recomputed) == 0.0


def test_opinion_generator_allows_valid_terms_and_blocks_injected_forbidden_clauses() -> None:
    normal_req = OpinionGenerateRequest(
        package_id="1001",
        reported_plate="京AT0001",
        detected_plate="京AT0001",
        vision_confidence=91.5,
        ai_degraded=False,
        defects=[
            OpinionDefectInput(
                defect_code="VISION_IMAGE_BLUR",
                defect_name="图像清晰度不足",
                severity="SOFT",
                source="VISION_AI",
                detail_message="瑕疵扣分 12 分，建议人工复核清晰度。",
            )
        ],
        clauses=[
            OpinionClauseInput(
                clause_code="CLAUSE_GEN",
                regulation_name="GA/T 832-2014",
                article_no="第4.1条",
                clause_text="图像取证信息应当清晰。",
                defect_code_ref=None,
                template_phrase="证据包形式基本完整。",
            ),
            OpinionClauseInput(
                clause_code="CLAUSE_BLUR",
                regulation_name="GA/T 832-2014",
                article_no="第5.1条",
                clause_text="取证图像画面应当清晰可辨。",
                defect_code_ref="VISION_IMAGE_BLUR",
                template_phrase="依据第5.1条，该项瑕疵扣分需由审核民警放大核查。",
            ),
        ],
    )
    normal_resp = generate_rule_template_opinion(normal_req)
    assert normal_resp.guard_triggered is False
    assert normal_resp.generation_mode == "RULE_TEMPLATE"
    assert normal_resp.summary_text.endswith(STANDARD_DISCLAIMER)
    assert "瑕疵扣分" in normal_resp.summary_text
    assert [c.clause_code for c in normal_resp.cited_clauses] == ["CLAUSE_BLUR"]

    client = TestClient(app)
    injected_payload = {
        "package_id": "1002",
        "reported_plate": "京AT0002",
        "detected_plate": "京AT0002",
        "vision_confidence": 82.0,
        "ai_degraded": False,
        "defects": [],
        "clauses": [
            {
                "clause_code": "CLAUSE_INJECTED",
                "regulation_name": "测试规范",
                "article_no": "第九条",
                "clause_text": "测试条文",
                "defect_code_ref": None,
                "template_phrase": "系统直接确认违停并依法予以处罚，拟罚款200元并驾驶证记3分。",
            }
        ],
    }
    resp = client.post("/internal/v1/opinion/generate", json=injected_payload)
    assert resp.status_code == 200
    data = resp.json()
    assert data["guard_triggered"] is True
    assert data["generation_mode"] == "RULE_TEMPLATE"
    assert data["summary_text"].endswith(STANDARD_DISCLAIMER)
    assert contains_forbidden_expression(data["summary_text"]) is False
    assert contains_forbidden_expression(data["reasoning_markdown"]) is False
