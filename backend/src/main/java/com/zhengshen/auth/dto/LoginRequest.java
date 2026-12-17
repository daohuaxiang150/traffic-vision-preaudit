package com.zhengshen.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank(message = "用户名不能为空")
        @Size(min = 3, max = 64, message = "用户名长度须为 3-64 位")
        String username,
        @NotBlank(message = "密码不能为空")
        @Size(min = 6, max = 128, message = "密码长度须为 6-128 位")
        String password
) {
}
