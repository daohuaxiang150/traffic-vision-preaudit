package com.zhengshen.review.dto;

import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.FinalDecision;
import com.zhengshen.common.enums.GenerationMode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.ReviewAction;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.config.JacksonConfig;
import com.zhengshen.evidence.dto.DefectBboxItemDto;
import com.zhengshen.evidence.dto.KeyframeItemDto;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonSerialize;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class ReviewDtos {

    private ReviewDtos() {
    }

    public record VisionAnnotationItemDto(
            double x,
            double y,
            double w,
            double h,
            String label,
            String category,
            double confidence,
            Integer keyframeIndex
    ) {
    }

    public record CitedClauseRefDto(
            String clauseCode,
            String regulationName,
            String articleNo
    ) {
    }

    public record OfficerMediaItem(
            Long id,
            MediaType mediaType,
            String originalFilename,
            String mimeType,
            @JsonSerialize(using = JacksonConfig.NumericLongSerializer.class)
            Long fileSize,
            String sha256Hash,
            Integer width,
            Integer height,
            BigDecimal durationSec,
            LocalDateTime exifCaptureTime,
            BigDecimal exifGpsLng,
            BigDecimal exifGpsLat,
            String cameraModel,
            String accessUrl,
            List<KeyframeItemDto> keyframes,
            List<VisionAnnotationItemDto> visionAnnotations
    ) {
    }

    public record OfficerDefectItem(
            Long id,
            Long mediaId,
            DefectCode defectCode,
            String defectName,
            DefectSeverity severity,
            DefectSource source,
            String ruleBasis,
            String detailMessage,
            DefectBboxItemDto bbox,
            BigDecimal confidence
    ) {
    }

    public record PreauditOpinionItem(
            String summaryText,
            String reasoningMarkdown,
            List<CitedClauseRefDto> citedClauses,
            GenerationMode generationMode,
            boolean guardTriggered,
            String officerRevisedText
    ) {
    }

    public record ReviewSignoffLogItem(
            Long id,
            Long packageId,
            Long officerId,
            String officerName,
            String officerBadgeNo,
            ReviewAction action,
            FinalDecision decision,
            String opinionSnapshot,
            String evidenceHashSnapshot,
            String clientIp,
            LocalDateTime operatedAt
    ) {
    }

    public record OfficerReviewDetail(
            Long packageId,
            String packageNo,
            Long reporterId,
            String reportedPlate,
            String detectedPlate,
            String locationText,
            String districtCode,
            BigDecimal gpsLng,
            BigDecimal gpsLat,
            LocalDateTime captureStartTime,
            LocalDateTime captureEndTime,
            String description,
            PackageStatus status,
            String statusRemark,
            boolean isDuplicate,
            Long duplicateOfId,
            String packageHash,
            BigDecimal completenessScore,
            BigDecimal defectPenalty,
            BigDecimal visionConfidence,
            BigDecimal hotspotScore,
            BigDecimal reviewValueScore,
            QueueTier queueTier,
            SystemSuggestion systemSuggestion,
            boolean aiDegraded,
            Long assignedOfficerId,
            LocalDateTime claimedAt,
            FinalDecision finalDecision,
            Long finalOfficerId,
            LocalDateTime signedAt,
            Integer version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<OfficerMediaItem> mediaList,
            List<OfficerDefectItem> defects,
            PreauditOpinionItem opinion,
            List<ReviewSignoffLogItem> signoffLogs
    ) {
    }

    public record SignoffRequest(
            @NotNull(message = "终审决定不能为空")
            FinalDecision decision,
            @Size(max = 2000, message = "复核修订意见长度不能超过 2000 字")
            String revisedOpinionText,
            @NotNull(message = "乐观锁版本号不能为空")
            @Min(value = 0, message = "乐观锁版本号不能为负数")
            Integer version
    ) {
    }

    public record SignoffResponse(
            Long packageId,
            String packageNo,
            PackageStatus status,
            FinalDecision finalDecision,
            Long finalOfficerId,
            LocalDateTime signedAt,
            Integer version,
            Long logId
    ) {
    }

    public record OfficerPersonalStats(
            int totalSigned,
            int adoptedCount,
            int returnedCount,
            int rejectedCount,
            int reviewingCount,
            int todaySignedCount,
            BigDecimal avgReviewMinutes
    ) {
    }
}
