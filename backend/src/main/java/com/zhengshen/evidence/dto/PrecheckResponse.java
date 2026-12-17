package com.zhengshen.evidence.dto;

import com.zhengshen.common.enums.DefectSeverity;

import java.util.List;

public record PrecheckResponse(
        boolean passed,
        List<PrecheckWarning> warnings
) {
    public record PrecheckWarning(
            String code,
            DefectSeverity severity,
            String message
    ) {
    }
}
