package com.zhengshen.media;

import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.storage.MediaStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class VideoMetadataExtractor {

    private static final Logger log = LoggerFactory.getLogger(VideoMetadataExtractor.class);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter KEYFRAME_DATE_DIR = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    private static final DateTimeFormatter SPACE_LOCAL_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter QUICKTIME_NO_COLON_OFFSET = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd")
            .optionalStart().appendLiteral('T').optionalEnd()
            .optionalStart().appendLiteral(' ').optionalEnd()
            .appendPattern("HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .appendOffset("+HHMM", "Z")
            .toFormatter();
    private static final int DEFAULT_MAX_OUTPUT_BYTES = 4 * 1024 * 1024;
    private static final long READER_JOIN_TIMEOUT_MS = 2000L;

    private final ZhengshenProperties properties;
    private final MediaStorageService mediaStorageService;
    private final JsonMapper jsonMapper;

    public VideoMetadataExtractor(
            ZhengshenProperties properties,
            MediaStorageService mediaStorageService,
            JsonMapper jsonMapper
    ) {
        this.properties = properties;
        this.mediaStorageService = mediaStorageService;
        this.jsonMapper = jsonMapper;
    }

    public record InMemoryKeyframe(int index, BigDecimal timestampSec, byte[] jpegBytes) {
    }

    public List<InMemoryKeyframe> extractKeyframesInMemory(byte[] videoBytes, String extension) {
        if (videoBytes == null || videoBytes.length == 0) {
            return List.of();
        }
        Path tempVideo = null;
        try {
            String suffix = (extension != null && extension.startsWith(".")) ? extension : ".mp4";
            tempVideo = Files.createTempFile("zhengshen-preview-video-", suffix);
            Files.write(tempVideo, videoBytes);

            ProbeInfo probe = probeVideo(tempVideo);
            List<BigDecimal> timestamps = computeKeyframeTimestamps(probe.durationSec());
            if (timestamps.isEmpty()) {
                return List.of();
            }

            List<InMemoryKeyframe> frames = new ArrayList<>(timestamps.size());
            for (int i = 0; i < timestamps.size(); i++) {
                BigDecimal ts = timestamps.get(i);
                Path tempFrame = null;
                try {
                    tempFrame = Files.createTempFile("zhengshen-preview-kf-" + i + "-", ".jpg");
                    List<String> command = List.of(
                            properties.getMedia().getFfmpegBinary(),
                            "-nostdin",
                            "-y",
                            "-ss", ts.toPlainString(),
                            "-i", tempVideo.toAbsolutePath().toString(),
                            "-frames:v", "1",
                            "-q:v", "2",
                            tempFrame.toAbsolutePath().toString()
                    );
                    ProcessResult result = runProcess(command);
                    if (result.exitCode() == 0 && Files.isRegularFile(tempFrame) && Files.size(tempFrame) > 0) {
                        frames.add(new InMemoryKeyframe(i, ts, Files.readAllBytes(tempFrame)));
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    log.warn("Preview keyframe extraction interrupted at index {}", i);
                    break;
                } catch (Exception ex) {
                    log.warn("Failed to extract preview keyframe {} at {}s: {}", i, ts, ex.getClass().getSimpleName());
                    log.debug("Preview keyframe extraction error detail", ex);
                } finally {
                    deleteQuietly(tempFrame);
                }
            }
            return frames;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Preview video probing interrupted");
            return List.of();
        } catch (Exception ex) {
            log.warn("Preview video keyframe extraction failed: {}", ex.getClass().getSimpleName());
            log.debug("Preview video keyframe extraction error detail", ex);
            return List.of();
        } finally {
            deleteQuietly(tempVideo);
        }
    }

    public ParsedMediaMetadata extract(byte[] videoBytes, String extension) {
        Path tempVideo = null;
        List<KeyframeRecord> keyframes = List.of();
        try {
            String suffix = (extension != null && extension.startsWith(".")) ? extension : ".mp4";
            tempVideo = Files.createTempFile("zhengshen-video-", suffix);
            Files.write(tempVideo, videoBytes);

            ProbeInfo probe = probeVideo(tempVideo);
            keyframes = extractKeyframes(tempVideo, probe.durationSec());

            Map<String, Object> raw = new LinkedHashMap<>();
            if (probe.durationSec() != null) {
                raw.put("durationSec", probe.durationSec());
            }
            if (probe.width() != null) {
                raw.put("width", probe.width());
            }
            if (probe.height() != null) {
                raw.put("height", probe.height());
            }
            if (probe.creationTimeRaw() != null) {
                raw.put("creationTimeRaw", probe.creationTimeRaw());
            }
            if (probe.cameraModel() != null) {
                raw.put("cameraModel", probe.cameraModel());
            }

            return new ParsedMediaMetadata(
                    probe.width(),
                    probe.height(),
                    probe.durationSec(),
                    probe.captureTime(),
                    null,
                    null,
                    probe.cameraModel(),
                    false,
                    null,
                    jsonMapper.writeValueAsString(raw),
                    keyframes
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cleanupKeyframes(keyframes);
            log.warn("Video metadata extraction interrupted");
            return new ParsedMediaMetadata(null, null, null, null, null, null, null, false, null, "{}", List.of());
        } catch (Exception ex) {
            cleanupKeyframes(keyframes);
            log.warn("Video metadata extraction failed: {}", ex.getClass().getSimpleName());
            log.debug("Video metadata extraction error detail", ex);
            return new ParsedMediaMetadata(null, null, null, null, null, null, null, false, null, "{}", List.of());
        } finally {
            deleteQuietly(tempVideo);
        }
    }

    public static LocalDateTime parseCreationTimeToShanghai(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        try {
            return Instant.parse(text).atZone(SHANGHAI_ZONE).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(SHANGHAI_ZONE).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return OffsetDateTime.parse(text, QUICKTIME_NO_COLON_OFFSET)
                    .atZoneSameInstant(SHANGHAI_ZONE)
                    .toLocalDateTime();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return LocalDateTime.parse(text, SPACE_LOCAL_DATE_TIME);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    public static List<BigDecimal> computeKeyframeTimestamps(BigDecimal durationSec) {
        if (durationSec == null || durationSec.compareTo(BigDecimal.ZERO) <= 0) {
            return List.of();
        }
        double duration = durationSec.doubleValue();
        double margin = Math.min(0.50, duration * 0.10);
        double t0 = Math.min(margin, Math.max(0.0, duration - 0.05));
        double t1 = duration * 0.50;
        double t2 = Math.max(t1, Math.min(duration - margin, Math.max(0.0, duration - 0.10)));
        if (t2 < t1) {
            t2 = t1;
        }
        if (t1 < t0) {
            t1 = t0;
        }
        return List.of(
                BigDecimal.valueOf(t0).setScale(2, RoundingMode.HALF_UP),
                BigDecimal.valueOf(t1).setScale(2, RoundingMode.HALF_UP),
                BigDecimal.valueOf(t2).setScale(2, RoundingMode.HALF_UP)
        );
    }

    private ProbeInfo probeVideo(Path tempVideo) throws IOException, InterruptedException {
        List<String> command = List.of(
                properties.getMedia().getFfprobeBinary(),
                "-v", "quiet",
                "-print_format", "json",
                "-show_format",
                "-show_streams",
                tempVideo.toAbsolutePath().toString()
        );
        ProcessResult result = runProcess(command);
        if (result.exitCode() != 0 || result.stdout().isBlank()) {
            return new ProbeInfo(null, null, null, null, null, null);
        }

        JsonNode root = jsonMapper.readTree(result.stdout());
        Integer width = null;
        Integer height = null;
        BigDecimal durationSec = null;
        String creationTimeRaw = null;
        String cameraModel = null;

        JsonNode format = root.get("format");
        if (format != null && !format.isNull()) {
            durationSec = parseDuration(format.get("duration"));
            JsonNode tags = format.get("tags");
            if (tags != null && tags.isObject()) {
                creationTimeRaw = findTagIgnoreCase(tags, "creation_time");
                cameraModel = firstNonBlank(
                        findTagIgnoreCase(tags, "com.apple.quicktime.model"),
                        findTagIgnoreCase(tags, "model"),
                        findTagIgnoreCase(tags, "encoder")
                );
            }
        }

        JsonNode streams = root.get("streams");
        if (streams != null && streams.isArray()) {
            for (JsonNode stream : streams) {
                JsonNode codecType = stream.get("codec_type");
                if (codecType != null && "video".equalsIgnoreCase(codecType.asString())) {
                    if (stream.has("width") && stream.get("width").canConvertToInt()) {
                        width = stream.get("width").asInt();
                    }
                    if (stream.has("height") && stream.get("height").canConvertToInt()) {
                        height = stream.get("height").asInt();
                    }
                    if (durationSec == null) {
                        durationSec = parseDuration(stream.get("duration"));
                    }
                    if (creationTimeRaw == null && stream.has("tags")) {
                        creationTimeRaw = findTagIgnoreCase(stream.get("tags"), "creation_time");
                    }
                    break;
                }
            }
        }

        LocalDateTime captureTime = parseCreationTimeToShanghai(creationTimeRaw);
        return new ProbeInfo(width, height, durationSec, captureTime, creationTimeRaw, truncate(cameraModel, 128));
    }

    private List<KeyframeRecord> extractKeyframes(Path tempVideo, BigDecimal durationSec) {
        List<BigDecimal> timestamps = computeKeyframeTimestamps(durationSec);
        if (timestamps.isEmpty()) {
            return List.of();
        }
        String datePrefix = LocalDate.now(SHANGHAI_ZONE).format(KEYFRAME_DATE_DIR);
        String batchUuid = UUID.randomUUID().toString().replace("-", "");
        List<KeyframeRecord> records = new ArrayList<>();

        for (int i = 0; i < timestamps.size(); i++) {
            BigDecimal ts = timestamps.get(i);
            Path tempFrame = null;
            try {
                tempFrame = Files.createTempFile("zhengshen-kf-" + i + "-", ".jpg");
                List<String> command = List.of(
                        properties.getMedia().getFfmpegBinary(),
                        "-nostdin",
                        "-y",
                        "-ss", ts.toPlainString(),
                        "-i", tempVideo.toAbsolutePath().toString(),
                        "-frames:v", "1",
                        "-q:v", "2",
                        tempFrame.toAbsolutePath().toString()
                );
                ProcessResult result = runProcess(command);
                if (result.exitCode() == 0 && Files.isRegularFile(tempFrame) && Files.size(tempFrame) > 0) {
                    byte[] frameBytes = Files.readAllBytes(tempFrame);
                    String storageKey = "keyframes/" + datePrefix + "/" + batchUuid + "_kf" + i + ".jpg";
                    mediaStorageService.store(storageKey, frameBytes, "image/jpeg");
                    records.add(new KeyframeRecord(i, ts, storageKey));
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                log.warn("Keyframe extraction interrupted at index {}", i);
                break;
            } catch (Exception ex) {
                log.warn("Failed to extract keyframe {} at {}s: {}", i, ts, ex.getClass().getSimpleName());
                log.debug("Keyframe extraction error detail", ex);
            } finally {
                deleteQuietly(tempFrame);
            }
        }
        return records;
    }

    private ProcessResult runProcess(List<String> command) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = pb.start();
        int maxOutputBytes = resolveMaxOutputBytes();
        int timeoutSeconds = Math.max(1, properties.getMedia().getProcessTimeoutSeconds());
        ByteArrayOutputStream stdoutBuffer = new ByteArrayOutputStream();
        AtomicBoolean outputExceeded = new AtomicBoolean(false);

        Thread readerThread = Thread.ofVirtual().name("media-proc-stdout").start(() -> {
            byte[] chunk = new byte[8192];
            int totalRead = 0;
            try (InputStream out = process.getInputStream()) {
                int read;
                while ((read = out.read(chunk)) != -1) {
                    totalRead += read;
                    if (totalRead > maxOutputBytes) {
                        outputExceeded.set(true);
                        process.destroyForcibly();
                        break;
                    }
                    synchronized (stdoutBuffer) {
                        stdoutBuffer.write(chunk, 0, read);
                    }
                }
            } catch (IOException ex) {
                log.debug("Process stdout stream read ended", ex);
            }
        });

        try {
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished || outputExceeded.get()) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                joinReaderQuietly(readerThread);
                return new ProcessResult(-1, "");
            }
            readerThread.join(READER_JOIN_TIMEOUT_MS);
            if (outputExceeded.get()) {
                return new ProcessResult(-1, "");
            }
            byte[] captured;
            synchronized (stdoutBuffer) {
                captured = stdoutBuffer.toByteArray();
            }
            return new ProcessResult(process.exitValue(), new String(captured, StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw ex;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            joinReaderQuietly(readerThread);
        }
    }

    private int resolveMaxOutputBytes() {
        int configured = properties.getMedia().getMaxProcessOutputBytes();
        return configured > 0 ? configured : DEFAULT_MAX_OUTPUT_BYTES;
    }

    private void joinReaderQuietly(Thread readerThread) {
        if (readerThread == null || !readerThread.isAlive()) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            readerThread.join(READER_JOIN_TIMEOUT_MS);
        } catch (InterruptedException ex) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void cleanupKeyframes(List<KeyframeRecord> keyframes) {
        if (keyframes == null || keyframes.isEmpty()) {
            return;
        }
        for (KeyframeRecord kf : keyframes) {
            mediaStorageService.deleteQuietly(kf.storageKey());
        }
    }

    private BigDecimal parseDuration(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            String raw = node.asString();
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return new BigDecimal(raw.trim()).setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException ex) {
            log.debug("Failed to parse video duration", ex);
            return null;
        }
    }

    private String findTagIgnoreCase(JsonNode tags, String expectedKey) {
        if (tags == null || !tags.isObject()) {
            return null;
        }
        for (var entry : tags.properties()) {
            if (entry.getKey().equalsIgnoreCase(expectedKey)) {
                String value = entry.getValue().asString();
                if (value != null && !value.isBlank()) {
                    return value.trim();
                }
            }
        }
        return null;
    }

    private String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c.trim();
            }
        }
        return null;
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ex) {
                log.debug("Failed to delete temporary video file", ex);
            }
        }
    }

    private record ProbeInfo(
            Integer width,
            Integer height,
            BigDecimal durationSec,
            LocalDateTime captureTime,
            String creationTimeRaw,
            String cameraModel
    ) {
    }

    private record ProcessResult(int exitCode, String stdout) {
    }
}
