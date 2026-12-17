package com.zhengshen.media;

import com.drew.imaging.ImageMetadataReader;
import com.drew.lang.GeoLocation;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.drew.metadata.exif.GpsDirectory;
import com.drew.metadata.jpeg.JpegDirectory;
import com.drew.metadata.png.PngDirectory;
import com.drew.metadata.webp.WebpDirectory;
import com.drew.metadata.xmp.XmpDirectory;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.config.ZhengshenProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class ExifMetadataExtractor {

    public static final long DEFAULT_MAX_IMAGE_PIXELS = 36_000_000L;
    private static final Logger log = LoggerFactory.getLogger(ExifMetadataExtractor.class);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter EXIF_DATE_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");
    private static final DateTimeFormatter DASH_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> EDIT_SOFTWARE_KEYWORDS = Set.of(
            "photoshop",
            "snipaste",
            "snipping",
            "screenshot",
            "screen shot",
            "lightroom",
            "gimp",
            "meitu",
            "pixlr",
            "canva",
            "mspaint",
            "paint.net",
            "snapseed",
            "picsart",
            "adobe",
            "美图",
            "截图"
    );

    private final JsonMapper jsonMapper;
    private final ZhengshenProperties properties;

    @Autowired
    public ExifMetadataExtractor(JsonMapper jsonMapper, ZhengshenProperties properties) {
        this.jsonMapper = jsonMapper;
        this.properties = properties;
    }

    public ExifMetadataExtractor(JsonMapper jsonMapper) {
        this(jsonMapper, null);
    }

    public ParsedMediaMetadata extract(byte[] imageBytes) {
        Integer width = null;
        Integer height = null;
        LocalDateTime captureTime = null;
        BigDecimal gpsLng = null;
        BigDecimal gpsLat = null;
        String cameraModel = null;
        String software = null;
        Map<String, Object> rawTags = new LinkedHashMap<>();

        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(imageBytes));

            JpegDirectory jpegDir = metadata.getFirstDirectoryOfType(JpegDirectory.class);
            if (jpegDir != null) {
                width = positiveOrNull(jpegDir.getInteger(JpegDirectory.TAG_IMAGE_WIDTH));
                height = positiveOrNull(jpegDir.getInteger(JpegDirectory.TAG_IMAGE_HEIGHT));
            }
            PngDirectory pngDir = metadata.getFirstDirectoryOfType(PngDirectory.class);
            if (pngDir != null && (width == null || height == null)) {
                width = positiveOrNull(pngDir.getInteger(PngDirectory.TAG_IMAGE_WIDTH));
                height = positiveOrNull(pngDir.getInteger(PngDirectory.TAG_IMAGE_HEIGHT));
            }
            WebpDirectory webpDir = metadata.getFirstDirectoryOfType(WebpDirectory.class);
            if (webpDir != null && (width == null || height == null)) {
                width = positiveOrNull(webpDir.getInteger(WebpDirectory.TAG_IMAGE_WIDTH));
                height = positiveOrNull(webpDir.getInteger(WebpDirectory.TAG_IMAGE_HEIGHT));
            }

            ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (ifd0 != null) {
                String make = trimToNull(ifd0.getString(ExifIFD0Directory.TAG_MAKE));
                String model = trimToNull(ifd0.getString(ExifIFD0Directory.TAG_MODEL));
                cameraModel = combineMakeModel(make, model);
                software = trimToNull(ifd0.getString(ExifIFD0Directory.TAG_SOFTWARE));
                if (make != null) {
                    rawTags.put("make", make);
                }
                if (model != null) {
                    rawTags.put("model", model);
                }
            }

            ExifSubIFDDirectory subIfd = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);
            if (subIfd != null) {
                String dtOriginal = trimToNull(subIfd.getString(ExifSubIFDDirectory.TAG_DATETIME_ORIGINAL));
                String subSecOriginal = trimToNull(subIfd.getString(ExifSubIFDDirectory.TAG_SUBSECOND_TIME_ORIGINAL));
                String offsetOriginal = trimToNull(subIfd.getString(ExifSubIFDDirectory.TAG_TIME_ZONE_ORIGINAL));
                if (dtOriginal != null) {
                    rawTags.put("dateTimeOriginal", dtOriginal);
                    if (subSecOriginal != null) {
                        rawTags.put("subSecTimeOriginal", subSecOriginal);
                    }
                    if (offsetOriginal != null) {
                        rawTags.put("offsetTimeOriginal", offsetOriginal);
                    }
                    captureTime = parseExifDateTime(dtOriginal, subSecOriginal, offsetOriginal);
                }
                if (width == null) {
                    width = positiveOrNull(subIfd.getInteger(ExifSubIFDDirectory.TAG_EXIF_IMAGE_WIDTH));
                }
                if (height == null) {
                    height = positiveOrNull(subIfd.getInteger(ExifSubIFDDirectory.TAG_EXIF_IMAGE_HEIGHT));
                }
            }

            GpsDirectory gpsDir = metadata.getFirstDirectoryOfType(GpsDirectory.class);
            if (gpsDir != null) {
                GeoLocation geo = gpsDir.getGeoLocation();
                if (geo != null && !geo.isZero()) {
                    double lat = geo.getLatitude();
                    double lng = geo.getLongitude();
                    if (isValidGps(lng, lat)) {
                        gpsLng = BigDecimal.valueOf(lng).setScale(6, RoundingMode.HALF_UP);
                        gpsLat = BigDecimal.valueOf(lat).setScale(6, RoundingMode.HALF_UP);
                        rawTags.put("gpsLng", gpsLng);
                        rawTags.put("gpsLat", gpsLat);
                    }
                }
            }

            String scannedSoftware = scanSoftwareFromOtherDirectories(metadata);
            if (software == null) {
                software = scannedSoftware;
            } else if (!isEditingSoftware(software) && scannedSoftware != null && isEditingSoftware(scannedSoftware)) {
                software = scannedSoftware;
            }
            if (software != null) {
                rawTags.put("software", software);
            }
        } catch (Exception ex) {
            log.debug("Failed to extract image metadata via metadata-extractor", ex);
        }

        if (width == null || height == null) {
            try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(imageBytes))) {
                if (iis != null) {
                    Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
                    if (readers.hasNext()) {
                        ImageReader reader = readers.next();
                        try {
                            reader.setInput(iis, true, true);
                            width = positiveOrNull(reader.getWidth(0));
                            height = positiveOrNull(reader.getHeight(0));
                        } finally {
                            reader.dispose();
                        }
                    }
                }
            } catch (Exception ex) {
                log.debug("Failed to read image header dimensions via ImageReader", ex);
            }
        }

        long maxPixels = resolveMaxImagePixels();
        if (width != null && height != null && (long) width * (long) height > maxPixels) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "图像分辨率超出系统允许的最大像素限制");
        }

        boolean softwareEdited = isEditingSoftware(software);
        rawTags.put("softwareEdited", softwareEdited);

        String rawJson = toJsonQuietly(rawTags);
        return new ParsedMediaMetadata(
                width,
                height,
                null,
                captureTime,
                gpsLng,
                gpsLat,
                cameraModel,
                softwareEdited,
                software,
                rawJson,
                List.of()
        );
    }

    public static boolean isEditingSoftware(String software) {
        if (software == null || software.isBlank()) {
            return false;
        }
        String lower = software.toLowerCase(Locale.ROOT);
        for (String keyword : EDIT_SOFTWARE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isValidGps(double lng, double lat) {
        if (Double.isNaN(lng) || Double.isNaN(lat) || Double.isInfinite(lng) || Double.isInfinite(lat)) {
            return false;
        }
        if (Math.abs(lng) < 1e-7 && Math.abs(lat) < 1e-7) {
            return false;
        }
        return lng >= -180.0 && lng <= 180.0 && lat >= -90.0 && lat <= 90.0;
    }

    public static LocalDateTime parseExifDateTime(String rawDateTime, String subSec, String offsetRaw) {
        if (rawDateTime == null || rawDateTime.isBlank()) {
            return null;
        }
        LocalDateTime base;
        boolean hasExplicitOffset = false;
        try {
            base = LocalDateTime.parse(rawDateTime, EXIF_DATE_TIME);
        } catch (DateTimeParseException ignored) {
            try {
                base = LocalDateTime.parse(rawDateTime, DASH_DATE_TIME);
            } catch (DateTimeParseException ignoredAgain) {
                try {
                    base = OffsetDateTime.parse(rawDateTime).atZoneSameInstant(SHANGHAI_ZONE).toLocalDateTime();
                    hasExplicitOffset = true;
                } catch (DateTimeParseException ex) {
                    log.debug("Failed to parse EXIF datetime value: {}", rawDateTime, ex);
                    return null;
                }
            }
        }

        Integer parsedNanos = parseSubSecondsToNanosOrNull(subSec);
        LocalDateTime withSubSec = parsedNanos != null ? base.withNano(parsedNanos) : base;
        if (!hasExplicitOffset && offsetRaw != null && !offsetRaw.isBlank()) {
            try {
                ZoneOffset offset = ZoneOffset.of(offsetRaw.trim());
                return withSubSec.atOffset(offset).atZoneSameInstant(SHANGHAI_ZONE).toLocalDateTime();
            } catch (Exception ex) {
                log.debug("Failed to parse EXIF timezone offset value: {}", offsetRaw, ex);
            }
        }
        return withSubSec;
    }

    private static Integer parseSubSecondsToNanosOrNull(String subSec) {
        if (subSec == null || subSec.isBlank()) {
            return null;
        }
        String digits = subSec.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return null;
        }
        String padded = (digits + "000000000").substring(0, 9);
        int nanos = Integer.parseInt(padded);
        return (nanos / 1_000_000) * 1_000_000;
    }

    private long resolveMaxImagePixels() {
        if (properties == null || properties.getMedia().getMaxImagePixels() <= 0) {
            return DEFAULT_MAX_IMAGE_PIXELS;
        }
        return properties.getMedia().getMaxImagePixels();
    }

    private Integer positiveOrNull(Integer value) {
        return value != null && value > 0 ? value : null;
    }

    private String combineMakeModel(String make, String model) {
        if (make == null && model == null) {
            return null;
        }
        if (make == null) {
            return truncate(model, 128);
        }
        if (model == null) {
            return truncate(make, 128);
        }
        if (model.toLowerCase(Locale.ROOT).startsWith(make.toLowerCase(Locale.ROOT))) {
            return truncate(model, 128);
        }
        return truncate(make + " " + model, 128);
    }

    private String scanSoftwareFromOtherDirectories(Metadata metadata) {
        String firstHarmlessSoftware = null;
        for (Directory directory : metadata.getDirectories()) {
            for (var tag : directory.getTags()) {
                String name = tag.getTagName();
                if (name == null) {
                    continue;
                }
                String lowerName = name.toLowerCase(Locale.ROOT);
                if (isSoftwareMetadataKey(lowerName)) {
                    String desc = trimToNull(tag.getDescription());
                    if (desc != null) {
                        if (isEditingSoftware(desc)) {
                            return desc;
                        }
                        if (firstHarmlessSoftware == null && lowerName.contains("software")) {
                            firstHarmlessSoftware = desc;
                        }
                    }
                } else if (lowerName.contains("textual data")) {
                    String desc = trimToNull(tag.getDescription());
                    if (desc != null && isEditingSoftware(desc)) {
                        return desc;
                    }
                }
            }
            if (directory instanceof XmpDirectory xmpDirectory) {
                Map<String, String> xmpProps = xmpDirectory.getXmpProperties();
                if (xmpProps != null) {
                    for (Map.Entry<String, String> entry : xmpProps.entrySet()) {
                        String key = entry.getKey();
                        if (key == null) {
                            continue;
                        }
                        String lowerKey = key.toLowerCase(Locale.ROOT);
                        if (isSoftwareMetadataKey(lowerKey)) {
                            String value = trimToNull(entry.getValue());
                            if (value != null) {
                                if (isEditingSoftware(value)) {
                                    return value;
                                }
                                if (firstHarmlessSoftware == null && lowerKey.contains("software")) {
                                    firstHarmlessSoftware = value;
                                }
                            }
                        }
                    }
                }
            }
        }
        return firstHarmlessSoftware;
    }

    private boolean isSoftwareMetadataKey(String lowerKey) {
        return lowerKey.contains("software")
                || lowerKey.contains("creator")
                || lowerKey.contains("history");
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private String toJsonQuietly(Map<String, Object> map) {
        try {
            return jsonMapper.writeValueAsString(map);
        } catch (Exception ex) {
            log.debug("Failed to serialize EXIF raw tags to JSON", ex);
            return "{}";
        }
    }
}
