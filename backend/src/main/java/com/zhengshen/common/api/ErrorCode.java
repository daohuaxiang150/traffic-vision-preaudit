package com.zhengshen.common.api;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    OK(HttpStatus.OK, "成功"),
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "请求参数不合法"),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "未登录或令牌无效"),
    FORBIDDEN(HttpStatus.FORBIDDEN, "无权限访问该资源"),
    NOT_FOUND(HttpStatus.NOT_FOUND, "请求资源不存在"),
    FILE_TYPE_INVALID(HttpStatus.BAD_REQUEST, "不支持的文件类型"),
    FILE_TOO_LARGE(HttpStatus.BAD_REQUEST, "文件大小超出限制"),
    DUPLICATE_EVIDENCE(HttpStatus.OK, "检测到重复证据"),
    STATE_CONFLICT(HttpStatus.CONFLICT, "当前状态不允许该操作"),
    OPTIMISTIC_LOCK_FAILED(HttpStatus.CONFLICT, "并发冲突，请刷新后重试"),
    WEIGHT_SUM_INVALID(HttpStatus.BAD_REQUEST, "评分权重之和必须为 1.0000"),
    AI_SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AI 视觉预审服务暂不可用"),
    COMPLIANCE_GUARD_BLOCKED(HttpStatus.UNPROCESSABLE_CONTENT, "输出文本触发合规红线拦截"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "系统内部异常");

    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(HttpStatus httpStatus, String defaultMessage) {
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
