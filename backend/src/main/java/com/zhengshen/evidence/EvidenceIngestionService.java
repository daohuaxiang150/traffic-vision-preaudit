package com.zhengshen.evidence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.event.EvidencePackageUploadedEvent;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.common.util.PlateNormalizer;
import com.zhengshen.common.util.Sha256Util;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.PreauditOpinion;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.evidence.dto.CitizenPackageDtos.CitizenDefectItem;
import com.zhengshen.evidence.dto.CitizenPackageDtos.CitizenMediaItem;
import com.zhengshen.evidence.dto.CitizenPackageDtos.CitizenPackageDetail;
import com.zhengshen.evidence.dto.CitizenPackageDtos.CitizenPackageSummary;
import com.zhengshen.evidence.dto.DefectBboxItemDto;
import com.zhengshen.evidence.dto.KeyframeItemDto;
import com.zhengshen.evidence.dto.PackageSubmitResponse;
import com.zhengshen.evidence.dto.PrecheckRequest;
import com.zhengshen.evidence.dto.PrecheckResponse;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.PreauditOpinionMapper;
import com.zhengshen.media.ExifMetadataExtractor;
import com.zhengshen.media.KeyframeRecord;
import com.zhengshen.media.MediaMagicValidator;
import com.zhengshen.media.ParsedMediaMetadata;
import com.zhengshen.media.VideoMetadataExtractor;
import com.zhengshen.rule.ComplianceRuleEngine;
import com.zhengshen.rule.RuleConfigCacheService;
import com.zhengshen.security.AuthenticatedUser;
import com.zhengshen.security.MediaTicketProvider;
import com.zhengshen.storage.MediaStorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class EvidenceIngestionService {

    private static final Logger log = LoggerFactory.getLogger(EvidenceIngestionService.class);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter PACKAGE_NO_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter STORAGE_DATE_DIR = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    private static final Set<String> PHOTO_MIME_TYPES = Set.of(
            "image/jpeg",
            "image/png",
            "image/webp"
    );
    private static final Set<String> VIDEO_MIME_TYPES = Set.of(
            "video/mp4",
            "video/quicktime"
    );
    private static final Set<String> ALLOWED_MIME_TYPES = Set.of(
            "image/jpeg",
            "image/png",
            "image/webp",
            "video/mp4",
            "video/quicktime"
    );

    private final EvidencePackageMapper evidencePackageMapper;
    private final EvidenceMediaMapper evidenceMediaMapper;
    private final PreauditDefectMapper preauditDefectMapper;
    private final PreauditOpinionMapper preauditOpinionMapper;
    private final MediaMagicValidator mediaMagicValidator;
    private final ExifMetadataExtractor exifMetadataExtractor;
    private final VideoMetadataExtractor videoMetadataExtractor;
    private final MediaStorageService mediaStorageService;
    private final DuplicateDetectionService duplicateDetectionService;
    private final RuleConfigCacheService ruleConfigCacheService;
    private final MediaTicketProvider mediaTicketProvider;
    private final ApplicationEventPublisher eventPublisher;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate requiresNewTx;

    public EvidenceIngestionService(
            EvidencePackageMapper evidencePackageMapper,
            EvidenceMediaMapper evidenceMediaMapper,
            PreauditDefectMapper preauditDefectMapper,
            PreauditOpinionMapper preauditOpinionMapper,
            MediaMagicValidator mediaMagicValidator,
            ExifMetadataExtractor exifMetadataExtractor,
            VideoMetadataExtractor videoMetadataExtractor,
            MediaStorageService mediaStorageService,
            DuplicateDetectionService duplicateDetectionService,
            RuleConfigCacheService ruleConfigCacheService,
            MediaTicketProvider mediaTicketProvider,
            ApplicationEventPublisher eventPublisher,
            JsonMapper jsonMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.preauditDefectMapper = preauditDefectMapper;
        this.preauditOpinionMapper = preauditOpinionMapper;
        this.mediaMagicValidator = mediaMagicValidator;
        this.exifMetadataExtractor = exifMetadataExtractor;
        this.videoMetadataExtractor = videoMetadataExtractor;
        this.mediaStorageService = mediaStorageService;
        this.duplicateDetectionService = duplicateDetectionService;
        this.ruleConfigCacheService = ruleConfigCacheService;
        this.mediaTicketProvider = mediaTicketProvider;
        this.eventPublisher = eventPublisher;
        this.jsonMapper = jsonMapper;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record RawMediaUpload(String originalFilename, byte[] bytes, MediaType expectedMediaType) {
    }

    public PackageSubmitResponse ingestPackage(
            Long reporterId,
            String reportedPlate,
            String locationText,
            String districtCode,
            BigDecimal gpsLng,
            BigDecimal gpsLat,
            String description,
            List<RawMediaUpload> uploads
    ) {
        if (reportedPlate == null || reportedPlate.isBlank() || reportedPlate.trim().length() > 32) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "申报车牌不能为空且长度不超过 32 位");
        }
        if (locationText == null || locationText.isBlank() || locationText.trim().length() > 255) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "拍摄地点描述不能为空且长度不超过 255 字");
        }
        if (districtCode != null && districtCode.trim().length() > 32) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "行政区划编码长度不能超过 32 位");
        }
        if (description != null && description.trim().length() > 500) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "补充说明长度不能超过 500 字");
        }
        if (uploads == null || uploads.size() < MediaMagicValidator.MIN_PACKAGE_FILES
                || uploads.size() > MediaMagicValidator.MAX_PACKAGE_FILES) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次证据包须包含 1 至 10 个媒体文件");
        }
        if ((gpsLng != null) != (gpsLat != null)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "经度与纬度必须同时提供或同时留空");
        }
        if (gpsLng != null && !ExifMetadataExtractor.isValidGps(gpsLng.doubleValue(), gpsLat.doubleValue())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "表单定位坐标超出合法 WGS-84 范围");
        }

        List<ValidatedUpload> validatedUploads = new ArrayList<>(uploads.size());
        for (RawMediaUpload upload : uploads) {
            MediaMagicValidator.DetectedMediaFormat detected =
                    mediaMagicValidator.validateAndDetect(upload.bytes(), upload.originalFilename());
            if (upload.expectedMediaType() != null && upload.expectedMediaType() != detected.mediaType()) {
                throw new BusinessException(
                        ErrorCode.FILE_TYPE_INVALID,
                        "文件 " + upload.originalFilename() + " 实际类型(" + detected.mediaType()
                                + ")与声明类型(" + upload.expectedMediaType() + ")不一致"
                );
            }
            String sha256 = Sha256Util.sha256Hex(upload.bytes());
            ParsedMediaMetadata photoMeta = detected.mediaType() == MediaType.PHOTO
                    ? exifMetadataExtractor.extract(upload.bytes())
                    : null;
            validatedUploads.add(new ValidatedUpload(
                    sanitizeFilename(upload.originalFilename(), detected.extension()),
                    upload.bytes(),
                    detected,
                    sha256,
                    photoMeta
            ));
        }

        List<String> createdStorageKeys = new ArrayList<>();
        try {
            List<PreparedMedia> preparedList = new ArrayList<>(validatedUploads.size());
            String dateDir = LocalDate.now(SHANGHAI_ZONE).format(STORAGE_DATE_DIR);
            for (ValidatedUpload validated : validatedUploads) {
                String storageKey = "media/" + dateDir + "/" + UUID.randomUUID().toString().replace("-", "")
                        + validated.detected().extension();
                mediaStorageService.store(storageKey, validated.bytes(), validated.detected().mimeType());
                createdStorageKeys.add(storageKey);

                ParsedMediaMetadata meta = validated.photoMeta();
                if (meta == null) {
                    meta = videoMetadataExtractor.extract(validated.bytes(), validated.detected().extension());
                    for (KeyframeRecord kf : meta.keyframes()) {
                        createdStorageKeys.add(kf.storageKey());
                    }
                }

                preparedList.add(new PreparedMedia(
                        validated.sanitizedFilename(),
                        validated.detected(),
                        storageKey,
                        validated.bytes().length,
                        validated.sha256(),
                        meta
                ));
            }

            BigDecimal effectiveLng = gpsLng == null ? null : gpsLng.setScale(6, RoundingMode.HALF_UP);
            BigDecimal effectiveLat = gpsLat == null ? null : gpsLat.setScale(6, RoundingMode.HALF_UP);
            if (effectiveLng == null) {
                for (PreparedMedia pm : preparedList) {
                    if (pm.detected().mediaType() == MediaType.PHOTO
                            && pm.meta().exifGpsLng() != null
                            && pm.meta().exifGpsLat() != null) {
                        effectiveLng = pm.meta().exifGpsLng();
                        effectiveLat = pm.meta().exifGpsLat();
                        break;
                    }
                }
            }

            LocalDateTime captureStart = preparedList.stream()
                    .map(pm -> pm.meta().exifCaptureTime())
                    .filter(t -> t != null)
                    .min(Comparator.naturalOrder())
                    .orElse(null);
            LocalDateTime captureEnd = preparedList.stream()
                    .map(pm -> pm.meta().exifCaptureTime())
                    .filter(t -> t != null)
                    .max(Comparator.naturalOrder())
                    .orElse(null);

            List<String> mediaHashes = preparedList.stream().map(PreparedMedia::sha256).toList();
            String packageHash = Sha256Util.computePackageHash(mediaHashes);
            BigDecimal finalEffectiveLng = effectiveLng;
            BigDecimal finalEffectiveLat = effectiveLat;
            String traceId = MDC.get("traceId");

            PackageSubmitResponse response = duplicateDetectionService.executeWithDedupLock(
                    mediaHashes,
                    reportedPlate,
                    () -> requiresNewTx.execute(status -> persistPackageAndMedia(
                            reporterId,
                            reportedPlate,
                            locationText,
                            districtCode,
                            description,
                            finalEffectiveLng,
                            finalEffectiveLat,
                            captureStart,
                            captureEnd,
                            mediaHashes,
                            packageHash,
                            preparedList,
                            traceId
                    ))
            );
            if (response == null) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "证据包入库事务未返回结果");
            }
            return response;
        } catch (RuntimeException | Error ex) {
            cleanupStorageKeys(createdStorageKeys);
            throw ex;
        }
    }

    private PackageSubmitResponse persistPackageAndMedia(
            Long reporterId,
            String reportedPlate,
            String locationText,
            String districtCode,
            String description,
            BigDecimal effectiveLng,
            BigDecimal effectiveLat,
            LocalDateTime captureStart,
            LocalDateTime captureEnd,
            List<String> mediaHashes,
            String packageHash,
            List<PreparedMedia> preparedList,
            String traceId
    ) {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        DuplicateDetectionService.DuplicateCheckResult dupResult = duplicateDetectionService.detect(
                mediaHashes,
                reportedPlate,
                effectiveLng,
                effectiveLat,
                captureStart,
                now
        );

        long pkgId = IdWorker.getId();
        String packageNo = "ZS" + now.format(PACKAGE_NO_DATE) + pkgId;

        EvidencePackage pkg = new EvidencePackage();
        pkg.setId(pkgId);
        pkg.setPackageNo(packageNo);
        pkg.setReporterId(reporterId);
        pkg.setReportedPlate(reportedPlate.trim());
        pkg.setNormalizedPlate(PlateNormalizer.normalizeToNull(reportedPlate));
        pkg.setLocationText(locationText.trim());
        pkg.setDistrictCode(trimToNull(districtCode));
        pkg.setGpsLng(effectiveLng);
        pkg.setGpsLat(effectiveLat);
        pkg.setCaptureStartTime(captureStart);
        pkg.setCaptureEndTime(captureEnd);
        pkg.setDescription(trimToNull(description));
        pkg.setPackageHash(packageHash);
        pkg.setAiDegraded(false);
        pkg.setVersion(0);

        if (dupResult.duplicate()) {
            pkg.setStatus(PackageStatus.DUPLICATE_BLOCKED.name());
            pkg.setStatusRemark(dupResult.reason());
            pkg.setIsDuplicate(true);
            pkg.setDuplicateOfId(dupResult.duplicateOfId());
        } else {
            pkg.setStatus(PackageStatus.METADATA_PARSED.name());
            pkg.setStatusRemark(null);
            pkg.setIsDuplicate(false);
            pkg.setDuplicateOfId(null);
        }
        evidencePackageMapper.insert(pkg);

        for (PreparedMedia pm : preparedList) {
            EvidenceMedia entity = new EvidenceMedia();
            entity.setPackageId(pkgId);
            entity.setMediaType(pm.detected().mediaType().name());
            entity.setOriginalFilename(pm.originalFilename());
            entity.setStorageKey(pm.storageKey());
            entity.setMimeType(pm.detected().mimeType());
            entity.setFileSize(pm.fileSize());
            entity.setSha256Hash(pm.sha256());
            entity.setWidth(pm.meta().width());
            entity.setHeight(pm.meta().height());
            entity.setDurationSec(pm.meta().durationSec());
            entity.setExifCaptureTime(pm.meta().exifCaptureTime());
            entity.setExifGpsLng(pm.meta().exifGpsLng());
            entity.setExifGpsLat(pm.meta().exifGpsLat());
            entity.setCameraModel(pm.meta().cameraModel());
            entity.setExifRawJson(pm.meta().exifRawJson());
            entity.setKeyframesJson(
                    pm.detected().mediaType() == MediaType.VIDEO
                            ? toJsonQuietly(pm.meta().keyframes())
                            : null
            );
            evidenceMediaMapper.insert(entity);
        }

        if (!dupResult.duplicate()) {
            eventPublisher.publishEvent(new EvidencePackageUploadedEvent(pkgId, traceId == null ? "" : traceId));
        }

        return new PackageSubmitResponse(
                pkgId,
                packageNo,
                PackageStatus.valueOf(pkg.getStatus()),
                pkg.getStatusRemark(),
                Boolean.TRUE.equals(pkg.getIsDuplicate()),
                pkg.getDuplicateOfId()
        );
    }

    private void cleanupStorageKeys(List<String> storageKeys) {
        for (String key : storageKeys) {
            mediaStorageService.deleteQuietly(key);
        }
    }

    public PrecheckResponse precheck(PrecheckRequest request) {
        List<PrecheckResponse.PrecheckWarning> warnings = new ArrayList<>();
        List<PrecheckRequest.PrecheckMediaItem> items = request.mediaItems() == null ? List.of() : request.mediaItems();

        if (items.isEmpty()) {
            warnings.add(new PrecheckResponse.PrecheckWarning(
                    DefectCode.MEDIA_MODE_INVALID.name(),
                    DefectSeverity.HARD,
                    "请至少选择 1 个照片或视频文件"
            ));
            return new PrecheckResponse(false, warnings);
        }

        if (items.size() > MediaMagicValidator.MAX_PACKAGE_FILES) {
            warnings.add(new PrecheckResponse.PrecheckWarning(
                    ErrorCode.BAD_REQUEST.name(),
                    DefectSeverity.HARD,
                    "单次上传文件数量不能超过 10 个"
            ));
        }

        List<PrecheckRequest.PrecheckMediaItem> photos = new ArrayList<>();
        List<PrecheckRequest.PrecheckMediaItem> videos = new ArrayList<>();
        for (PrecheckRequest.PrecheckMediaItem item : items) {
            String mime = item.mimeType() == null ? "" : item.mimeType().trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_MIME_TYPES.contains(mime)) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        ErrorCode.FILE_TYPE_INVALID.name(),
                        DefectSeverity.HARD,
                        "不支持的媒体格式: " + item.mimeType()
                ));
            } else if ((item.mediaType() == MediaType.PHOTO && !PHOTO_MIME_TYPES.contains(mime))
                    || (item.mediaType() == MediaType.VIDEO && !VIDEO_MIME_TYPES.contains(mime))) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        ErrorCode.FILE_TYPE_INVALID.name(),
                        DefectSeverity.HARD,
                        "媒体类型(" + item.mediaType() + ")与 MIME 类型(" + item.mimeType() + ")不一致"
                ));
            }
            long limit = item.mediaType() == MediaType.PHOTO
                    ? MediaMagicValidator.MAX_PHOTO_BYTES
                    : MediaMagicValidator.MAX_VIDEO_BYTES;
            if (item.fileSizeBytes() != null && item.fileSizeBytes() > limit) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        ErrorCode.FILE_TOO_LARGE.name(),
                        DefectSeverity.HARD,
                        item.mediaType() == MediaType.PHOTO ? "单张照片不能超过 10MB" : "单个视频不能超过 50MB"
                ));
            }
            if (item.mediaType() == MediaType.VIDEO) {
                videos.add(item);
            } else {
                photos.add(item);
            }
        }

        Map<String, RuleConfig> rules = ruleConfigCacheService.loadActiveRules();
        boolean r01Enabled = ruleConfigCacheService.isRuleEnabled(rules, ComplianceRuleEngine.RULE_R01, true);
        int r01MinCount = ruleConfigCacheService.getIntRuleValue(rules, ComplianceRuleEngine.RULE_R01, 2);
        boolean r02Enabled = ruleConfigCacheService.isRuleEnabled(rules, ComplianceRuleEngine.RULE_R02, true);
        double r02MinInterval = ruleConfigCacheService.getDoubleRuleValue(rules, ComplianceRuleEngine.RULE_R02, 10.0);
        boolean r03Enabled = ruleConfigCacheService.isRuleEnabled(rules, ComplianceRuleEngine.RULE_R03, true);
        double r03MinDuration = ruleConfigCacheService.getDoubleRuleValue(rules, ComplianceRuleEngine.RULE_R03, 12.0);
        boolean r05Enabled = ruleConfigCacheService.isRuleEnabled(rules, ComplianceRuleEngine.RULE_R05, true)
                && ruleConfigCacheService.getBooleanRuleValue(rules, ComplianceRuleEngine.RULE_R05, true);

        boolean photoCountOk = !r01Enabled || photos.size() >= r01MinCount;
        List<LocalDateTime> photoTimes = photos.stream()
                .map(PrecheckRequest.PrecheckMediaItem::captureTime)
                .filter(t -> t != null)
                .sorted()
                .toList();
        boolean photoIntervalOk = !r02Enabled || (photoTimes.size() >= 2
                && Duration.between(photoTimes.getFirst(), photoTimes.getLast()).toMillis() / 1000.0 > r02MinInterval);
        boolean videoOk = !r03Enabled || videos.stream()
                .anyMatch(v -> v.durationSec() != null && v.durationSec().doubleValue() > r03MinDuration);

        if (!photos.isEmpty() && videos.isEmpty()) {
            if (!photoCountOk) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        DefectCode.R01_PHOTO_MIN_COUNT.name(),
                        DefectSeverity.HARD,
                        "当前照片数少于规定最少张数(" + r01MinCount + "张)"
                ));
            }
            if (!photoIntervalOk) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name(),
                        DefectSeverity.HARD,
                        "照片首尾拍摄时间间隔需严格大于 " + r02MinInterval + " 秒"
                ));
            }
        } else if (photos.isEmpty()) {
            if (!videoOk) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        DefectCode.R03_VIDEO_MIN_DURATION_SEC.name(),
                        DefectSeverity.HARD,
                        "视频时长需严格大于 " + r03MinDuration + " 秒"
                ));
            }
        } else if (!videoOk && !(photoCountOk && photoIntervalOk)) {
            if (!photoCountOk) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        DefectCode.R01_PHOTO_MIN_COUNT.name(),
                        DefectSeverity.HARD,
                        "当前照片数少于规定最少张数(" + r01MinCount + "张)"
                ));
            }
            if (!photoIntervalOk) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name(),
                        DefectSeverity.HARD,
                        "照片首尾拍摄时间间隔需严格大于 " + r02MinInterval + " 秒"
                ));
            }
            warnings.add(new PrecheckResponse.PrecheckWarning(
                    DefectCode.R03_VIDEO_MIN_DURATION_SEC.name(),
                    DefectSeverity.HARD,
                    "视频时长需严格大于 " + r03MinDuration + " 秒"
            ));
            warnings.add(new PrecheckResponse.PrecheckWarning(
                    DefectCode.MEDIA_MODE_INVALID.name(),
                    DefectSeverity.HARD,
                    "混合证据包内照片与视频均未满足合规要求"
            ));
        }

        if (r05Enabled && !photos.isEmpty()) {
            long missingTimeCount = photos.stream().filter(p -> p.captureTime() == null).count();
            if (missingTimeCount > 0) {
                warnings.add(new PrecheckResponse.PrecheckWarning(
                        DefectCode.R05_EXIF_TIME_MISSING.name(),
                        DefectSeverity.SOFT,
                        "部分照片未读取到拍摄时间，请上传原图以保留 EXIF 信息"
                ));
            }
        }

        boolean passed = warnings.stream().noneMatch(w -> w.severity() == DefectSeverity.HARD);
        return new PrecheckResponse(passed, warnings);
    }

    public PageResult<CitizenPackageSummary> listCitizenPackages(
            Long citizenId,
            int page,
            int size,
            PackageStatus status,
            String reportedPlate
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));

        LambdaQueryWrapper<EvidencePackage> wrapper = new LambdaQueryWrapper<EvidencePackage>()
                .eq(EvidencePackage::getReporterId, citizenId);
        if (status != null) {
            wrapper.eq(EvidencePackage::getStatus, status.name());
        }
        if (reportedPlate != null && !reportedPlate.isBlank()) {
            String rawTrimmed = reportedPlate.trim();
            String normalized = PlateNormalizer.normalize(rawTrimmed);
            String escapedRaw = escapeLike(rawTrimmed);
            String escapedNormalized = escapeLike(normalized);
            wrapper.and(w -> {
                w.apply("reported_plate LIKE {0} ESCAPE '!'", "%" + escapedRaw + "%");
                if (!escapedNormalized.isEmpty()) {
                    w.or().apply("normalized_plate LIKE {0} ESCAPE '!'", "%" + escapedNormalized + "%");
                }
            });
        }
        wrapper.orderByDesc(EvidencePackage::getCreatedAt).orderByDesc(EvidencePackage::getId);

        Page<EvidencePackage> mpPage = evidencePackageMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<EvidencePackage> records = mpPage.getRecords();
        Map<Long, Integer> mediaCountMap = countMediaByPackages(records);

        List<CitizenPackageSummary> summaries = records.stream()
                .map(pkg -> new CitizenPackageSummary(
                        pkg.getId(),
                        pkg.getPackageNo(),
                        pkg.getReportedPlate(),
                        pkg.getDetectedPlate(),
                        pkg.getLocationText(),
                        pkg.getDistrictCode(),
                        PackageStatus.valueOf(pkg.getStatus()),
                        pkg.getStatusRemark(),
                        Boolean.TRUE.equals(pkg.getIsDuplicate()),
                        pkg.getDuplicateOfId(),
                        mediaCountMap.getOrDefault(pkg.getId(), 0),
                        pkg.getCreatedAt(),
                        pkg.getUpdatedAt()
                ))
                .toList();

        return new PageResult<>(summaries, mpPage.getTotal(), safePage, safeSize);
    }

    public CitizenPackageDetail getCitizenPackageDetail(Long packageId, AuthenticatedUser currentUser) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        if (!pkg.getReporterId().equals(currentUser.id())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权限查看他人举报的证据包详情");
        }

        List<EvidenceMedia> mediaEntities = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .eq(EvidenceMedia::getPackageId, packageId)
                        .orderByAsc(EvidenceMedia::getId)
        );
        List<CitizenMediaItem> mediaList = mediaEntities.stream()
                .map(m -> toCitizenMediaItem(m, currentUser))
                .toList();

        List<PreauditDefect> defectEntities = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>()
                        .eq(PreauditDefect::getPackageId, packageId)
                        .orderByAsc(PreauditDefect::getId)
        );
        List<CitizenDefectItem> defects = defectEntities.stream()
                .map(this::toCitizenDefectItem)
                .toList();

        PackageStatus pkgStatus = PackageStatus.valueOf(pkg.getStatus());
        String returnReason = resolveReturnReason(pkg, pkgStatus);

        return new CitizenPackageDetail(
                pkg.getId(),
                pkg.getPackageNo(),
                pkg.getReportedPlate(),
                pkg.getDetectedPlate(),
                pkg.getLocationText(),
                pkg.getDistrictCode(),
                pkg.getGpsLng(),
                pkg.getGpsLat(),
                pkg.getCaptureStartTime(),
                pkg.getCaptureEndTime(),
                pkg.getDescription(),
                pkgStatus,
                pkg.getStatusRemark(),
                Boolean.TRUE.equals(pkg.getIsDuplicate()),
                pkg.getDuplicateOfId(),
                returnReason,
                pkg.getCreatedAt(),
                pkg.getUpdatedAt(),
                mediaList,
                defects
        );
    }

    private String resolveReturnReason(EvidencePackage pkg, PackageStatus status) {
        if (status != PackageStatus.RETURNED_FOR_CORRECTION && status != PackageStatus.REJECTED) {
            return null;
        }
        PreauditOpinion opinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>()
                        .eq(PreauditOpinion::getPackageId, pkg.getId())
                        .last("LIMIT 1")
        );
        if (opinion != null) {
            if (opinion.getOfficerRevisedText() != null && !opinion.getOfficerRevisedText().isBlank()) {
                return opinion.getOfficerRevisedText();
            }
            if (opinion.getSummaryText() != null && !opinion.getSummaryText().isBlank()) {
                return opinion.getSummaryText();
            }
        }
        return pkg.getStatusRemark();
    }

    private CitizenMediaItem toCitizenMediaItem(EvidenceMedia media, AuthenticatedUser currentUser) {
        String ticket = mediaTicketProvider.issueTicket(media.getId(), currentUser.id(), currentUser.role());
        String accessUrl = "/api/v1/media/" + media.getId() + "?ticket=" + ticket;
        List<KeyframeItemDto> keyframes = List.of();
        if (media.getKeyframesJson() != null && !media.getKeyframesJson().isBlank()) {
            try {
                List<KeyframeRecord> parsed = jsonMapper.readValue(media.getKeyframesJson(), new TypeReference<>() {
                });
                keyframes = parsed.stream()
                        .map(kf -> new KeyframeItemDto(
                                kf.index(),
                                kf.timestampSec(),
                                "/api/v1/media/" + media.getId() + "/keyframes/" + kf.index() + "?ticket=" + ticket
                        ))
                        .toList();
            } catch (Exception ex) {
                log.debug("Failed to deserialize keyframes JSON for media {}", media.getId(), ex);
            }
        }
        return new CitizenMediaItem(
                media.getId(),
                MediaType.valueOf(media.getMediaType()),
                media.getOriginalFilename(),
                media.getMimeType(),
                media.getFileSize(),
                media.getWidth(),
                media.getHeight(),
                media.getDurationSec(),
                media.getExifCaptureTime(),
                accessUrl,
                keyframes
        );
    }

    private CitizenDefectItem toCitizenDefectItem(PreauditDefect defect) {
        DefectBboxItemDto bbox = null;
        if (defect.getBboxJson() != null && !defect.getBboxJson().isBlank()) {
            try {
                bbox = jsonMapper.readValue(defect.getBboxJson(), DefectBboxItemDto.class);
            } catch (Exception ex) {
                log.debug("Failed to deserialize defect bbox JSON for defect {}", defect.getId(), ex);
            }
        }
        return new CitizenDefectItem(
                defect.getId(),
                defect.getMediaId(),
                DefectCode.valueOf(defect.getDefectCode()),
                defect.getDefectName(),
                DefectSeverity.valueOf(defect.getSeverity()),
                defect.getDetailMessage(),
                bbox
        );
    }

    private Map<Long, Integer> countMediaByPackages(List<EvidencePackage> packages) {
        Map<Long, Integer> map = new HashMap<>();
        if (packages.isEmpty()) {
            return map;
        }
        List<Long> ids = packages.stream().map(EvidencePackage::getId).toList();
        List<EvidenceMedia> medias = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .select(EvidenceMedia::getPackageId)
                        .in(EvidenceMedia::getPackageId, ids)
        );
        for (EvidenceMedia m : medias) {
            map.merge(m.getPackageId(), 1, Integer::sum);
        }
        return map;
    }

    private String escapeLike(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        return input
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    private String sanitizeFilename(String originalFilename, String fallbackExt) {
        if (originalFilename == null || originalFilename.isBlank()) {
            return "evidence" + fallbackExt;
        }
        String name = originalFilename.replace('\\', '/');
        int idx = name.lastIndexOf('/');
        String base = idx >= 0 ? name.substring(idx + 1) : name;
        if (base.isBlank()) {
            return "evidence" + fallbackExt;
        }
        return base.length() > 255 ? base.substring(0, 255) : base;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String toJsonQuietly(Object obj) {
        try {
            return jsonMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            log.debug("Failed to serialize value to JSON", ex);
            return "[]";
        }
    }

    private record ValidatedUpload(
            String sanitizedFilename,
            byte[] bytes,
            MediaMagicValidator.DetectedMediaFormat detected,
            String sha256,
            ParsedMediaMetadata photoMeta
    ) {
    }

    private record PreparedMedia(
            String originalFilename,
            MediaMagicValidator.DetectedMediaFormat detected,
            String storageKey,
            long fileSize,
            String sha256,
            ParsedMediaMetadata meta
    ) {
    }
}
