package com.zhengshen.media;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Set;

@Component
public class MediaMagicValidator {

    public static final long MAX_PHOTO_BYTES = 10L * 1024 * 1024;
    public static final long MAX_VIDEO_BYTES = 50L * 1024 * 1024;
    public static final int MIN_PACKAGE_FILES = 1;
    public static final int MAX_PACKAGE_FILES = 10;

    private static final long MIN_FTYP_BOX_SIZE = 16L;
    private static final long MAX_FTYP_BOX_SIZE = 65536L;
    private static final Set<String> QUICKTIME_BRANDS = Set.of("qt  ", "QT  ");
    private static final Set<String> ALLOWED_VIDEO_BRANDS = Set.of(
            "isom", "iso2", "iso3", "iso4", "iso5", "iso6",
            "mp41", "mp42", "avc1", "mp71",
            "M4V ", "m4v ", "f4v ", "MSNV",
            "3gp4", "3gp5", "3gp6", "3g2a",
            "qt  ", "QT  "
    );

    public record DetectedMediaFormat(MediaType mediaType, String mimeType, String extension) {
    }

    public DetectedMediaFormat validateAndDetect(byte[] data, String originalFilename) {
        if (data == null || data.length < 12) {
            throw new BusinessException(ErrorCode.FILE_TYPE_INVALID, "文件内容为空或魔数不合法: " + safeName(originalFilename));
        }

        DetectedMediaFormat detected = detectByMagic(data);
        if (detected == null) {
            throw new BusinessException(ErrorCode.FILE_TYPE_INVALID, "不支持的媒体文件格式: " + safeName(originalFilename));
        }

        long maxSize = detected.mediaType() == MediaType.PHOTO ? MAX_PHOTO_BYTES : MAX_VIDEO_BYTES;
        if (data.length > maxSize) {
            String limitText = detected.mediaType() == MediaType.PHOTO ? "10MB" : "50MB";
            throw new BusinessException(
                    ErrorCode.FILE_TOO_LARGE,
                    "文件 " + safeName(originalFilename) + " 超过单文件大小限制 (" + limitText + ")"
            );
        }
        return detected;
    }

    public boolean isZipMagic(byte[] data) {
        if (data == null || data.length < 4) {
            return false;
        }
        return data[0] == 0x50 && data[1] == 0x4B
                && ((data[2] == 0x03 && data[3] == 0x04)
                || (data[2] == 0x05 && data[3] == 0x06)
                || (data[2] == 0x07 && data[3] == 0x08));
    }

    private DetectedMediaFormat detectByMagic(byte[] data) {
        if (isJpeg(data)) {
            return new DetectedMediaFormat(MediaType.PHOTO, "image/jpeg", ".jpg");
        }
        if (isPng(data)) {
            return new DetectedMediaFormat(MediaType.PHOTO, "image/png", ".png");
        }
        if (isWebp(data)) {
            return new DetectedMediaFormat(MediaType.PHOTO, "image/webp", ".webp");
        }
        if (isIsoBaseMediaVideo(data)) {
            String brand = new String(data, 8, 4, StandardCharsets.US_ASCII);
            if (QUICKTIME_BRANDS.contains(brand)) {
                return new DetectedMediaFormat(MediaType.VIDEO, "video/quicktime", ".mov");
            }
            return new DetectedMediaFormat(MediaType.VIDEO, "video/mp4", ".mp4");
        }
        return null;
    }

    private boolean isJpeg(byte[] data) {
        return (data[0] & 0xFF) == 0xFF
                && (data[1] & 0xFF) == 0xD8
                && (data[2] & 0xFF) == 0xFF;
    }

    private boolean isPng(byte[] data) {
        return (data[0] & 0xFF) == 0x89
                && data[1] == 0x50
                && data[2] == 0x4E
                && data[3] == 0x47
                && data[4] == 0x0D
                && data[5] == 0x0A
                && data[6] == 0x1A
                && data[7] == 0x0A;
    }

    private boolean isWebp(byte[] data) {
        return data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
    }

    private boolean isIsoBaseMediaVideo(byte[] data) {
        if (data.length < MIN_FTYP_BOX_SIZE) {
            return false;
        }
        if (data[4] != 'f' || data[5] != 't' || data[6] != 'y' || data[7] != 'p') {
            return false;
        }
        long boxSize = Integer.toUnsignedLong(
                ((data[0] & 0xFF) << 24)
                        | ((data[1] & 0xFF) << 16)
                        | ((data[2] & 0xFF) << 8)
                        | (data[3] & 0xFF)
        );
        if (boxSize < MIN_FTYP_BOX_SIZE || boxSize > MAX_FTYP_BOX_SIZE || boxSize > data.length) {
            return false;
        }
        String brand = new String(data, 8, 4, StandardCharsets.US_ASCII);
        return ALLOWED_VIDEO_BRANDS.contains(brand);
    }

    private String safeName(String filename) {
        return filename == null || filename.isBlank() ? "unknown" : filename;
    }
}
