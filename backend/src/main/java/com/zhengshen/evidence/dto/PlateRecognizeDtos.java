package com.zhengshen.evidence.dto;

import com.zhengshen.common.enums.MediaType;

import java.math.BigDecimal;
import java.util.List;

public final class PlateRecognizeDtos {

    private PlateRecognizeDtos() {
    }

    public record PlateRecognizeBbox(
            double x,
            double y,
            double w,
            double h
    ) {
    }

    public record PlateRecognizeCandidate(
            String plate,
            double confidence,
            int sourceFileIndex,
            String sourceFileName,
            MediaType mediaType,
            Integer keyframeIndex,
            BigDecimal timestampSec,
            PlateRecognizeBbox bbox,
            String framePreviewBase64
    ) {
    }

    public record PlateRecognizeResponse(
            boolean recognized,
            boolean degraded,
            String bestPlate,
            double bestConfidence,
            List<PlateRecognizeCandidate> candidates,
            int sampledFrameCount,
            boolean truncated,
            String message
    ) {
    }
}
