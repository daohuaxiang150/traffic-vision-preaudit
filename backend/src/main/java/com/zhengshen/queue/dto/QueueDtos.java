package com.zhengshen.queue.dto;

import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.SystemSuggestion;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public final class QueueDtos {

    private QueueDtos() {
    }

    public record QueuePackageItem(
            Long packageId,
            String packageNo,
            String reportedPlate,
            String detectedPlate,
            String locationText,
            String districtCode,
            LocalDateTime captureStartTime,
            LocalDateTime captureEndTime,
            PackageStatus status,
            BigDecimal completenessScore,
            BigDecimal defectPenalty,
            BigDecimal visionConfidence,
            BigDecimal hotspotScore,
            BigDecimal reviewValueScore,
            QueueTier queueTier,
            SystemSuggestion systemSuggestion,
            boolean aiDegraded,
            int hardDefectCount,
            int riskDefectCount,
            int softDefectCount,
            int mediaCount,
            Long assignedOfficerId,
            LocalDateTime claimedAt,
            LocalDateTime createdAt,
            Integer version
    ) {
    }

    public record QueueClaimResponse(
            Long packageId,
            String packageNo,
            PackageStatus status,
            Long assignedOfficerId,
            LocalDateTime claimedAt,
            Integer version
    ) {
    }

    public record QueueReleaseRequest(
            @Size(max = 255, message = "释放原因长度不能超过 255 字")
            String reason
    ) {
    }

    public record QueueReleaseResponse(
            Long packageId,
            String packageNo,
            PackageStatus status,
            Integer version
    ) {
    }
}
