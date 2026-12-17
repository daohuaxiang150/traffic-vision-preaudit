package com.zhengshen.auth.dto;

public record AuthTokenResponse(
        String accessToken,
        String refreshToken,
        int expiresIn,
        UserInfoResponse user
) {
}
