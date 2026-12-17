package com.zhengshen.security;

import com.zhengshen.common.enums.UserRole;

public record AuthenticatedUser(
        Long id,
        String username,
        String realName,
        String badgeNo,
        UserRole role
) {
}
