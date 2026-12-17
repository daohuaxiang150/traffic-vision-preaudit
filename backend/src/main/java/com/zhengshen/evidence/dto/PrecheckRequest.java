package com.zhengshen.evidence.dto;

import com.zhengshen.common.enums.MediaType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record PrecheckRequest(
        @NotNull(message = "媒体条目列表不能为空")
        List<@Valid PrecheckMediaItem> mediaItems
) {
    public record PrecheckMediaItem(
            @NotNull(message = "媒体类型不能为空")
            MediaType mediaType,
            @NotNull(message = "文件大小不能为空")
            @Min(value = 1, message = "文件大小必须大于 0")
            Long fileSizeBytes,
            @NotBlank(message = "MIME 类型不能为空")
            String mimeType,
            LocalDateTime captureTime,
            @DecimalMin(value = "0", message = "视频时长不能为负数")
            BigDecimal durationSec
    ) {
    }
}
