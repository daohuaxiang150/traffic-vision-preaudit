package com.zhengshen.evidence.dto;

import java.util.List;

public record BatchImportResponse(
        int imported,
        List<BatchImportResultItem> results
) {
    public record BatchImportResultItem(
            int index,
            Long packageId,
            String packageNo,
            String status,
            String statusRemark
    ) {
    }
}
