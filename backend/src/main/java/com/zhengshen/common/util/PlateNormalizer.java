package com.zhengshen.common.util;

import java.util.Locale;

public final class PlateNormalizer {

    private PlateNormalizer() {
    }

    public static String normalize(String plate) {
        if (plate == null) {
            return "";
        }
        String trimmed = plate.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c)
                    || c == '·'
                    || c == '\u2022'
                    || c == '\u30fb'
                    || c == '.'
                    || c == '\uff0e'
                    || c == '-'
                    || c == '\uff0d'
                    || c == '_') {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    public static String normalizeToNull(String plate) {
        String normalized = normalize(plate);
        return normalized.isEmpty() ? null : normalized;
    }

    public static boolean equalsNormalized(String left, String right) {
        String a = normalize(left);
        String b = normalize(right);
        return !a.isEmpty() && a.equals(b);
    }
}
