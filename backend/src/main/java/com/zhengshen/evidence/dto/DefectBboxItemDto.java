package com.zhengshen.evidence.dto;

public record DefectBboxItemDto(
        double x,
        double y,
        double w,
        double h,
        String label,
        Integer keyframeIndex
) {
}
