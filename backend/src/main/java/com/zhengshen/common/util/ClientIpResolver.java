package com.zhengshen.common.util;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

public final class ClientIpResolver {

    private static final int MAX_IP_LENGTH = 64;
    private static final String FALLBACK_IP = "127.0.0.1";
    private static final Pattern VALID_IP_CHARS = Pattern.compile("\\A[0-9a-fA-F:.]+\\z");
    private static volatile Set<String> configuredTrustedProxies = Set.of();

    private ClientIpResolver() {
    }

    public static void configureTrustedProxies(Collection<String> trustedProxies) {
        configuredTrustedProxies = normalizeTrustedProxies(trustedProxies);
    }

    public static String resolve(HttpServletRequest request) {
        return resolve(request, configuredTrustedProxies);
    }

    public static String resolve(HttpServletRequest request, Collection<String> trustedProxies) {
        if (request == null) {
            return FALLBACK_IP;
        }
        String remoteAddr = sanitizeIp(request.getRemoteAddr());
        String effectiveRemote = remoteAddr != null ? remoteAddr : FALLBACK_IP;
        Set<String> allowedProxies = trustedProxies instanceof Set<String> set
                ? set
                : normalizeTrustedProxies(trustedProxies);
        if (!allowedProxies.isEmpty() && allowedProxies.contains(effectiveRemote)) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String[] parts = forwarded.split(",");
                for (String part : parts) {
                    String candidate = sanitizeIp(part);
                    if (candidate != null) {
                        return candidate;
                    }
                }
            }
            String realIp = sanitizeIp(request.getHeader("X-Real-IP"));
            if (realIp != null) {
                return realIp;
            }
        }
        return effectiveRemote;
    }

    private static Set<String> normalizeTrustedProxies(Collection<String> proxies) {
        if (proxies == null || proxies.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String proxy : proxies) {
            if (proxy == null) {
                continue;
            }
            String trimmed = proxy.trim();
            if (!trimmed.isEmpty()) {
                normalized.add(trimmed);
            }
        }
        return normalized.isEmpty() ? Set.of() : Set.copyOf(normalized);
    }

    private static String sanitizeIp(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        int zoneIdx = trimmed.indexOf('%');
        if (zoneIdx > 0) {
            trimmed = trimmed.substring(0, zoneIdx);
        }
        if (trimmed.isEmpty() || !VALID_IP_CHARS.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed.length() > MAX_IP_LENGTH ? trimmed.substring(0, MAX_IP_LENGTH) : trimmed;
    }
}
