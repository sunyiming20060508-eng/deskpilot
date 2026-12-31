package com.deskpilot.server.common.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    OK("OK", HttpStatus.OK, "Success"),
    BAD_REQUEST("BAD_REQUEST", HttpStatus.BAD_REQUEST, "请求参数不合法"),
    UNAUTHORIZED("UNAUTHORIZED", HttpStatus.UNAUTHORIZED, "未登录或令牌已失效"),
    INVALID_CREDENTIALS("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED, "租户、账号或密码不正确"),
    FORBIDDEN("FORBIDDEN", HttpStatus.FORBIDDEN, "当前角色无权访问该资源"),
    TENANT_MISMATCH("TENANT_MISMATCH", HttpStatus.FORBIDDEN, "跨租户访问被拒绝"),
    NOT_FOUND("NOT_FOUND", HttpStatus.NOT_FOUND, "目标资源不存在"),
    CONFLICT("CONFLICT", HttpStatus.CONFLICT, "资源状态冲突，请刷新后重试"),
    SERVICE_UNAVAILABLE("SERVICE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE, "服务暂不可用"),
    INTERNAL_ERROR("INTERNAL_ERROR", HttpStatus.INTERNAL_SERVER_ERROR, "系统内部异常");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(String code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
