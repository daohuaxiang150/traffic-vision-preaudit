from __future__ import annotations

import importlib.util
import os
from pathlib import Path

import numpy as np
from fastapi.testclient import TestClient

from app.compliance_guard import (
    STANDARD_DISCLAIMER,
    contains_forbidden_expression,
    inspect_and_guard,
)
from app.config import DEFAULT_MODEL_CACHE_DIR, REPO_ROOT, Settings
from app.main import app


def test_health_mock_mode_ready(monkeypatch) -> None:
    monkeypatch.setenv("DETECTOR_ENGINE", "mock")
    monkeypatch.setenv("OCR_ENGINE", "mock")
    client = TestClient(app)
    resp = client.get("/internal/v1/health")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "ok"
    assert body["detector_engine"] == "mock"
    assert body["detector_ready"] is True
    assert body["ocr_engine"] == "mock"
    assert body["ocr_ready"] is True
    assert body["opinion_engine"] == "rule_template"


def test_health_missing_models_reports_degraded_without_crash(monkeypatch, tmp_path: Path) -> None:
    monkeypatch.setenv("DETECTOR_ENGINE", "yolox")
    monkeypatch.setenv("OCR_ENGINE", "rapidocr")
    monkeypatch.setenv("AI_MODEL_CACHE_DIR", str(tmp_path / "empty_cache"))
    client = TestClient(app)
    resp = client.get("/internal/v1/health")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "degraded"
    assert body["detector_ready"] is False
    assert body["ocr_ready"] is False


def test_model_cache_anchor_is_independent_of_cwd(monkeypatch, tmp_path: Path) -> None:
    monkeypatch.delenv("AI_MODEL_CACHE_DIR", raising=False)
    original_cwd = Path.cwd()
    try:
        os.chdir(tmp_path)
        settings = Settings()
        assert settings.resolve_model_cache_dir() == DEFAULT_MODEL_CACHE_DIR.resolve()
    finally:
        os.chdir(original_cwd)


def test_compliance_guard_allows_valid_terms_and_blocks_forbidden() -> None:
    valid = "经预审核查，瑕疵扣分值 12 分，瑕疵扣分项为画面模糊，建议审核民警重点复核。"
    safe, triggered = inspect_and_guard(valid)
    assert triggered is False
    assert "瑕疵扣分值 12 分" in safe
    assert safe.endswith(STANDARD_DISCLAIMER)

    safe_again, triggered_again = inspect_and_guard(safe)
    assert triggered_again is False
    assert safe_again == safe

    for sample in [
        "系统认定违法成立并直接处理。",
        "拟作出行政处罚决定，罚款200元。",
        "建议驾驶证记3分并生成罚单。",
        f"确认违停。{STANDARD_DISCLAIMER}",
    ]:
        guarded, blocked = inspect_and_guard(sample)
        assert blocked is True
        assert guarded.endswith(STANDARD_DISCLAIMER)
        assert contains_forbidden_expression(guarded) is False


def test_warmup_script_uses_str_model_root_dir_and_triggers_dummy_inference(tmp_path: Path) -> None:
    script_path = REPO_ROOT / "scripts" / "warmup-ai-models.py"
    spec = importlib.util.spec_from_file_location("warmup_ai_models", script_path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)

    assert module.resolve_cache_dir("") == (REPO_ROOT / "ai-service" / ".model_cache").resolve()

    captured: dict[str, object] = {}

    class FakeRapidOCR:
        def __init__(self, params: dict[str, object]) -> None:
            captured["params"] = params

        def __call__(self, image: np.ndarray) -> str:
            captured["image_shape"] = image.shape
            return "ok"

    result = module.warmup_rapidocr(tmp_path / "cache", ocr_factory=FakeRapidOCR)
    assert result == "ok"
    params = captured["params"]
    assert isinstance(params, dict)
    assert isinstance(params["Global.model_root_dir"], str)
    assert captured["image_shape"] == (64, 160, 3)
