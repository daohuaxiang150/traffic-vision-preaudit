package com.zhengshen.common.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.stream.Collectors;

public final class Sha256Util {

    private static final HexFormat HEX = HexFormat.of();

    private Sha256Util() {
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String computePackageHash(Collection<String> mediaHashes) {
        String joined = mediaHashes.stream()
                .sorted()
                .collect(Collectors.joining("|"));
        return sha256Hex(joined);
    }
}
