package com.zhengshen.evidence.dto;

import com.zhengshen.common.enums.PackageStatus;

public record PackageSubmitResponse(
        Long packageId,
        String packageNo,
        PackageStatus status,
        String statusRemark,
        boolean isDuplicate,
        Long duplicateOfId
) {
}
