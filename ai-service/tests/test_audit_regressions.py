from __future__ import annotations

import base64
import importlib.util
import inspect
import io
import json
import sys
import warnings
from pathlib import Path
from types import SimpleNamespace
from typing import cast

import cv2
import numpy as np
import pytest
from fastapi.testclient import TestClient
from PIL import Image
from pydantic import ValidationError

from app.compliance_guard import (
    SAFE_FALLBACK_BODY,
    STANDARD_DISCLAIMER,
    contains_forbidden_expression,
    inspect_and_guard,
)
from app.config import DEFAULT_MODEL_CACHE_DIR, REPO_ROOT, Settings
from app.element_verifier import (
    ClientImageInputError,
    ElementVerifier,
    OcrCandidate,
    PlateOcrEngine,
    check_rapidocr_models_ready,
    decode_base64_image,
    extract_chinese_plate,
    find_missing_rapidocr_stages,
    normalize_plate,
    remap_roi_polygon_to_normalized_bbox,
)
from app.main import BodySizeLimitMiddleware, _get_runtime, app, create_app, health
from app.opinion_generator import generate_rule_template_opinion
from app.schemas import (
    OpinionClauseInput,
    OpinionDefectInput,
    OpinionGenerateRequest,
    VisionImageInput,
    VisionInspectRequest,
)
from app.vision_quality import (
    compute_blur_tile_bbox,
    compute_mask_bbox,
    detect_occlusion_risk,
    detect_traffic_sign_or_marking_cues,
    inspect_image_quality,
)
from app.yolox_detector import (
    DetectionBox,
    YoloxDetector,
    decode_yolox_raw_outputs,
    nms_boxes,
    parse_class_map,
    postprocess_yolox_outputs,
)


def _encode_png(image_bgr: np.ndarray) -> str:
    ok, buf = cv2.imencode(".png", image_bgr)
    assert ok
    return base64.b64encode(buf.tobytes()).decode("ascii")


def _load_module(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def test_tiny_images_do_not_crash_or_produce_nan(monkeypatch) -> None:
    monkeypatch.setenv("DETECTOR_ENGINE", "mock")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    client = TestClient(app)

    for h, w in [(2, 10), (1, 10), (10, 2), (1, 1)]:
        img = np.full((h, w, 3), 120, dtype=np.uint8)
        gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
        bbox = compute_blur_tile_bbox(gray, None)
        assert bbox.x == 0.0 and bbox.y == 0.0 and bbox.w == 1.0 and bbox.h == 1.0

        with warnings.catch_warnings():
            warnings.simplefilter("error", RuntimeWarning)
            res = inspect_image_quality(img, f"tiny-{h}x{w}", None, [])
        assert np.isfinite(res.blur_score)
        assert np.isfinite(res.exposure_score)
        assert res.backlight is False
        for d in res.defects:
            if d.bbox is not None:
                assert d.bbox.x + d.bbox.w <= 1.0
                assert d.bbox.y + d.bbox.h <= 1.0

        resp = client.post(
            "/internal/v1/vision/inspect",
            json={
                "package_id": f"pkg-{h}x{w}",
                "images": [
                    {
                        "media_id": "m-1",
                        "media_type": "PHOTO",
                        "image_base64": _encode_png(img),
                    }
                ],
            },
        )
        assert resp.status_code == 200
        assert np.isfinite(resp.json()["vision_confidence"])


def test_compute_mask_bbox_never_exceeds_unit_bounds() -> None:
    for h, w, py, px in [
        (1000, 1000, 999, 999),
        (1000, 1000, 995, 995),
        (1000, 1000, 0, 999),
        (1, 1, 0, 0),
        (333, 777, 332, 776),
    ]:
        mask = np.zeros((h, w), dtype=bool)
        mask[py, px] = True
        bbox = compute_mask_bbox(mask, "edge", None)
        assert 0.0 <= bbox.x <= 1.0
        assert 0.0 <= bbox.y <= 1.0
        assert 0.0 <= bbox.w <= 1.0
        assert 0.0 <= bbox.h <= 1.0
        assert bbox.x + bbox.w <= 1.0
        assert bbox.y + bbox.h <= 1.0


def test_occlusion_reshoot_and_reference_cues(monkeypatch) -> None:
    rng = np.random.default_rng(7)
    textured = rng.integers(60, 180, size=(200, 300, 3), dtype=np.uint8)
    gray_ok = cv2.cvtColor(textured, cv2.COLOR_BGR2GRAY)
    occ_ok, _ = detect_occlusion_risk(gray_ok)
    assert occ_ok is False

    sky_top = gray_ok.copy()
    sky_top[:50, :] = 235
    occ_sky, _ = detect_occlusion_risk(sky_top)
    assert occ_sky is False

    dark_left = gray_ok.copy()
    dark_left[:, :70] = 12
    occ_dark, bbox_dark = detect_occlusion_risk(dark_left)
    assert occ_dark is True and bbox_dark is not None and bbox_dark.label == "左侧遮挡风险"

    bright_right = gray_ok.copy()
    bright_right[:, 220:] = 248
    occ_bright, bbox_bright = detect_occlusion_risk(bright_right)
    assert occ_bright is True and bbox_bright is not None and bbox_bright.label == "右侧遮挡风险"

    flat_overexposed = np.full((200, 300), 252, dtype=np.uint8)
    occ_flat, _ = detect_occlusion_risk(flat_overexposed)
    assert occ_flat is False

    bezel = np.full((300, 400, 3), 15, dtype=np.uint8)
    bezel[30:270, 40:360] = rng.integers(90, 180, size=(240, 320, 3), dtype=np.uint8)
    screen_box = DetectionBox(40.0, 30.0, 360.0, 270.0, 0.92, 62, "tv", "SCREEN")
    q_screen = inspect_image_quality(bezel, "m-scr", None, [screen_box])
    assert q_screen.has_moire is False
    assert q_screen.suspected_reshoot is True
    reshoot_defect = next(
        d for d in q_screen.defects if d.defect_code == "VISION_SUSPECTED_RESHOOT"
    )
    assert "摩尔纹" not in reshoot_defect.detail_message
    assert reshoot_defect.bbox is not None
    assert abs(reshoot_defect.bbox.x - 0.1) < 1e-3
    assert abs(reshoot_defect.bbox.w - 0.8) < 1e-3

    plain = np.full((300, 400, 3), 120, dtype=np.uint8)
    cv2.circle(plain, (200, 150), 25, (10, 10, 230), -1)
    hsv_plain = cv2.cvtColor(plain, cv2.COLOR_BGR2HSV)
    veh = DetectionBox(120.0, 80.0, 280.0, 220.0, 0.9, 2, "car", "VEHICLE")
    assert detect_traffic_sign_or_marking_cues(hsv_plain, None) is True
    assert detect_traffic_sign_or_marking_cues(hsv_plain, veh) is False

    giant_yellow = np.full((200, 800, 3), 120, dtype=np.uint8)
    giant_yellow[10:190, 10:790] = (10, 220, 230)
    hsv_yellow = cv2.cvtColor(giant_yellow, cv2.COLOR_BGR2HSV)
    assert detect_traffic_sign_or_marking_cues(hsv_yellow) is False

    called = False

    def _boom(*_args, **_kwargs):
        nonlocal called
        called = True
        return 5.0

    monkeypatch.setattr("app.vision_quality.compute_background_shannon_entropy", _boom)
    huge_veh = DetectionBox(0.0, 0.0, 295.0, 195.0, 0.95, 2, "car", "VEHICLE")
    q_huge = inspect_image_quality(textured, "m-huge", None, [huge_veh])
    assert called is False
    assert q_huge.reference_visible is False


def test_opinion_generator_clause_fallback_and_forbidden_cited_filtering() -> None:
    generic_clause = OpinionClauseInput(
        clause_code="CLAUSE_GEN",
        regulation_name="GA/T 832-2014",
        article_no="第4.1条",
        clause_text="图像质量基本完整，关键视觉要素清晰可辨。",
        defect_code_ref=None,
        template_phrase="图像质量基本完整，关键视觉要素清晰可辨。",
    )

    degraded_req = OpinionGenerateRequest(
        package_id="p-deg",
        vision_confidence=50.0,
        ai_degraded=True,
        defects=[],
        clauses=[generic_clause],
    )
    degraded_resp = generate_rule_template_opinion(degraded_req)
    assert degraded_resp.cited_clauses == []
    assert "清晰可辨" not in degraded_resp.summary_text

    unmatched_defect_req = OpinionGenerateRequest(
        package_id="p-unm",
        vision_confidence=72.0,
        ai_degraded=False,
        defects=[
            OpinionDefectInput(
                defect_code="VISION_CUSTOM_NO_CLAUSE",
                defect_name="未配置条文瑕疵",
                severity="SOFT",
                source="VISION_AI",
                detail_message="需要人工复核。",
            )
        ],
        clauses=[generic_clause],
    )
    unmatched_resp = generate_rule_template_opinion(unmatched_defect_req)
    assert unmatched_resp.cited_clauses == []
    assert "清晰可辨" not in unmatched_resp.summary_text

    clean_req = OpinionGenerateRequest(
        package_id="p-ok",
        vision_confidence=92.0,
        ai_degraded=False,
        defects=[],
        clauses=[generic_clause],
    )
    clean_resp = generate_rule_template_opinion(clean_req)
    assert [c.clause_code for c in clean_resp.cited_clauses] == ["CLAUSE_GEN"]

    bad_reg_clause = OpinionClauseInput(
        clause_code="CLAUSE_BAD_REG",
        regulation_name="确认违停办法",
        article_no="第1条",
        clause_text="说明",
        defect_code_ref=None,
        template_phrase="正常提示。",
    )
    bad_art_clause = OpinionClauseInput(
        clause_code="CLAUSE_BAD_ART",
        regulation_name="合规规范",
        article_no="罚款200元条款",
        clause_text="说明",
        defect_code_ref=None,
        template_phrase="正常提示。",
    )
    mixed_resp = generate_rule_template_opinion(
        OpinionGenerateRequest(
            package_id="p-mix",
            vision_confidence=88.0,
            ai_degraded=False,
            defects=[],
            clauses=[generic_clause, bad_reg_clause, bad_art_clause],
        )
    )
    assert mixed_resp.guard_triggered is True
    assert [c.clause_code for c in mixed_resp.cited_clauses] == ["CLAUSE_GEN"]
    assert SAFE_FALLBACK_BODY in mixed_resp.summary_text
    assert SAFE_FALLBACK_BODY in mixed_resp.reasoning_markdown
    assert contains_forbidden_expression(mixed_resp.summary_text) is False
    assert contains_forbidden_expression(mixed_resp.reasoning_markdown) is False


def test_compliance_guard_repeated_and_embedded_disclaimer() -> None:
    base = "经预审核查，瑕疵扣分 8 分，建议人工复核。"
    dup = f"{base}\n{STANDARD_DISCLAIMER}\n{STANDARD_DISCLAIMER}"
    assert contains_forbidden_expression(dup) is False
    guarded, triggered = inspect_and_guard(dup)
    assert triggered is False
    assert guarded == f"{base}\n{STANDARD_DISCLAIMER}"

    embedded = f"前段提示。{STANDARD_DISCLAIMER}后段提示。"
    assert contains_forbidden_expression(embedded) is False
    guarded_emb, triggered_emb = inspect_and_guard(embedded)
    assert triggered_emb is False
    assert guarded_emb.endswith(STANDARD_DISCLAIMER)

    forbidden_dup = f"确认违停。{STANDARD_DISCLAIMER}\n{STANDARD_DISCLAIMER}"
    assert contains_forbidden_expression(forbidden_dup) is True
    _, blocked_dup = inspect_and_guard(forbidden_dup)
    assert blocked_dup is True

    split_smuggle = f"违法{STANDARD_DISCLAIMER}成立"
    assert contains_forbidden_expression(split_smuggle) is True
    _, blocked_split = inspect_and_guard(split_smuggle)
    assert blocked_split is True

    only_disclaimers = f"{STANDARD_DISCLAIMER}\n{STANDARD_DISCLAIMER}"
    fallback, fb_triggered = inspect_and_guard(only_disclaimers)
    assert fb_triggered is False
    assert fallback == f"{SAFE_FALLBACK_BODY}\n{STANDARD_DISCLAIMER}"


def test_check_rapidocr_models_ready_distinguishes_partial_and_non_ocr(tmp_path: Path) -> None:
    empty = tmp_path / "empty"
    assert check_rapidocr_models_ready(empty) is False
    empty.mkdir()
    assert check_rapidocr_models_ready(empty) is False

    only_det = tmp_path / "only_det"
    only_det.mkdir()
    (only_det / "PP-OCRv6_det_small.onnx").write_bytes(b"x")
    assert check_rapidocr_models_ready(only_det) is False
    assert find_missing_rapidocr_stages(only_det) == ("cls", "rec")

    only_plate = tmp_path / "only_plate"
    only_plate.mkdir()
    (only_plate / "plate_rec.onnx").write_bytes(b"x")
    (only_plate / "plate_rectify.onnx").write_bytes(b"x")
    (only_plate / "yolox_tiny.onnx").write_bytes(b"x")
    assert check_rapidocr_models_ready(only_plate) is False

    mixed_fake = tmp_path / "mixed_fake"
    mixed_fake.mkdir()
    (mixed_fake / "PP-OCRv6_det_small.onnx").write_bytes(b"x")
    (mixed_fake / "ch_ppocr_mobile_v2.0_cls_mobile.onnx").write_bytes(b"x")
    (mixed_fake / "plate_rec.onnx").write_bytes(b"x")
    assert check_rapidocr_models_ready(mixed_fake) is False
    assert find_missing_rapidocr_stages(mixed_fake) == ("rec",)

    zero_rec = tmp_path / "zero_rec"
    zero_rec.mkdir()
    (zero_rec / "PP-OCRv6_det_small.onnx").write_bytes(b"x")
    (zero_rec / "ch_ppocr_mobile_v2.0_cls_mobile.onnx").write_bytes(b"x")
    (zero_rec / "PP-OCRv6_rec_small.onnx").write_bytes(b"")
    assert check_rapidocr_models_ready(zero_rec) is False

    full = tmp_path / "full"
    full.mkdir()
    (full / "PP-OCRv6_det_small.onnx").write_bytes(b"x")
    (full / "ch_ppocr_mobile_v2.0_cls_mobile.onnx").write_bytes(b"x")
    (full / "PP-OCRv6_rec_small.onnx").write_bytes(b"x")
    assert check_rapidocr_models_ready(full) is True

    lcnet = tmp_path / "lcnet"
    lcnet.mkdir()
    (lcnet / "PP-OCRv5_det_mobile.onnx").write_bytes(b"x")
    (lcnet / "ch_PP-LCNet_x0_25_textline_ori_cls_mobile.onnx").write_bytes(b"x")
    (lcnet / "PP-OCRv5_rec_mobile.onnx").write_bytes(b"x")
    assert check_rapidocr_models_ready(lcnet) is True

    if (DEFAULT_MODEL_CACHE_DIR / "PP-OCRv6_det_small.onnx").is_file() and (
        DEFAULT_MODEL_CACHE_DIR / "PP-OCRv6_rec_small.onnx"
    ).is_file():
        assert check_rapidocr_models_ready(DEFAULT_MODEL_CACHE_DIR) is True


def test_plate_normalization_and_regex_rules() -> None:
    assert normalize_plate("京A\u2022T0001") == "京AT0001"
    assert normalize_plate("京A\u30fbT0001") == "京AT0001"
    assert normalize_plate("京A\uff0eT0001") == "京AT0001"
    assert normalize_plate("京A\uff0dT0001") == "京AT0001"
    assert normalize_plate("京A_T0001") == "京AT0001"

    valid_cases = [
        ("京AT0001", "京AT0001"),
        ("京A•T0001", "京AT0001"),
        ("京A・T0001", "京AT0001"),
        ("京AD12345", "京AD12345"),
        ("粤B12345D", "粤B12345D"),
        ("粤BDA1234", "粤BDA1234"),
        ("京A1234挂", "京A1234挂"),
        ("京A1234警", "京A1234警"),
        ("粤Z1234港", "粤Z1234港"),
        ("123456使", "123456使"),
        ("使123456", "使123456"),
        ("123456领", "123456领"),
        ("领123456", "领123456"),
        ("京O12345", "京O12345"),
        ("号牌：京A·T0001 蓝牌", "京AT0001"),
    ]
    for raw, expected in valid_cases:
        assert extract_chinese_plate(raw) == expected, raw

    invalid_cases = [
        "京AT00012026",
        "京A12345挂",
        "京A123456挂",
        "使A12345",
        "京I12345",
        "9123456使",
        "使1234567",
    ]
    for raw in invalid_cases:
        assert extract_chinese_plate(raw) is None, raw


def test_yolox_decoded_output_cross_class_nms_and_error_guards(monkeypatch, caplog) -> None:
    preds = np.zeros((1, 2, 13), dtype=np.float32)
    preds[0, 0, :4] = [100.0, 120.0, 80.0, 60.0]
    preds[0, 0, 4] = 0.95
    preds[0, 0, 5 + 2] = 0.90
    preds[0, 1, :4] = [102.0, 121.0, 80.0, 60.0]
    preds[0, 1, 4] = 0.85
    preds[0, 1, 5 + 7] = 0.88

    class_map = {
        2: ("car", "VEHICLE"),
        7: ("truck", "VEHICLE"),
    }
    boxes = postprocess_yolox_outputs(
        raw_outputs=preds,
        input_size=(416, 416),
        ratio=1.0,
        orig_shape=(416, 416),
        class_map=class_map,
        conf_threshold=0.35,
        nms_threshold=0.45,
        already_decoded=True,
    )
    assert len(boxes) == 1
    assert boxes[0].label == "car"

    with pytest.raises(RuntimeError):
        decode_yolox_raw_outputs(np.zeros((1, 10, 10), dtype=np.float32), (416, 416))

    with warnings.catch_warnings():
        warnings.simplefilter("error", RuntimeWarning)
        keep = nms_boxes(
            np.array([[10.0, 10.0, 10.0, 10.0], [10.0, 10.0, 10.0, 10.0]]),
            np.array([0.9, 0.8]),
            0.45,
        )
    assert keep == [0, 1]

    with pytest.raises(ValueError):
        parse_class_map(json.dumps({"-1": {"label": "car", "category": "VEHICLE"}}))

    with caplog.at_level("WARNING"):
        assert parse_class_map("{}") == {}
    assert any("empty" in rec.message.lower() for rec in caplog.records)

    monkeypatch.setenv("DETECTOR_ENGINE", "yolox")
    monkeypatch.setenv("YOLOX_CLASS_MAP", "{not-json")
    det = YoloxDetector(Settings())
    assert det.ready is False

    edge_box = DetectionBox(999.9999, 999.9999, 1000.0, 1000.0, 0.9, 2, "car", "VEHICLE")
    nx, ny, nw, nh = edge_box.to_normalized(1000, 1000)
    assert nx + nw <= 1.0 and ny + nh <= 1.0


def test_cascade_preserves_other_plates_and_degraded_mode(monkeypatch, tmp_path: Path) -> None:
    assert remap_roi_polygon_to_normalized_bbox([], 0, 0, 100, 100) == (0.0, 0.0, 0.0, 0.0)
    assert remap_roi_polygon_to_normalized_bbox([1.0, 2.0, 3.0], 0, 0, 100, 100) == (
        0.0,
        0.0,
        0.0,
        0.0,
    )
    assert remap_roi_polygon_to_normalized_bbox(
        [[float("nan"), 1.0], [2.0, 3.0]], 0, 0, 100, 100
    ) == (0.0, 0.0, 0.0, 0.0)

    img = np.random.default_rng(1).integers(60, 180, size=(200, 400, 3), dtype=np.uint8)

    class TwoPlateDetector:
        engine = "yolox"
        ready = True

        def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
            return [
                DetectionBox(20.0, 80.0, 120.0, 120.0, 0.9, 1, "plate", "PLATE"),
                DetectionBox(250.0, 80.0, 350.0, 120.0, 0.85, 1, "plate", "PLATE"),
            ]

    class FirstOnlyOcr:
        engine = "rapidocr"
        ready = True

        def recognize_plates(self, image_bgr, roi_offset_x, roi_offset_y, full_w, full_h):
            if roi_offset_x < 100:
                return [OcrCandidate(plate="京AT0001", confidence=0.9, bbox=(0.05, 0.4, 0.25, 0.2))]
            return []

    verifier = ElementVerifier(
        detector=cast(YoloxDetector, TwoPlateDetector()),
        ocr_engine=cast(PlateOcrEngine, FirstOnlyOcr()),
    )
    req = VisionInspectRequest(
        package_id="p-two",
        reported_plate="京AT0001",
        images=[VisionImageInput(media_id="m1", media_type="PHOTO", image_base64=_encode_png(img))],
    )
    resp = verifier.inspect_package(req)
    labels = [a.label for a in resp.media_annotations[0].annotations]
    assert "plate:京AT0001" in labels
    assert "plate:plate" in labels

    class EmptyDetector:
        engine = "yolox"
        ready = True

        def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
            return []

    class LowConfOcr:
        engine = "rapidocr"
        ready = True

        def recognize_plates(self, image_bgr, roi_offset_x, roi_offset_y, full_w, full_h):
            return [OcrCandidate(plate="京AT0001", confidence=0.30, bbox=(0.2, 0.4, 0.2, 0.1))]

    seen_plates: list[object] = []
    low_verifier = ElementVerifier(
        detector=cast(YoloxDetector, EmptyDetector()),
        ocr_engine=cast(PlateOcrEngine, LowConfOcr()),
    )
    orig_extract = low_verifier._extract_vehicle_appearance_hist

    def _spy(image_bgr, vehicle_boxes, plate_candidate):
        seen_plates.append(plate_candidate)
        return orig_extract(image_bgr, vehicle_boxes, plate_candidate)

    monkeypatch.setattr(low_verifier, "_extract_vehicle_appearance_hist", _spy)
    low_resp = low_verifier.inspect_package(req)
    assert seen_plates == [None]
    assert any(d.defect_code == "VISION_VEHICLE_NOT_DETECTED" for d in low_resp.defects)

    class NotReadyDetector:
        engine = "yolox"
        ready = False

        def detect(self, image_bgr: np.ndarray) -> list[DetectionBox]:
            return []

    class NotReadyOcr:
        engine = "rapidocr"
        ready = False

        def recognize_plates(self, image_bgr, roi_offset_x, roi_offset_y, full_w, full_h):
            return []

    deg_verifier = ElementVerifier(
        detector=cast(YoloxDetector, NotReadyDetector()),
        ocr_engine=cast(PlateOcrEngine, NotReadyOcr()),
    )
    deg_resp = deg_verifier.inspect_package(req)
    assert deg_resp.vision_confidence == 50.0
    codes = {d.defect_code for d in deg_resp.defects}
    assert "AI_SERVICE_DEGRADED" in codes
    assert "VISION_PLATE_UNCLEAR" not in codes
    deg_defect = next(d for d in deg_resp.defects if d.defect_code == "AI_SERVICE_DEGRADED")
    assert deg_defect.severity == "RISK"

    cache_dir = tmp_path / "ocr_params"
    cache_dir.mkdir()
    (cache_dir / "PP-OCRv6_det_small.onnx").write_bytes(b"d")
    (cache_dir / "ch_ppocr_mobile_v2.0_cls_mobile.onnx").write_bytes(b"c")
    (cache_dir / "PP-OCRv6_rec_small.onnx").write_bytes(b"r")
    captured: dict[str, object] = {}

    class SpyRapidOCR:
        def __init__(self, params: dict[str, object]) -> None:
            captured["params"] = params

        def __call__(self, image: np.ndarray) -> SimpleNamespace:
            raise RuntimeError("boom")

    import rapidocr

    monkeypatch.setenv("OCR_ENGINE", "rapidocr")
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(cache_dir))
    monkeypatch.setattr(rapidocr, "RapidOCR", SpyRapidOCR)
    ocr = PlateOcrEngine(Settings())
    params = cast(dict[str, object], captured["params"])
    assert "EngineConfig.onnxruntime.enable_mem_pattern" not in params
    assert params["EngineConfig.onnxruntime.inter_op_num_threads"] == 1
    assert ocr.recognize_plates(img, 0, 0, 400, 200) == []


def test_settings_bounds_bomb_guard_middleware_and_runtime_retry(
    monkeypatch, tmp_path: Path
) -> None:
    with pytest.raises(ValidationError):
        Settings(yolox_conf_threshold=1.5)
    with pytest.raises(ValidationError):
        Settings(yolox_nms_threshold=-0.1)

    assert inspect.iscoroutinefunction(health)

    buf = io.BytesIO()
    Image.new("RGB", (32, 32), (100, 120, 140)).save(buf, format="PNG")
    b64_png = base64.b64encode(buf.getvalue()).decode("ascii")

    imdecode_called = False

    def _forbid_imdecode(*_args, **_kwargs):
        nonlocal imdecode_called
        imdecode_called = True
        return None

    monkeypatch.setattr(cv2, "imdecode", _forbid_imdecode)
    with pytest.raises(ClientImageInputError):
        decode_base64_image(b64_png, max_image_pixels=500)
    assert imdecode_called is False

    monkeypatch.setenv("DETECTOR_ENGINE", "mock")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    monkeypatch.setenv("MAX_IMAGE_PIXELS", "500")
    client = TestClient(app)
    resp = client.post(
        "/internal/v1/vision/inspect",
        json={
            "package_id": "bomb-1",
            "images": [{"media_id": "m1", "media_type": "PHOTO", "image_base64": b64_png}],
        },
    )
    assert resp.status_code == 422

    bad_b64_resp = client.post(
        "/internal/v1/vision/inspect",
        json={
            "package_id": "bad-b64",
            "images": [{"media_id": "m1", "media_type": "PHOTO", "image_base64": "not!base64$$"}],
        },
    )
    assert bad_b64_resp.status_code == 422

    def _raise_internal(*_args, **_kwargs):
        raise RuntimeError("unexpected internal failure")

    monkeypatch.setattr(ElementVerifier, "inspect_package", _raise_internal)
    err_resp = client.post(
        "/internal/v1/vision/inspect",
        json={
            "package_id": "err-500",
            "images": [{"media_id": "m1", "media_type": "PHOTO", "image_base64": b64_png}],
        },
    )
    assert err_resp.status_code == 500

    monkeypatch.setenv("INTERNAL_TOKEN", "s3cr3t-token")
    assert client.get("/internal/v1/health").status_code == 200
    opinion_body = {
        "package_id": "auth-1",
        "vision_confidence": 80.0,
        "ai_degraded": False,
        "defects": [],
        "clauses": [],
    }
    assert client.post("/internal/v1/opinion/generate", json=opinion_body).status_code == 401
    assert (
        client.post(
            "/internal/v1/opinion/generate",
            json=opinion_body,
            headers={"X-Internal-Token": "wrong"},
        ).status_code
        == 401
    )
    assert (
        client.post(
            "/internal/v1/opinion/generate",
            json=opinion_body,
            headers={"X-Internal-Token": "s3cr3t-token"},
        ).status_code
        == 200
    )
    monkeypatch.delenv("INTERNAL_TOKEN", raising=False)

    custom_onnx = tmp_path / "custom_plate_yolox_s.onnx"
    custom_onnx.write_bytes(b"fake-onnx")
    monkeypatch.setenv("YOLOX_MODEL_PATH", str(custom_onnx))
    h_resp = client.get("/internal/v1/health")
    assert h_resp.status_code == 200
    assert h_resp.json()["detector_variant"] == "custom_plate_yolox_s"
    monkeypatch.delenv("YOLOX_MODEL_PATH", raising=False)

    from fastapi import FastAPI

    tiny_app = FastAPI()
    tiny_app.add_middleware(BodySizeLimitMiddleware, max_bytes=32)

    @tiny_app.post("/echo")
    def _echo(payload: dict[str, object]):
        return payload

    tiny_client = TestClient(tiny_app)
    big = tiny_client.post("/echo", json={"data": "x" * 100})
    assert big.status_code == 422
    assert "detail" in big.json()

    def _gen_chunks():
        yield b'{"data":"'
        yield b"y" * 50
        yield b'"}'

    big_chunked = tiny_client.post(
        "/echo",
        content=_gen_chunks(),
        headers={"Content-Type": "application/json"},
    )
    assert big_chunked.status_code == 422
    assert "detail" in big_chunked.json()

    cache_retry = tmp_path / "retry_cache"
    cache_retry.mkdir()
    monkeypatch.setenv("DETECTOR_ENGINE", "yolox")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(cache_retry))
    det1, _ = _get_runtime(Settings())
    assert det1.ready is False
    det2, _ = _get_runtime(Settings())
    assert det2 is not det1


def test_warmup_script_validation_cleanup_and_dummy_image(monkeypatch, tmp_path: Path) -> None:
    module = _load_module("warmup_ai_models_reg", REPO_ROOT / "scripts" / "warmup-ai-models.py")

    with pytest.raises(ValueError):
        module.warmup_yolox(tmp_path / "c1", "yolox_tiny", custom_url="file:///etc/passwd")
    with pytest.raises(ValueError):
        module.warmup_yolox(tmp_path / "c1", "yolox_tiny", custom_url="ftp://example.com/a.onnx")

    custom = tmp_path / "my_custom.onnx"
    custom.write_bytes(b"custom-model")
    assert module.warmup_yolox(tmp_path / "c2", "yolox_tiny", custom_model_path=str(custom)) == (
        custom.resolve()
    )

    def _fail_urlopen(url: str, timeout: int = 120):
        assert timeout == 120
        raise OSError("network disabled")

    monkeypatch.setattr(module.urllib.request, "urlopen", _fail_urlopen)
    c3 = tmp_path / "c3"
    with pytest.raises(OSError):
        module.warmup_yolox(
            c3,
            "yolox_tiny",
            custom_url="https://example.com/yolox_tiny.onnx",
            custom_model_path="",
        )
    assert not (c3 / "yolox_tiny.onnx.part").exists()

    captured: dict[str, np.ndarray] = {}

    class CaptureOcr:
        def __init__(self, params: dict[str, object]) -> None:
            self.params = params

        def __call__(self, image: np.ndarray) -> str:
            captured["img"] = image
            return "ok"

    module.warmup_rapidocr(tmp_path / "c4", ocr_factory=CaptureOcr)
    img = captured["img"]
    assert img.shape == (64, 160, 3)
    assert int(img.min()) < 30
    assert int(img.max()) == 255

    import rapidocr

    class IncompleteRealOcr:
        def __init__(self, params: dict[str, object]) -> None:
            self.root = Path(str(params["Global.model_root_dir"]))
            self.loaded: list[str] = []

        def __call__(self, image: np.ndarray, **_kwargs) -> str:
            return "ok"

        def _load_det_model(self) -> None:
            (self.root / "PP-OCRv6_det_small.onnx").write_bytes(b"det")
            self.loaded.append("det")

        def _load_cls_model(self) -> None:
            self.loaded.append("cls")

        def _load_rec_model(self) -> None:
            self.loaded.append("rec")

    monkeypatch.setattr(rapidocr, "RapidOCR", IncompleteRealOcr)
    with pytest.raises(RuntimeError, match="cls, rec"):
        module.warmup_rapidocr(tmp_path / "c5")


def test_stage6_rect_common_and_chain_infer_guards() -> None:
    stage6_dir = REPO_ROOT / "experiments" / "stage6-method-f"
    rect_common = _load_module("stage6_rect_common", stage6_dir / "rect_common.py")

    diamond = np.array([[50, 0], [100, 50], [50, 100], [0, 50]], dtype=np.float32)
    ordered = rect_common.order_points(diamond)
    assert ordered.shape == (4, 2)
    assert len({(float(p[0]), float(p[1])) for p in ordered}) == 4
    assert rect_common.quad_is_clockwise_convex(ordered) is True

    rect = np.array([[10, 20], [110, 20], [110, 60], [10, 60]], dtype=np.float32)
    for perm in [[0, 1, 2, 3], [2, 0, 3, 1], [3, 2, 1, 0], [1, 3, 0, 2]]:
        out = rect_common.order_points(rect[perm])
        assert np.allclose(out, rect)

    ccpd_verts = [(110, 60), (10, 60), (10, 20), (110, 20)]
    assert np.allclose(rect_common.ccpd_vertices_to_tl_tr_br_bl(ccpd_verts), rect)

    cw_norm = np.array([[0.1, 0.2], [0.9, 0.2], [0.9, 0.8], [0.1, 0.8]], dtype=np.float32)
    ccw_norm = cw_norm[[0, 3, 2, 1]]
    out_of_view = cw_norm + np.array([2.0, 2.0], dtype=np.float32)
    corner_far = np.array([[-0.8, 0.2], [0.9, 0.2], [0.9, 0.8], [0.1, 0.8]], dtype=np.float32)
    tiny_area = np.array([[0.45, 0.45], [0.55, 0.45], [0.55, 0.55], [0.45, 0.55]], dtype=np.float32)

    assert rect_common.gate_ok(cw_norm, 200, 80) is True
    assert rect_common.gate_ok(ccw_norm, 200, 80) is False
    assert rect_common.gate_ok(out_of_view, 200, 80) is False
    assert rect_common.gate_ok(corner_far, 200, 80) is False
    assert rect_common.gate_ok(tiny_area, 200, 80) is False
    assert rect_common.gate_ok(cw_norm, 0, 80) is False
    assert rect_common.gate_ok(cw_norm, 200, -5) is False
    assert rect_common.gate_ok(np.full((4, 2), np.nan), 200, 80) is False

    orig_sys_path = list(sys.path)
    try:
        chain_mod = _load_module("stage6_plate_chain_infer", stage6_dir / "plate_chain_infer.py")
    finally:
        sys.path[:] = orig_sys_path

    inst = object.__new__(chain_mod.PlateChainRecognizer)

    class FailingSess:
        def run(self, *_args, **_kwargs):
            raise RuntimeError("ort crash")

    class StubRec:
        def predict(self, img: np.ndarray):
            assert img.ndim == 3 and img.shape[2] == 3
            return "京AT0001", 0.91

    inst.rect_sess = FailingSess()
    inst.rect_name = "input"
    inst.rec = StubRec()

    assert inst.predict(cast(np.ndarray, None)) == ("", 0.0, False)
    assert inst.predict(np.zeros((0, 0, 3), dtype=np.uint8)) == ("", 0.0, False)
    gray_2d = np.full((40, 120), 128, dtype=np.uint8)
    assert inst.predict(gray_2d) == ("京AT0001", 0.91, False)


def test_docs_toggle_warmup_sha256_and_exif_utils(monkeypatch, tmp_path: Path) -> None:
    import hashlib

    default_client = TestClient(create_app(Settings(enable_docs=False)))
    assert default_client.get("/docs").status_code == 404
    assert default_client.get("/redoc").status_code == 404
    assert default_client.get("/openapi.json").status_code == 404

    monkeypatch.setenv("AI_ENABLE_DOCS", "true")
    enabled_client = TestClient(create_app())
    assert enabled_client.get("/docs").status_code == 200
    assert enabled_client.get("/openapi.json").status_code == 200
    monkeypatch.delenv("AI_ENABLE_DOCS", raising=False)

    assert not hasattr(Settings(), "resolve_yolox_model_url")

    module = _load_module("warmup_ai_models_sha", REPO_ROOT / "scripts" / "warmup-ai-models.py")
    payload = b"verified-yolox-model-bytes"
    expected_digest = hashlib.sha256(payload).hexdigest()

    with pytest.raises(ValueError, match="SHA-256"):
        module.warmup_yolox(tmp_path / "bad_hex", "yolox_tiny", expected_sha256="not-a-sha")

    class _FakeResponse(io.BytesIO):
        def __enter__(self):
            return self

        def __exit__(self, exc_type, exc, tb):
            self.close()

    monkeypatch.setattr(
        module.urllib.request,
        "urlopen",
        lambda url, timeout=120: _FakeResponse(payload),
    )

    mismatch_dir = tmp_path / "mismatch"
    with pytest.raises(RuntimeError, match="SHA-256 mismatch"):
        module.warmup_yolox(
            mismatch_dir,
            "yolox_tiny",
            custom_url="https://example.com/model.onnx",
            custom_model_path="",
            expected_sha256="0" * 64,
        )
    assert not (mismatch_dir / "yolox_tiny.onnx").exists()
    assert not (mismatch_dir / "yolox_tiny.onnx.part").exists()

    ok_dir = tmp_path / "ok_sha"
    out_file = module.warmup_yolox(
        ok_dir,
        "yolox_tiny",
        custom_url="https://example.com/model.onnx",
        custom_model_path="",
        expected_sha256=expected_digest.upper(),
    )
    assert out_file.read_bytes() == payload

    with pytest.raises(RuntimeError, match="SHA-256 mismatch"):
        module.warmup_yolox(ok_dir, "yolox_tiny", expected_sha256="f" * 64)

    default_mismatch_dir = tmp_path / "default_mismatch"
    with pytest.raises(RuntimeError, match="SHA-256 mismatch"):
        module.warmup_yolox(default_mismatch_dir, "yolox_tiny", custom_model_path="")
    assert not (default_mismatch_dir / "yolox_tiny.onnx").exists()

    exif_mod = _load_module(
        "zhengshen_exif_utils_test",
        REPO_ROOT / "scripts" / "demo" / "exif_utils.py",
    )
    assert exif_mod.decimal_to_dms_rational(39.99999999) == ((40, 1), (0, 1), (0, 10000))
    assert exif_mod.decimal_to_dms_rational(-116.5) == ((116, 1), (30, 1), (0, 10000))
