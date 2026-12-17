package com.zhengshen.evidence;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.common.util.PlateNormalizer;
import com.zhengshen.evidence.dto.PlateRecognizeDtos.PlateRecognizeBbox;
import com.zhengshen.evidence.dto.PlateRecognizeDtos.PlateRecognizeCandidate;
import com.zhengshen.evidence.dto.PlateRecognizeDtos.PlateRecognizeResponse;
import com.zhengshen.media.MediaMagicValidator;
import com.zhengshen.media.VideoMetadataExtractor;
import com.zhengshen.orchestrator.AiServiceClient;
import com.zhengshen.orchestrator.ImageDownsampler;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiMediaAnnotationGroup;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionAnnotation;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionDefectOutput;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionImageInput;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectRequest;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class PlatePreviewRecognitionService {

    public static final int MAX_AI_FRAMES = 15;
    public static final int MAX_TOTAL_PAYLOAD_BYTES = 20 * 1024 * 1024;
    private static final int VIDEO_PREVIEW_MAX_LONG_SIDE = 640;
    private static final int MAX_VIDEO_PREVIEWS = 5;
    private static final String PLATE_LABEL_PREFIX = "plate:";

    private static final Logger log = LoggerFactory.getLogger(PlatePreviewRecognitionService.class);

    private final MediaMagicValidator mediaMagicValidator;
    private final VideoMetadataExtractor videoMetadataExtractor;
    private final ImageDownsampler imageDownsampler;
    private final AiServiceClient aiServiceClient;

    public PlatePreviewRecognitionService(
            MediaMagicValidator mediaMagicValidator,
            VideoMetadataExtractor videoMetadataExtractor,
            ImageDownsampler imageDownsampler,
            AiServiceClient aiServiceClient
    ) {
        this.mediaMagicValidator = mediaMagicValidator;
        this.videoMetadataExtractor = videoMetadataExtractor;
        this.imageDownsampler = imageDownsampler;
        this.aiServiceClient = aiServiceClient;
    }

    public PlateRecognizeResponse recognizePlates(List<EvidenceIngestionService.RawMediaUpload> uploads) {
        if (uploads == null || uploads.size() < MediaMagicValidator.MIN_PACKAGE_FILES
                || uploads.size() > MediaMagicValidator.MAX_PACKAGE_FILES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次识别须包含 1 至 10 个媒体文件");
        }

        List<List<FrameSample>> perFileFrames = new ArrayList<>(uploads.size());
        int totalCandidateFrames = 0;

        for (int i = 0; i < uploads.size(); i++) {
            EvidenceIngestionService.RawMediaUpload upload = uploads.get(i);
            MediaMagicValidator.DetectedMediaFormat detected =
                    mediaMagicValidator.validateAndDetect(upload.bytes(), upload.originalFilename());
            String safeName = sanitizeFilename(upload.originalFilename(), detected.extension());

            List<FrameSample> samples = new ArrayList<>();
            if (detected.mediaType() == MediaType.PHOTO) {
                byte[] processed;
                try {
                    processed = imageDownsampler.downsampleIfNeeded(upload.bytes(), detected.mimeType());
                } catch (IllegalArgumentException ex) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, ex.getMessage());
                }
                samples.add(new FrameSample(
                        "f" + i,
                        i,
                        safeName,
                        MediaType.PHOTO,
                        null,
                        null,
                        processed
                ));
            } else {
                List<VideoMetadataExtractor.InMemoryKeyframe> keyframes =
                        videoMetadataExtractor.extractKeyframesInMemory(upload.bytes(), detected.extension());
                for (VideoMetadataExtractor.InMemoryKeyframe kf : keyframes) {
                    byte[] processed;
                    try {
                        processed = imageDownsampler.downsampleIfNeeded(kf.jpegBytes(), "image/jpeg");
                    } catch (IllegalArgumentException ex) {
                        continue;
                    }
                    samples.add(new FrameSample(
                            "f" + i,
                            i,
                            safeName,
                            MediaType.VIDEO,
                            kf.index(),
                            kf.timestampSec(),
                            processed
                    ));
                }
            }
            totalCandidateFrames += samples.size();
            perFileFrames.add(samples);
        }

        if (totalCandidateFrames == 0) {
            return new PlateRecognizeResponse(
                    false,
                    true,
                    null,
                    0.0,
                    List.of(),
                    0,
                    false,
                    "未能从所选视频中抽取有效画面帧，请手动输入涉事车辆号牌。"
            );
        }

        List<FrameSample> selected = new ArrayList<>(Math.min(totalCandidateFrames, MAX_AI_FRAMES));
        boolean truncated = false;
        int totalBytes = 0;
        int maxDepth = perFileFrames.stream().mapToInt(List::size).max().orElse(0);

        outer:
        for (int depth = 0; depth < maxDepth; depth++) {
            for (List<FrameSample> fileFrames : perFileFrames) {
                if (depth >= fileFrames.size()) {
                    continue;
                }
                if (selected.size() >= MAX_AI_FRAMES) {
                    truncated = true;
                    break outer;
                }
                FrameSample sample = fileFrames.get(depth);
                if (totalBytes + sample.bytes().length > MAX_TOTAL_PAYLOAD_BYTES) {
                    truncated = true;
                    continue;
                }
                selected.add(sample);
                totalBytes += sample.bytes().length;
            }
        }

        if (selected.isEmpty()) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE, "所选媒体预处理后超出单次识别 20MB 负载上限");
        }

        Map<FrameKey, FrameSample> frameLookup = new HashMap<>(selected.size() * 2);
        List<AiVisionImageInput> aiImages = new ArrayList<>(selected.size());
        Base64.Encoder encoder = Base64.getEncoder();
        for (FrameSample sample : selected) {
            frameLookup.put(new FrameKey(sample.mediaId(), sample.keyframeIndex()), sample);
            aiImages.add(new AiVisionImageInput(
                    sample.mediaId(),
                    sample.mediaType().name(),
                    sample.keyframeIndex(),
                    encoder.encodeToString(sample.bytes())
            ));
        }

        AiVisionInspectRequest request = new AiVisionInspectRequest(
                "preview-" + UUID.randomUUID().toString().replace("-", ""),
                null,
                aiImages
        );

        AiVisionInspectResponse response;
        try {
            response = aiServiceClient.inspectVisionPreview(request);
        } catch (Exception ex) {
            log.warn("Preview plate recognition failed: {}", ex.getClass().getSimpleName());
            return new PlateRecognizeResponse(
                    false,
                    true,
                    null,
                    0.0,
                    List.of(),
                    selected.size(),
                    truncated,
                    "车牌识别服务暂时不可用，请手动输入涉事车辆号牌。"
            );
        }

        if (response == null) {
            return new PlateRecognizeResponse(
                    false,
                    true,
                    null,
                    0.0,
                    List.of(),
                    selected.size(),
                    truncated,
                    "车牌识别服务未返回有效结果，请手动输入涉事车辆号牌。"
            );
        }

        boolean aiDegraded = hasDegradedDefect(response.defects());
        Map<String, MatchedPlate> bestByPlate = new LinkedHashMap<>();

        if (response.mediaAnnotations() != null) {
            for (AiMediaAnnotationGroup group : response.mediaAnnotations()) {
                if (group == null || group.annotations() == null) {
                    continue;
                }
                FrameSample sample = frameLookup.get(new FrameKey(group.mediaId(), group.keyframeIndex()));
                if (sample == null) {
                    sample = selected.get(0);
                }
                for (AiVisionAnnotation ann : group.annotations()) {
                    if (ann == null || !"PLATE".equalsIgnoreCase(ann.category())) {
                        continue;
                    }
                    String plate = extractPlateFromLabel(ann.label());
                    if (plate == null) {
                        continue;
                    }
                    double conf = roundConfidence(ann.confidence());
                    PlateRecognizeBbox bbox = clampBbox(ann.x(), ann.y(), ann.w(), ann.h());
                    MatchedPlate current = new MatchedPlate(plate, conf, sample, bbox);
                    bestByPlate.merge(plate, current, (existing, incoming) ->
                            incoming.confidence() > existing.confidence() ? incoming : existing
                    );
                }
            }
        }

        String topPlate = PlateNormalizer.normalizeToNull(response.detectedPlate());
        if (topPlate != null && !bestByPlate.containsKey(topPlate)) {
            bestByPlate.put(
                    topPlate,
                    new MatchedPlate(topPlate, roundConfidence(response.plateConfidence()), selected.get(0), null)
            );
        }

        List<MatchedPlate> sorted = new ArrayList<>(bestByPlate.values());
        sorted.sort(Comparator.comparingDouble(MatchedPlate::confidence).reversed()
                .thenComparingInt(m -> m.sample().sourceFileIndex())
                .thenComparingInt(m -> m.sample().keyframeIndex() == null ? -1 : m.sample().keyframeIndex()));

        List<PlateRecognizeCandidate> candidates = new ArrayList<>(sorted.size());
        int videoPreviewCount = 0;
        for (MatchedPlate match : sorted) {
            FrameSample sample = match.sample();
            String previewDataUrl = null;
            if (sample.mediaType() == MediaType.VIDEO && videoPreviewCount < MAX_VIDEO_PREVIEWS) {
                byte[] thumb = imageDownsampler.createPreviewThumbnailJpeg(sample.bytes(), VIDEO_PREVIEW_MAX_LONG_SIDE);
                previewDataUrl = "data:image/jpeg;base64," + encoder.encodeToString(thumb);
                videoPreviewCount++;
            }
            candidates.add(new PlateRecognizeCandidate(
                    match.plate(),
                    match.confidence(),
                    sample.sourceFileIndex(),
                    sample.sourceFileName(),
                    sample.mediaType(),
                    sample.keyframeIndex(),
                    sample.timestampSec(),
                    match.bbox(),
                    previewDataUrl
            ));
        }

        if (!candidates.isEmpty()) {
            PlateRecognizeCandidate best = candidates.get(0);
            String suffix = truncated ? "（部分超限帧已按均匀策略跳过）" : "";
            String message = String.format(
                    Locale.ROOT,
                    "已从 %d 帧画面中识别出 %d 个候选号牌%s，请核对实拍画面后确认填入。",
                    selected.size(),
                    candidates.size(),
                    suffix
            );
            return new PlateRecognizeResponse(
                    true,
                    aiDegraded,
                    best.plate(),
                    best.confidence(),
                    candidates,
                    selected.size(),
                    truncated,
                    message
            );
        }

        if (aiDegraded) {
            return new PlateRecognizeResponse(
                    false,
                    true,
                    null,
                    0.0,
                    List.of(),
                    selected.size(),
                    truncated,
                    "视觉识别模型当前未就绪，已降级处理，请手动输入涉事车辆号牌。"
            );
        }

        return new PlateRecognizeResponse(
                false,
                false,
                null,
                0.0,
                List.of(),
                selected.size(),
                truncated,
                String.format(Locale.ROOT, "已检测 %d 帧画面，暂未识别出清晰的中国标准车牌，请手动输入涉事车辆号牌。", selected.size())
        );
    }

    private boolean hasDegradedDefect(List<AiVisionDefectOutput> defects) {
        if (defects == null || defects.isEmpty()) {
            return false;
        }
        for (AiVisionDefectOutput defect : defects) {
            if (defect != null && DefectCode.AI_SERVICE_DEGRADED.name().equalsIgnoreCase(defect.defectCode())) {
                return true;
            }
        }
        return false;
    }

    private String extractPlateFromLabel(String label) {
        if (label == null) {
            return null;
        }
        String trimmed = label.trim();
        if (trimmed.length() <= PLATE_LABEL_PREFIX.length()
                || !trimmed.regionMatches(true, 0, PLATE_LABEL_PREFIX, 0, PLATE_LABEL_PREFIX.length())) {
            return null;
        }
        String raw = trimmed.substring(PLATE_LABEL_PREFIX.length());
        String normalized = PlateNormalizer.normalizeToNull(raw);
        if (normalized == null || normalized.length() < 7 || normalized.length() > 8) {
            return null;
        }
        boolean hasChineseChar = false;
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (ch >= '\u4e00' && ch <= '\u9fff') {
                hasChineseChar = true;
                break;
            }
        }
        return hasChineseChar ? normalized : null;
    }

    private double roundConfidence(double raw) {
        if (Double.isNaN(raw) || Double.isInfinite(raw)) {
            return 0.0;
        }
        double clamped = Math.max(0.0, Math.min(1.0, raw));
        return BigDecimal.valueOf(clamped).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private PlateRecognizeBbox clampBbox(double rawX, double rawY, double rawW, double rawH) {
        if (!Double.isFinite(rawX) || !Double.isFinite(rawY) || !Double.isFinite(rawW) || !Double.isFinite(rawH)) {
            return null;
        }
        double x = round6(Math.max(0.0, Math.min(1.0, rawX)));
        double y = round6(Math.max(0.0, Math.min(1.0, rawY)));
        double w = round6(Math.max(0.0, Math.min(1.0 - x, rawW)));
        double h = round6(Math.max(0.0, Math.min(1.0 - y, rawH)));
        if (w <= 0.0 || h <= 0.0) {
            return null;
        }
        return new PlateRecognizeBbox(x, y, w, h);
    }

    private double round6(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP).doubleValue();
    }

    private String sanitizeFilename(String originalFilename, String fallbackExtension) {
        String raw = (originalFilename == null || originalFilename.isBlank())
                ? "media" + fallbackExtension
                : originalFilename.trim();
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) {
            base = base.substring(slash + 1);
        }
        base = base.replaceAll("[\\r\\n\\t\\x00-\\x1F]", "").trim();
        if (base.isEmpty() || ".".equals(base) || "..".equals(base)) {
            return "media" + fallbackExtension;
        }
        return base.length() > 128 ? base.substring(0, 128) : base;
    }

    private record FrameKey(String mediaId, Integer keyframeIndex) {
    }

    private record FrameSample(
            String mediaId,
            int sourceFileIndex,
            String sourceFileName,
            MediaType mediaType,
            Integer keyframeIndex,
            BigDecimal timestampSec,
            byte[] bytes
    ) {
    }

    private record MatchedPlate(
            String plate,
            double confidence,
            FrameSample sample,
            PlateRecognizeBbox bbox
    ) {
    }
}
