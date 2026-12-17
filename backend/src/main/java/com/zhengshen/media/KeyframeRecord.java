package com.zhengshen.media;

import java.math.BigDecimal;

public record KeyframeRecord(
        int index,
        BigDecimal timestampSec,
        String storageKey
) {
}
