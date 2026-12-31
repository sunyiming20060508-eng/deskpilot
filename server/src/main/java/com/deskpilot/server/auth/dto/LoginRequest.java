package com.deskpilot.server.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank(message = "租户编码不能为空")
        String tenantCode,
        @NotBlank(message = "用户名或邮箱不能为空")
        String identifier,
        @NotBlank(message = "密码不能为空")
        String password
) {
}
