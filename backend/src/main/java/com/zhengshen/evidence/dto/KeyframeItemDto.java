package com.zhengshen.evidence.dto;

import java.math.BigDecimal;

public record KeyframeItemDto(
        int index,
        BigDecimal timestampSec,
        String url
) {
}
