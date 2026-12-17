from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, Field

AnnotationCategory = Literal["VEHICLE", "PLATE", "REFERENCE", "SCREEN"]
DefectSeverity = Literal["HARD", "SOFT", "RISK"]
DefectSource = Literal["RULE_ENGINE", "VISION_AI", "METADATA"]
VisionDefectCode = Literal[
    "VISION_IMAGE_BLUR",
    "VISION_OVEREXPOSED",
    "VISION_UNDEREXPOSED",
    "VISION_BACKLIGHT",
    "VISION_OCCLUSION_RISK",
    "VISION_SUSPECTED_RESHOOT",
    "VISION_PLATE_MISMATCH",
    "VISION_PLATE_UNCLEAR",
    "VISION_VEHICLE_NOT_DETECTED",
    "VISION_VEHICLE_INCONSISTENT",
    "VISION_REFERENCE_MISSING",
    "AI_SERVICE_DEGRADED",
]


class HealthResponse(BaseModel):
    status: Literal["ok", "degraded"]
    detector_engine: Literal["yolox", "mock"]
    detector_ready: bool
    detector_variant: str
    ocr_engine: Literal["rapidocr", "mock"]
    ocr_ready: bool
    opinion_engine: Literal["rule_template"] = "rule_template"


class VisionImageInput(BaseModel):
    media_id: str
    media_type: Literal["PHOTO", "VIDEO"]
    keyframe_index: int | None = Field(default=None, ge=0)
    image_base64: str


class VisionInspectRequest(BaseModel):
    package_id: str
    reported_plate: str | None = None
    images: list[VisionImageInput] = Field(..., min_length=1, max_length=15)


class VisionSubScores(BaseModel):
    blur: float = Field(..., ge=0.0, le=100.0)
    exposure: float = Field(..., ge=0.0, le=100.0)
    detection: float = Field(..., ge=0.0, le=100.0)
    plate_ocr: float = Field(..., ge=0.0, le=100.0)
    authenticity: float = Field(..., ge=0.0, le=100.0)


class VisionAnnotation(BaseModel):
    x: float = Field(..., ge=0.0, le=1.0)
    y: float = Field(..., ge=0.0, le=1.0)
    w: float = Field(..., ge=0.0, le=1.0)
    h: float = Field(..., ge=0.0, le=1.0)
    label: str
    category: AnnotationCategory
    confidence: float = Field(..., ge=0.0, le=1.0)


class MediaAnnotationGroup(BaseModel):
    media_id: str
    keyframe_index: int | None = None
    annotations: list[VisionAnnotation]


class DefectBbox(BaseModel):
    x: float = Field(..., ge=0.0, le=1.0)
    y: float = Field(..., ge=0.0, le=1.0)
    w: float = Field(..., ge=0.0, le=1.0)
    h: float = Field(..., ge=0.0, le=1.0)
    label: str
    keyframe_index: int | None = None


class VisionDefectOutput(BaseModel):
    media_id: str | None = None
    keyframe_index: int | None = None
    defect_code: VisionDefectCode
    defect_name: str
    severity: DefectSeverity
    detail_message: str
    confidence: float = Field(..., ge=0.0, le=1.0)
    bbox: DefectBbox | None = None


class VisionInspectResponse(BaseModel):
    vision_confidence: float = Field(..., ge=0.0, le=100.0)
    sub_scores: VisionSubScores
    detected_plate: str | None = None
    plate_confidence: float = Field(..., ge=0.0, le=1.0)
    plate_matched: bool
    vehicle_detected: bool
    vehicle_count: int = Field(..., ge=0)
    vehicle_consistency_score: float = Field(..., ge=0.0, le=1.0)
    reference_visible: bool
    suspected_reshoot: bool
    detector_engine_used: str
    ocr_engine_used: str
    media_annotations: list[MediaAnnotationGroup]
    defects: list[VisionDefectOutput]


class OpinionDefectInput(BaseModel):
    defect_code: str
    defect_name: str
    severity: DefectSeverity
    source: DefectSource
    detail_message: str


class OpinionClauseInput(BaseModel):
    clause_code: str
    regulation_name: str
    article_no: str
    clause_text: str
    defect_code_ref: str | None = None
    template_phrase: str


class OpinionGenerateRequest(BaseModel):
    package_id: str
    reported_plate: str | None = None
    detected_plate: str | None = None
    vision_confidence: float = Field(..., ge=0.0, le=100.0)
    ai_degraded: bool
    defects: list[OpinionDefectInput]
    clauses: list[OpinionClauseInput]


class CitedClause(BaseModel):
    clause_code: str
    regulation_name: str
    article_no: str


class OpinionGenerateResponse(BaseModel):
    summary_text: str
    reasoning_markdown: str
    cited_clauses: list[CitedClause]
    generation_mode: Literal["RULE_TEMPLATE"] = "RULE_TEMPLATE"
    guard_triggered: bool
