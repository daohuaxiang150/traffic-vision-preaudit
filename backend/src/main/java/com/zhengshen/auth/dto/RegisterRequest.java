package com.zhengshen.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank(message = "用户名不能为空")
        @Size(min = 3, max = 64, message = "用户名长度须为 3-64 位")
        String username,
        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 128, message = "密码长度须为 8-128 位")
        String password,
        @NotBlank(message = "真实姓名不能为空")
        @Size(min = 1, max = 64, message = "真实姓名长度须为 1-64 位")
        String realName,
        @Size(max = 32, message = "手机号长度不能超过 32 位")
        String phone
) {
}
