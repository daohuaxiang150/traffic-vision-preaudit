package com.zhengshen.auth.dto;

import com.zhengshen.common.enums.UserRole;

public record UserInfoResponse(
        Long id,
        String username,
        String realName,
        String badgeNo,
        UserRole role
) {
}
