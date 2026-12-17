from __future__ import annotations

import hmac
import json
import logging
import threading
from pathlib import Path
from typing import Any

from fastapi import FastAPI, HTTPException

from app.config import Settings, get_settings
from app.element_verifier import (
    ClientImageInputError,
    ElementVerifier,
    PlateOcrEngine,
    check_rapidocr_models_ready,
)
from app.opinion_generator import generate_rule_template_opinion
from app.plate_chain import PlateChainEngine
from app.schemas import (
    HealthResponse,
    OpinionGenerateRequest,
    OpinionGenerateResponse,
    VisionInspectRequest,
    VisionInspectResponse,
)
from app.yolox_detector import YoloxDetector

logger = logging.getLogger(__name__)

MAX_TOTAL_PAYLOAD_BYTES = 20 * 1024 * 1024
MAX_RAW_REQUEST_BYTES = int(MAX_TOTAL_PAYLOAD_BYTES * 1.45)


async def _send_json_error(send: Any, status_code: int, detail: str) -> None:
    body = json.dumps({"detail": detail}, ensure_ascii=False).encode("utf-8")
    await send(
        {
            "type": "http.response.start",
            "status": status_code,
            "headers": [
                (b"content-type", b"application/json"),
                (b"content-length", str(len(body)).encode("ascii")),
            ],
        }
    )
    await send({"type": "http.response.body", "body": body, "more_body": False})


class BodySizeLimitMiddleware:
    def __init__(self, asgi_app: Any, max_bytes: int = MAX_RAW_REQUEST_BYTES) -> None:
        self.app = asgi_app
        self.max_bytes = max_bytes

    async def __call__(self, scope: dict[str, Any], receive: Any, send: Any) -> None:
        if scope.get("type") != "http":
            await self.app(scope, receive, send)
            return

        for key, value in scope.get("headers", ()):
            if key.lower() == b"content-length":
                try:
                    content_length = int(value.decode("ascii").strip())
                except (UnicodeDecodeError, ValueError):
                    break
                if content_length > self.max_bytes:
                    await _send_json_error(send, 422, "Total image payload exceeds 20MB limit")
                    return
                break

        method = str(scope.get("method", "GET")).upper()
        if method not in {"POST", "PUT", "PATCH"}:
            await self.app(scope, receive, send)
            return

        chunks: list[bytes] = []
        total = 0
        while True:
            message = await receive()
            msg_type = message.get("type")
            if msg_type == "http.disconnect":
                return
            if msg_type != "http.request":
                continue
            chunk = message.get("body", b"")
            if chunk:
                total += len(chunk)
                if total > self.max_bytes:
                    await _send_json_error(send, 422, "Total image payload exceeds 20MB limit")
                    return
                chunks.append(chunk)
            if not message.get("more_body", False):
                break

        payload: bytes | None = chunks[0] if len(chunks) == 1 else b"".join(chunks)
        chunks.clear()

        async def replay_receive() -> dict[str, Any]:
            nonlocal payload
            if payload is not None:
                body = payload
                payload = None
                return {"type": "http.request", "body": body, "more_body": False}
            return await receive()

        await self.app(scope, replay_receive, send)


class InternalTokenMiddleware:
    def __init__(self, asgi_app: Any) -> None:
        self.app = asgi_app

    async def __call__(self, scope: dict[str, Any], receive: Any, send: Any) -> None:
        if scope.get("type") != "http" or scope.get("path") == "/internal/v1/health":
            await self.app(scope, receive, send)
            return

        expected = get_settings().internal_token
        if not expected:
            await self.app(scope, receive, send)
            return

        provided = ""
        for key, value in scope.get("headers", ()):
            if key.lower() == b"x-internal-token":
                provided = value.decode("latin-1")
                break

        if not hmac.compare_digest(provided, expected):
            await _send_json_error(send, 401, "Unauthorized internal request")
            return

        await self.app(scope, receive, send)


_runtime_lock = threading.Lock()
_cached_detector_key: tuple[object, ...] | None = None
_cached_detector: YoloxDetector | None = None
_cached_ocr_key: tuple[object, ...] | None = None
_cached_ocr: PlateOcrEngine | None = None
_cached_plate_chain_key: tuple[object, ...] | None = None
_cached_plate_chain: PlateChainEngine | None = None
_vision_semaphore_limit: int | None = None
_vision_semaphore: threading.BoundedSemaphore | None = None


def _detector_signature(settings: Settings) -> tuple[object, ...]:
    return (
        settings.detector_engine,
        settings.yolox_model_variant,
        str(settings.resolve_yolox_model_path()),
        settings.yolox_decoded_output,
        settings.yolox_class_map,
        settings.yolox_conf_threshold,
        settings.yolox_nms_threshold,
        settings.effective_intra_op_threads(),
    )


def _ocr_signature(settings: Settings) -> tuple[object, ...]:
    return (
        settings.ocr_engine,
        str(settings.resolve_model_cache_dir()),
        settings.effective_intra_op_threads(),
    )


def _plate_chain_signature(settings: Settings) -> tuple[object, ...]:
    return (
        settings.plate_chain_enabled,
        settings.ocr_engine,
        str(settings.resolve_plate_rectify_model_path()),
        str(settings.resolve_plate_rec_model_path()),
        str(settings.resolve_plate_rec_config_path()),
        settings.effective_plate_chain_threads(),
    )


def _get_runtime(settings: Settings) -> tuple[YoloxDetector, PlateOcrEngine]:
    global _cached_detector_key, _cached_detector, _cached_ocr_key, _cached_ocr
    det_sig = _detector_signature(settings)
    ocr_sig = _ocr_signature(settings)
    with _runtime_lock:
        if (
            _cached_detector_key == det_sig
            and _cached_detector is not None
            and _cached_detector.ready
        ):
            detector = _cached_detector
        else:
            detector = YoloxDetector(settings)
            if detector.ready:
                _cached_detector_key = det_sig
                _cached_detector = detector
            else:
                _cached_detector_key = None
                _cached_detector = None

        if _cached_ocr_key == ocr_sig and _cached_ocr is not None and _cached_ocr.ready:
            ocr = _cached_ocr
        else:
            ocr = PlateOcrEngine(settings)
            if ocr.ready:
                _cached_ocr_key = ocr_sig
                _cached_ocr = ocr
            else:
                _cached_ocr_key = None
                _cached_ocr = None

        return detector, ocr


def _get_plate_chain(settings: Settings) -> PlateChainEngine:
    global _cached_plate_chain_key, _cached_plate_chain
    chain_sig = _plate_chain_signature(settings)
    with _runtime_lock:
        if (
            _cached_plate_chain_key == chain_sig
            and _cached_plate_chain is not None
            and (_cached_plate_chain.ready or not _cached_plate_chain.enabled)
        ):
            return _cached_plate_chain
        chain = PlateChainEngine(settings)
        if chain.ready or not chain.enabled:
            _cached_plate_chain_key = chain_sig
            _cached_plate_chain = chain
        else:
            _cached_plate_chain_key = None
            _cached_plate_chain = None
        return chain


def _get_vision_semaphore(settings: Settings) -> threading.BoundedSemaphore:
    global _vision_semaphore_limit, _vision_semaphore
    limit = settings.max_concurrent_vision
    with _runtime_lock:
        if _vision_semaphore is None or _vision_semaphore_limit != limit:
            _vision_semaphore = threading.BoundedSemaphore(limit)
            _vision_semaphore_limit = limit
        return _vision_semaphore


def _check_detector_ready(settings: Settings) -> bool:
    if settings.detector_engine == "mock":
        return True
    model_path = settings.resolve_yolox_model_path()
    return model_path.is_file() and model_path.stat().st_size > 0


def _resolve_detector_variant(settings: Settings) -> str:
    if settings.yolox_model_path.strip():
        custom_path = settings.resolve_yolox_model_path()
        if custom_path.is_file() and custom_path.stat().st_size > 0:
            return custom_path.stem
    return settings.yolox_model_variant


def _check_ocr_ready(settings: Settings) -> bool:
    if settings.ocr_engine == "mock":
        return True
    cache_dir: Path = settings.resolve_model_cache_dir()
    return check_rapidocr_models_ready(cache_dir)


async def health() -> HealthResponse:
    settings = get_settings()
    detector_ready = _check_detector_ready(settings)
    ocr_ready = _check_ocr_ready(settings)
    status = "ok" if (detector_ready and ocr_ready) else "degraded"
    return HealthResponse(
        status=status,
        detector_engine=settings.detector_engine,
        detector_ready=detector_ready,
        detector_variant=_resolve_detector_variant(settings),
        ocr_engine=settings.ocr_engine,
        ocr_ready=ocr_ready,
        opinion_engine="rule_template",
    )


def inspect_vision(request: VisionInspectRequest) -> VisionInspectResponse:
    total_b64_chars = 0
    for img in request.images:
        if not img.image_base64.isascii():
            raise HTTPException(status_code=422, detail="Invalid base64 image payload")
        total_b64_chars += len(img.image_base64)
    if total_b64_chars > MAX_RAW_REQUEST_BYTES:
        raise HTTPException(status_code=422, detail="Total image payload exceeds 20MB limit")

    settings = get_settings()
    detector, ocr_engine = _get_runtime(settings)
    plate_chain = _get_plate_chain(settings)
    verifier = ElementVerifier(
        detector=detector,
        ocr_engine=ocr_engine,
        max_image_pixels=settings.max_image_pixels,
        max_total_decoded_bytes=MAX_TOTAL_PAYLOAD_BYTES,
        plate_chain=plate_chain,
    )
    semaphore = _get_vision_semaphore(settings)
    try:
        with semaphore:
            return verifier.inspect_package(request)
    except ClientImageInputError as ex:
        raise HTTPException(status_code=422, detail=str(ex)) from ex
    except Exception as ex:
        logger.exception("Unexpected error during vision inspection")
        raise HTTPException(status_code=500, detail="Internal vision inspection error") from ex


def generate_opinion(request: OpinionGenerateRequest) -> OpinionGenerateResponse:
    return generate_rule_template_opinion(request)


def create_app(settings: Settings | None = None) -> FastAPI:
    resolved = settings if settings is not None else get_settings()
    docs_url = "/docs" if resolved.enable_docs else None
    redoc_url = "/redoc" if resolved.enable_docs else None
    openapi_url = "/openapi.json" if resolved.enable_docs else None
    instance = FastAPI(
        title="Zhengshen AI Service",
        version="1.2.1",
        docs_url=docs_url,
        redoc_url=redoc_url,
        openapi_url=openapi_url,
    )
    instance.add_middleware(BodySizeLimitMiddleware, max_bytes=MAX_RAW_REQUEST_BYTES)
    instance.add_middleware(InternalTokenMiddleware)
    instance.add_api_route(
        "/internal/v1/health",
        health,
        methods=["GET"],
        response_model=HealthResponse,
    )
    instance.add_api_route(
        "/internal/v1/vision/inspect",
        inspect_vision,
        methods=["POST"],
        response_model=VisionInspectResponse,
    )
    instance.add_api_route(
        "/internal/v1/opinion/generate",
        generate_opinion,
        methods=["POST"],
        response_model=OpinionGenerateResponse,
    )
    return instance


app = create_app()
