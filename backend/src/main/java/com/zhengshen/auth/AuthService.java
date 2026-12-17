package com.zhengshen.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.auth.dto.AuthTokenResponse;
import com.zhengshen.auth.dto.LoginRequest;
import com.zhengshen.auth.dto.RefreshRequest;
import com.zhengshen.auth.dto.RegisterRequest;
import com.zhengshen.auth.dto.UserInfoResponse;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.UserRole;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.SysUser;
import com.zhengshen.mapper.SysUserMapper;
import com.zhengshen.security.AuthenticatedUser;
import com.zhengshen.security.JwtTokenProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String FALLBACK_DUMMY_HASH =
            "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";

    private final SysUserMapper sysUserMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final String dummyPasswordHash;

    public AuthService(
            SysUserMapper sysUserMapper,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider
    ) {
        this.sysUserMapper = sysUserMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        String encoded = passwordEncoder.encode("zhengshen-timing-dummy-secret");
        this.dummyPasswordHash = encoded != null ? encoded : FALLBACK_DUMMY_HASH;
    }

    public AuthTokenResponse login(LoginRequest request) {
        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, request.username().trim())
        );
        if (user == null) {
            passwordEncoder.matches(request.password(), dummyPasswordHash);
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
        }
        if (!STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "账号已被停用");
        }
        return buildTokenResponse(user);
    }

    @Transactional
    public AuthTokenResponse register(RegisterRequest request) {
        String normalizedUsername = request.username().trim();
        if (normalizedUsername.length() < 3 || normalizedUsername.length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户名长度须为 3-64 位");
        }
        String normalizedRealName = request.realName().trim();
        if (normalizedRealName.isEmpty() || normalizedRealName.length() > 64) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "真实姓名长度须为 1-64 位");
        }
        Long existingCount = sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, normalizedUsername)
        );
        if (existingCount != null && existingCount > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户名已存在");
        }

        SysUser user = new SysUser();
        user.setUsername(normalizedUsername);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRealName(normalizedRealName);
        user.setPhone(request.phone() != null ? request.phone().trim() : null);
        user.setBadgeNo(null);
        user.setRole(UserRole.ROLE_CITIZEN.name());
        user.setStatus(STATUS_ACTIVE);
        try {
            sysUserMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户名已存在");
        }
        return buildTokenResponse(user);
    }

    public AuthTokenResponse refresh(RefreshRequest request) {
        Long userId = jwtTokenProvider.parseRefreshTokenUserId(request.refreshToken())
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED, "刷新令牌无效或已过期"));
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || !STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号不存在或已停用");
        }
        return buildTokenResponse(user);
    }

    public UserInfoResponse getCurrentUserById(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || !STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号不存在或已停用");
        }
        return toUserInfo(user);
    }

    public UserInfoResponse getCurrentUserByUsername(String username) {
        SysUser user = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)
        );
        if (user == null || !STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "账号不存在或已停用");
        }
        return toUserInfo(user);
    }

    private AuthTokenResponse buildTokenResponse(SysUser user) {
        UserRole role = UserRole.valueOf(user.getRole());
        AuthenticatedUser principal = new AuthenticatedUser(
                user.getId(),
                user.getUsername(),
                user.getRealName(),
                user.getBadgeNo(),
                role
        );
        String accessToken = jwtTokenProvider.createAccessToken(principal);
        String refreshToken = jwtTokenProvider.createRefreshToken(user.getId());
        return new AuthTokenResponse(
                accessToken,
                refreshToken,
                jwtTokenProvider.getAccessExpirationSeconds(),
                toUserInfo(user)
        );
    }

    private UserInfoResponse toUserInfo(SysUser user) {
        return new UserInfoResponse(
                user.getId(),
                user.getUsername(),
                user.getRealName(),
                user.getBadgeNo(),
                UserRole.valueOf(user.getRole())
        );
    }
}
