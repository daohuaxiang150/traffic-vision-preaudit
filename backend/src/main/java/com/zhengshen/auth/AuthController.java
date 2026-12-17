package com.zhengshen.auth;

import com.zhengshen.auth.dto.AuthTokenResponse;
import com.zhengshen.auth.dto.LoginRequest;
import com.zhengshen.auth.dto.RefreshRequest;
import com.zhengshen.auth.dto.RegisterRequest;
import com.zhengshen.auth.dto.UserInfoResponse;
import com.zhengshen.common.api.ApiResponse;
import com.zhengshen.security.AuthenticatedUser;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(authService.login(request));
    }

    @PostMapping("/register")
    public ApiResponse<AuthTokenResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ApiResponse.ok(authService.register(request));
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthTokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        return ApiResponse.ok(authService.refresh(request));
    }

    @GetMapping("/me")
    public ApiResponse<UserInfoResponse> me(Authentication authentication) {
        if (authentication.getPrincipal() instanceof AuthenticatedUser user) {
            return ApiResponse.ok(authService.getCurrentUserById(user.id()));
        }
        return ApiResponse.ok(authService.getCurrentUserByUsername(authentication.getName()));
    }
}
