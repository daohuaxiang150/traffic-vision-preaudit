package com.zhengshen.evidence.dto;

import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.config.JacksonConfig;
import tools.jackson.databind.annotation.JsonSerialize;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class CitizenPackageDtos {

    private CitizenPackageDtos() {
    }

    public record CitizenPackageSummary(
            Long packageId,
            String packageNo,
            String reportedPlate,
            String detectedPlate,
            String locationText,
            String districtCode,
            PackageStatus status,
            String statusRemark,
            boolean isDuplicate,
            Long duplicateOfId,
            int mediaCount,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {
    }

    public record CitizenMediaItem(
            Long id,
            MediaType mediaType,
            String originalFilename,
            String mimeType,
            @JsonSerialize(using = JacksonConfig.NumericLongSerializer.class)
            Long fileSize,
            Integer width,
            Integer height,
            BigDecimal durationSec,
            LocalDateTime exifCaptureTime,
            String accessUrl,
            List<KeyframeItemDto> keyframes
    ) {
    }

    public record CitizenDefectItem(
            Long id,
            Long mediaId,
            DefectCode defectCode,
            String defectName,
            DefectSeverity severity,
            String detailMessage,
            DefectBboxItemDto bbox
    ) {
    }

    public record CitizenPackageDetail(
            Long packageId,
            String packageNo,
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
            String returnReason,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<CitizenMediaItem> mediaList,
            List<CitizenDefectItem> defects
    ) {
    }
}
