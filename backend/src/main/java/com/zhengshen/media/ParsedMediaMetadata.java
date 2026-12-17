package com.zhengshen.media;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record ParsedMediaMetadata(
        Integer width,
        Integer height,
        BigDecimal durationSec,
        LocalDateTime exifCaptureTime,
        BigDecimal exifGpsLng,
        BigDecimal exifGpsLat,
        String cameraModel,
        boolean softwareEdited,
        String softwareName,
        String exifRawJson,
        List<KeyframeRecord> keyframes
) {
}
