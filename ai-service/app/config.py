from __future__ import annotations

from pathlib import Path
from typing import Literal

from pydantic import AliasChoices, Field
from pydantic_settings import BaseSettings, SettingsConfigDict

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_MODEL_CACHE_DIR = REPO_ROOT / "ai-service" / ".model_cache"

YOLOX_RELEASE_URLS: dict[str, str] = {
    "yolox_tiny": "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_tiny.onnx",
    "yolox_s": "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_s.onnx",
    "yolox_nano": "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0/yolox_nano.onnx",
}
DEFAULT_YOLOX_URLS = YOLOX_RELEASE_URLS


class Settings(BaseSettings):
    model_config = SettingsConfigDict(extra="ignore")

    ai_service_port: int = 8001
    ai_model_cache_dir: str = ""
    detector_engine: Literal["yolox", "mock"] = "yolox"
    yolox_model_variant: Literal["yolox_tiny", "yolox_s", "yolox_nano"] = "yolox_tiny"
    yolox_model_path: str = ""
    yolox_model_url: str = ""
    yolox_decoded_output: bool = False
    yolox_class_map: str = ""
    yolox_conf_threshold: float = Field(default=0.35, ge=0.0, le=1.0)
    yolox_nms_threshold: float = Field(default=0.45, ge=0.0, le=1.0)
    ocr_engine: Literal["rapidocr", "mock"] = "rapidocr"
    plate_chain_enabled: bool = False
    plate_rectify_model_path: str = ""
    plate_rec_model_path: str = ""
    plate_rec_config_path: str = ""
    plate_chain_intra_op_threads: int = Field(default=1, ge=1, le=4)
    onnx_intra_op_threads: int = 4
    max_image_pixels: int = Field(default=36_000_000, ge=1)
    max_concurrent_vision: int = Field(default=2, ge=1, le=16)
    internal_token: str = Field(
        default="",
        validation_alias=AliasChoices("AI_INTERNAL_TOKEN", "INTERNAL_TOKEN"),
    )
    enable_docs: bool = Field(
        default=False,
        validation_alias=AliasChoices("AI_ENABLE_DOCS", "ENABLE_DOCS"),
    )

    def resolve_model_cache_dir(self) -> Path:
        raw = self.ai_model_cache_dir.strip()
        if not raw:
            return DEFAULT_MODEL_CACHE_DIR.resolve()
        candidate = Path(raw)
        if candidate.is_absolute():
            return candidate.resolve()
        return (REPO_ROOT / candidate).resolve()

    def _resolve_repo_or_cache_path(self, raw_path: str, default_filename: str) -> Path:
        custom = raw_path.strip()
        if custom:
            candidate = Path(custom)
            if candidate.is_absolute():
                return candidate.resolve()
            return (REPO_ROOT / candidate).resolve()
        return self.resolve_model_cache_dir() / default_filename

    def resolve_yolox_model_path(self) -> Path:
        return self._resolve_repo_or_cache_path(
            self.yolox_model_path, f"{self.yolox_model_variant}.onnx"
        )

    def resolve_plate_rectify_model_path(self) -> Path:
        return self._resolve_repo_or_cache_path(
            self.plate_rectify_model_path, "plate_rectify.onnx"
        )

    def resolve_plate_rec_model_path(self) -> Path:
        return self._resolve_repo_or_cache_path(
            self.plate_rec_model_path, "plate_rec.onnx"
        )

    def resolve_plate_rec_config_path(self) -> Path:
        custom = self.plate_rec_config_path.strip()
        if custom:
            candidate = Path(custom)
            if candidate.is_absolute():
                return candidate.resolve()
            return (REPO_ROOT / candidate).resolve()
        return self.resolve_plate_rec_model_path().with_name("plate_rec_config.json")

    def effective_intra_op_threads(self) -> int:
        return max(1, min(4, self.onnx_intra_op_threads))

    def effective_plate_chain_threads(self) -> int:
        return max(
            1,
            min(4, self.plate_chain_intra_op_threads, self.effective_intra_op_threads()),
        )


def get_settings() -> Settings:
    return Settings()
