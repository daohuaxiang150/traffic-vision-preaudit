package com.zhengshen.orchestrator.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.zhengshen.common.enums.PackageStatus;

import java.time.LocalDateTime;
import java.util.List;

public final class OrchestratorDtos {

    private OrchestratorDtos() {
    }

    public record OrchestratorHealthResponse(
            String backendStatus,
            String databaseStatus,
            String redisStatus,
            String aiServiceStatus,
            String detectorEngine,
            boolean detectorReady,
            String ocrEngine,
            boolean ocrReady,
            int queuedCount,
            int failedCount
    ) {
    }

    public record OrchestratorRerunResponse(
            Long packageId,
            String packageNo,
            PackageStatus previousStatus,
            PackageStatus status,
            String executionMode,
            LocalDateTime triggeredAt
    ) {
    }

    public record AiHealthResponse(
            @JsonProperty("status") String status,
            @JsonProperty("detector_engine") String detectorEngine,
            @JsonProperty("detector_ready") boolean detectorReady,
            @JsonProperty("detector_variant") String detectorVariant,
            @JsonProperty("ocr_engine") String ocrEngine,
            @JsonProperty("ocr_ready") boolean ocrReady,
            @JsonProperty("opinion_engine") String opinionEngine
    ) {
    }

    public record AiVisionImageInput(
            @JsonProperty("media_id") String mediaId,
            @JsonProperty("media_type") String mediaType,
            @JsonProperty("keyframe_index") Integer keyframeIndex,
            @JsonProperty("image_base64") String imageBase64
    ) {
    }

    public record AiVisionInspectRequest(
            @JsonProperty("package_id") String packageId,
            @JsonProperty("reported_plate") String reportedPlate,
            @JsonProperty("images") List<AiVisionImageInput> images
    ) {
    }

    public record AiVisionSubScores(
            @JsonProperty("blur") double blur,
            @JsonProperty("exposure") double exposure,
            @JsonProperty("detection") double detection,
            @JsonProperty("plate_ocr") double plateOcr,
            @JsonProperty("authenticity") double authenticity
    ) {
    }

    public record AiVisionAnnotation(
            @JsonProperty("x") double x,
            @JsonProperty("y") double y,
            @JsonProperty("w") double w,
            @JsonProperty("h") double h,
            @JsonProperty("label") String label,
            @JsonProperty("category") String category,
            @JsonProperty("confidence") double confidence
    ) {
    }

    public record AiMediaAnnotationGroup(
            @JsonProperty("media_id") String mediaId,
            @JsonProperty("keyframe_index") Integer keyframeIndex,
            @JsonProperty("annotations") List<AiVisionAnnotation> annotations
    ) {
    }

    public record AiDefectBbox(
            @JsonProperty("x") double x,
            @JsonProperty("y") double y,
            @JsonProperty("w") double w,
            @JsonProperty("h") double h,
            @JsonProperty("label") String label,
            @JsonProperty("keyframe_index") Integer keyframeIndex
    ) {
    }

    public record AiVisionDefectOutput(
            @JsonProperty("media_id") String mediaId,
            @JsonProperty("keyframe_index") Integer keyframeIndex,
            @JsonProperty("defect_code") String defectCode,
            @JsonProperty("defect_name") String defectName,
            @JsonProperty("severity") String severity,
            @JsonProperty("detail_message") String detailMessage,
            @JsonProperty("confidence") double confidence,
            @JsonProperty("bbox") AiDefectBbox bbox
    ) {
    }

    public record AiVisionInspectResponse(
            @JsonProperty("vision_confidence") double visionConfidence,
            @JsonProperty("sub_scores") AiVisionSubScores subScores,
            @JsonProperty("detected_plate") String detectedPlate,
            @JsonProperty("plate_confidence") double plateConfidence,
            @JsonProperty("plate_matched") boolean plateMatched,
            @JsonProperty("vehicle_detected") boolean vehicleDetected,
            @JsonProperty("vehicle_count") int vehicleCount,
            @JsonProperty("vehicle_consistency_score") double vehicleConsistencyScore,
            @JsonProperty("reference_visible") boolean referenceVisible,
            @JsonProperty("suspected_reshoot") boolean suspectedReshoot,
            @JsonProperty("detector_engine_used") String detectorEngineUsed,
            @JsonProperty("ocr_engine_used") String ocrEngineUsed,
            @JsonProperty("media_annotations") List<AiMediaAnnotationGroup> mediaAnnotations,
            @JsonProperty("defects") List<AiVisionDefectOutput> defects
    ) {
    }

    public record AiOpinionDefectInput(
            @JsonProperty("defect_code") String defectCode,
            @JsonProperty("defect_name") String defectName,
            @JsonProperty("severity") String severity,
            @JsonProperty("source") String source,
            @JsonProperty("detail_message") String detailMessage
    ) {
    }

    public record AiOpinionClauseInput(
            @JsonProperty("clause_code") String clauseCode,
            @JsonProperty("regulation_name") String regulationName,
            @JsonProperty("article_no") String articleNo,
            @JsonProperty("clause_text") String clauseText,
            @JsonProperty("defect_code_ref") String defectCodeRef,
            @JsonProperty("template_phrase") String templatePhrase
    ) {
    }

    public record AiOpinionGenerateRequest(
            @JsonProperty("package_id") String packageId,
            @JsonProperty("reported_plate") String reportedPlate,
            @JsonProperty("detected_plate") String detectedPlate,
            @JsonProperty("vision_confidence") double visionConfidence,
            @JsonProperty("ai_degraded") boolean aiDegraded,
            @JsonProperty("defects") List<AiOpinionDefectInput> defects,
            @JsonProperty("clauses") List<AiOpinionClauseInput> clauses
    ) {
    }

    public record AiCitedClause(
            @JsonProperty("clause_code") String clauseCode,
            @JsonProperty("regulation_name") String regulationName,
            @JsonProperty("article_no") String articleNo
    ) {
    }

    public record AiOpinionGenerateResponse(
            @JsonProperty("summary_text") String summaryText,
            @JsonProperty("reasoning_markdown") String reasoningMarkdown,
            @JsonProperty("cited_clauses") List<AiCitedClause> citedClauses,
            @JsonProperty("generation_mode") String generationMode,
            @JsonProperty("guard_triggered") Boolean guardTriggered
    ) {
    }
}
