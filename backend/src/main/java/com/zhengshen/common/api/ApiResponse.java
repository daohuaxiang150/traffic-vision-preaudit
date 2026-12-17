package com.zhengshen.common.api;

import org.slf4j.MDC;

import java.time.LocalDateTime;
import java.time.ZoneId;

public record ApiResponse<T>(
        String code,
        String message,
        T data,
        String traceId,
        LocalDateTime timestamp
) {
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(
                ErrorCode.OK.name(),
                ErrorCode.OK.getDefaultMessage(),
                data,
                currentTraceId(),
                LocalDateTime.now(SHANGHAI_ZONE)
        );
    }

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(
                ErrorCode.OK.name(),
                message,
                data,
                currentTraceId(),
                LocalDateTime.now(SHANGHAI_ZONE)
        );
    }

    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String message) {
        return new ApiResponse<>(
                errorCode.name(),
                message != null && !message.isBlank() ? message : errorCode.getDefaultMessage(),
                null,
                currentTraceId(),
                LocalDateTime.now(SHANGHAI_ZONE)
        );
    }

    private static String currentTraceId() {
        String traceId = MDC.get("traceId");
        return traceId != null ? traceId : "";
    }
}
