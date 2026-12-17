package com.zhengshen.rule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.common.util.HaversineCalculator;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.media.ExifMetadataExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class ComplianceRuleEngine {

    public static final String RULE_R01 = "R01_PHOTO_MIN_COUNT";
    public static final String RULE_R02 = "R02_PHOTO_MIN_INTERVAL_SEC";
    public static final String RULE_R03 = "R03_VIDEO_MIN_DURATION_SEC";
    public static final String RULE_R04 = "R04_MAX_REPORT_DELAY_HOURS";
    public static final String RULE_R05 = "R05_EXIF_REQUIRED";
    public static final String RULE_R06 = "R06_GPS_MAX_DRIFT_METERS";
    public static final String RULE_R07 = "R07_DUPLICATE_WINDOW_MINUTES";

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final long FUTURE_CLOCK_SKEW_SECONDS = 60L;
    private static final Set<String> PREAUDIT_ACTIVE_STATUSES = Set.of(
            PackageStatus.UPLOADED.name(),
            PackageStatus.METADATA_PARSED.name(),
            PackageStatus.RULE_CHECKED.name(),
            PackageStatus.PREAUDIT_COMPLETED.name()
    );
    private static final Logger log = LoggerFactory.getLogger(ComplianceRuleEngine.class);

    private final EvidencePackageMapper evidencePackageMapper;
    private final EvidenceMediaMapper evidenceMediaMapper;
    private final PreauditDefectMapper preauditDefectMapper;
    private final RuleConfigCacheService ruleConfigCacheService;
    private final JsonMapper jsonMapper;

    public ComplianceRuleEngine(
            EvidencePackageMapper evidencePackageMapper,
            EvidenceMediaMapper evidenceMediaMapper,
            PreauditDefectMapper preauditDefectMapper,
            RuleConfigCacheService ruleConfigCacheService,
            JsonMapper jsonMapper
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.preauditDefectMapper = preauditDefectMapper;
        this.ruleConfigCacheService = ruleConfigCacheService;
        this.jsonMapper = jsonMapper;
    }

    @Transactional
    public List<PreauditDefect> evaluatePackage(Long packageId) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        LocalDateTime referenceNow = pkg.getCreatedAt() != null
                ? pkg.getCreatedAt()
                : LocalDateTime.now(SHANGHAI_ZONE);
        return evaluateLoadedPackage(pkg, referenceNow);
    }

    @Transactional
    public List<PreauditDefect> evaluatePackage(Long packageId, LocalDateTime serverNow) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        LocalDateTime referenceNow = serverNow != null
                ? serverNow
                : (pkg.getCreatedAt() != null ? pkg.getCreatedAt() : LocalDateTime.now(SHANGHAI_ZONE));
        return evaluateLoadedPackage(pkg, referenceNow);
    }

    private List<PreauditDefect> evaluateLoadedPackage(EvidencePackage pkg, LocalDateTime serverNow) {
        if (!PREAUDIT_ACTIVE_STATUSES.contains(pkg.getStatus())) {
            throw new BusinessException(
                    ErrorCode.STATE_CONFLICT,
                    "当前案件状态不允许执行规则校验: " + pkg.getStatus()
            );
        }
        Long packageId = pkg.getId();
        List<EvidenceMedia> mediaList = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .eq(EvidenceMedia::getPackageId, packageId)
                        .orderByAsc(EvidenceMedia::getId)
        );
        Map<String, RuleConfig> rules = ruleConfigCacheService.loadActiveRules();

        preauditDefectMapper.delete(
                new LambdaQueryWrapper<PreauditDefect>()
                        .eq(PreauditDefect::getPackageId, packageId)
                        .in(PreauditDefect::getSource, List.of(
                                DefectSource.RULE_ENGINE.name(),
                                DefectSource.METADATA.name()
                        ))
        );

        List<PreauditDefect> defects = evaluateRules(pkg, mediaList, rules, serverNow);
        for (PreauditDefect defect : defects) {
            preauditDefectMapper.insert(defect);
        }

        pkg.setStatus(PackageStatus.RULE_CHECKED.name());
        int rows = evidencePackageMapper.updateById(pkg);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.OPTIMISTIC_LOCK_FAILED, "规则校验落库并发冲突");
        }
        return defects;
    }

    public List<PreauditDefect> evaluateRules(
            EvidencePackage pkg,
            List<EvidenceMedia> mediaList,
            Map<String, RuleConfig> rules,
            LocalDateTime serverNow
    ) {
        List<PreauditDefect> defects = new ArrayList<>();
        List<EvidenceMedia> photos = new ArrayList<>();
        List<EvidenceMedia> videos = new ArrayList<>();
        for (EvidenceMedia media : mediaList) {
            if (MediaType.VIDEO.name().equals(media.getMediaType())) {
                videos.add(media);
            } else if (MediaType.PHOTO.name().equals(media.getMediaType())) {
                photos.add(media);
            } else {
                log.warn("Ignored media {} with unknown mediaType '{}' in package {}",
                        media.getId(), media.getMediaType(), pkg.getId());
            }
        }

        boolean r01Enabled = ruleConfigCacheService.isRuleEnabled(rules, RULE_R01, true);
        int r01MinCount = ruleConfigCacheService.getIntRuleValue(rules, RULE_R01, 2);
        boolean r02Enabled = ruleConfigCacheService.isRuleEnabled(rules, RULE_R02, true);
        double r02MinIntervalSec = ruleConfigCacheService.getDoubleRuleValue(rules, RULE_R02, 10.0);
        boolean r03Enabled = ruleConfigCacheService.isRuleEnabled(rules, RULE_R03, true);
        double r03MinDurationSec = ruleConfigCacheService.getDoubleRuleValue(rules, RULE_R03, 12.0);
        boolean r04Enabled = ruleConfigCacheService.isRuleEnabled(rules, RULE_R04, true);
        double r04MaxDelayHours = ruleConfigCacheService.getDoubleRuleValue(rules, RULE_R04, 72.0);
        boolean r05Enabled = ruleConfigCacheService.isRuleEnabled(rules, RULE_R05, true)
                && ruleConfigCacheService.getBooleanRuleValue(rules, RULE_R05, true);
        boolean r06Enabled = ruleConfigCacheService.isRuleEnabled(rules, RULE_R06, true);
        double r06MaxDriftMeters = ruleConfigCacheService.getDoubleRuleValue(rules, RULE_R06, 50.0);

        PhotoCheck photoCheck = evaluatePhotos(photos, r01Enabled, r01MinCount, r02Enabled, r02MinIntervalSec);
        VideoCheck videoCheck = evaluateVideos(videos, r03Enabled, r03MinDurationSec);

        if (photos.isEmpty() && videos.isEmpty()) {
            defects.add(buildDefect(
                    pkg.getId(),
                    null,
                    DefectCode.MEDIA_MODE_INVALID,
                    DefectSeverity.HARD,
                    "GA/T 832-2014 第4.2-4.4条",
                    "证据包未包含任何有效照片或视频文件"
            ));
        } else if (!photos.isEmpty() && videos.isEmpty()) {
            if (!photoCheck.countPassed()) {
                defects.add(buildR01Defect(pkg.getId(), rules, photos.size(), r01MinCount));
            }
            if (!photoCheck.intervalPassed()) {
                defects.add(buildR02Defect(pkg.getId(), rules, photoCheck, r02MinIntervalSec));
            }
        } else if (photos.isEmpty()) {
            if (!videoCheck.durationPassed()) {
                defects.add(buildR03Defect(pkg.getId(), rules, videoCheck, r03MinDurationSec));
            }
        } else {
            if (!videoCheck.durationPassed() && !(photoCheck.countPassed() && photoCheck.intervalPassed())) {
                if (!photoCheck.countPassed()) {
                    defects.add(buildR01Defect(pkg.getId(), rules, photos.size(), r01MinCount));
                }
                if (!photoCheck.intervalPassed()) {
                    defects.add(buildR02Defect(pkg.getId(), rules, photoCheck, r02MinIntervalSec));
                }
                defects.add(buildR03Defect(pkg.getId(), rules, videoCheck, r03MinDurationSec));
                defects.add(buildDefect(
                        pkg.getId(),
                        null,
                        DefectCode.MEDIA_MODE_INVALID,
                        DefectSeverity.HARD,
                        "GA/T 832-2014 第4.2-4.4条",
                        "混合证据包内照片组合与视频时长均未达到合规门槛"
                ));
            }
        }

        if (r05Enabled && !photos.isEmpty()) {
            List<EvidenceMedia> missingExifPhotos = photos.stream()
                    .filter(p -> p.getExifCaptureTime() == null)
                    .toList();
            if (!missingExifPhotos.isEmpty()) {
                defects.add(buildDefect(
                        pkg.getId(),
                        missingExifPhotos.getFirst().getId(),
                        DefectCode.R05_EXIF_TIME_MISSING,
                        ruleConfigCacheService.getRuleSeverity(rules, RULE_R05, DefectCode.R05_EXIF_TIME_MISSING.getDefaultSeverity()),
                        ruleConfigCacheService.getLegalBasis(rules, RULE_R05, "公安部令第157号 第二十三条"),
                        String.format(Locale.ROOT, "包内有 %d 张照片缺失原始 EXIF 拍摄时间", missingExifPhotos.size())
                ));
            }
        }

        for (EvidenceMedia photo : photos) {
            String software = detectEditingSoftware(photo.getExifRawJson());
            if (software != null) {
                defects.add(buildDefect(
                        pkg.getId(),
                        photo.getId(),
                        DefectCode.R05_SOFTWARE_EDITED,
                        DefectCode.R05_SOFTWARE_EDITED.getDefaultSeverity(),
                        ruleConfigCacheService.getLegalBasis(rules, RULE_R05, "公安部令第157号 第二十三条"),
                        "检测到图像包含截屏或编辑软件痕迹: " + software
                ));
            }
        }

        LocalDateTime futureThreshold = serverNow.plusSeconds(FUTURE_CLOCK_SKEW_SECONDS);
        EvidenceMedia futureMedia = mediaList.stream()
                .filter(m -> m.getExifCaptureTime() != null && m.getExifCaptureTime().isAfter(futureThreshold))
                .findFirst()
                .orElse(null);
        if (futureMedia != null) {
            defects.add(buildDefect(
                    pkg.getId(),
                    futureMedia.getId(),
                    DefectCode.R04_FUTURE_CAPTURE_TIME,
                    DefectCode.R04_FUTURE_CAPTURE_TIME.getDefaultSeverity(),
                    ruleConfigCacheService.getLegalBasis(rules, RULE_R04, "公安部令第157号 第二十二条"),
                    "检测到媒体拍摄时间晚于系统当前时间超过 60 秒容差"
            ));
        }

        if (r04Enabled) {
            LocalDateTime refEnd = pkg.getCaptureEndTime() != null ? pkg.getCaptureEndTime() : pkg.getCaptureStartTime();
            if (refEnd != null) {
                long delayMillis = Duration.between(refEnd, serverNow).toMillis();
                long maxDelayMillis = Math.round(r04MaxDelayHours * 3_600_000.0);
                if (delayMillis > maxDelayMillis) {
                    double delayHours = delayMillis / 3_600_000.0;
                    defects.add(buildDefect(
                            pkg.getId(),
                            null,
                            DefectCode.R04_REPORT_DELAY_EXCEEDED,
                            ruleConfigCacheService.getRuleSeverity(rules, RULE_R04, DefectCode.R04_REPORT_DELAY_EXCEEDED.getDefaultSeverity()),
                            ruleConfigCacheService.getLegalBasis(rules, RULE_R04, "公安部令第157号 第二十二条"),
                            String.format(Locale.ROOT, "拍摄完成距提交约 %.1f 小时，超过允许上限 %.0f 小时", delayHours, r04MaxDelayHours)
                    ));
                }
            }
        }

        boolean hasFormGps = isValidGps(pkg.getGpsLng(), pkg.getGpsLat());
        List<EvidenceMedia> gpsPhotos = photos.stream()
                .filter(p -> isValidGps(p.getExifGpsLng(), p.getExifGpsLat()))
                .toList();
        if (!hasFormGps && gpsPhotos.isEmpty()) {
            defects.add(buildDefect(
                    pkg.getId(),
                    null,
                    DefectCode.R06_GPS_MISSING,
                    DefectCode.R06_GPS_MISSING.getDefaultSeverity(),
                    ruleConfigCacheService.getLegalBasis(rules, RULE_R06, "GA/T 832-2014 第5.2条"),
                    "表单定位坐标与全部照片 EXIF 地理坐标均缺失"
            ));
        }

        if (r06Enabled && gpsPhotos.size() >= 2) {
            double maxDriftMeters = 0.0;
            for (int i = 0; i < gpsPhotos.size(); i++) {
                EvidenceMedia a = gpsPhotos.get(i);
                for (int j = i + 1; j < gpsPhotos.size(); j++) {
                    EvidenceMedia b = gpsPhotos.get(j);
                    double dist = HaversineCalculator.distanceMeters(
                            a.getExifGpsLat().doubleValue(),
                            a.getExifGpsLng().doubleValue(),
                            b.getExifGpsLat().doubleValue(),
                            b.getExifGpsLng().doubleValue()
                    );
                    if (dist > maxDriftMeters) {
                        maxDriftMeters = dist;
                    }
                }
            }
            if (maxDriftMeters > r06MaxDriftMeters) {
                defects.add(buildDefect(
                        pkg.getId(),
                        null,
                        DefectCode.R06_GPS_DRIFT_EXCEEDED,
                        ruleConfigCacheService.getRuleSeverity(rules, RULE_R06, DefectCode.R06_GPS_DRIFT_EXCEEDED.getDefaultSeverity()),
                        ruleConfigCacheService.getLegalBasis(rules, RULE_R06, "GA/T 832-2014 第5.2条"),
                        String.format(Locale.ROOT, "同包多图 EXIF GPS 最大空间偏移 %.1f 米，超过阈值 %.0f 米", maxDriftMeters, r06MaxDriftMeters)
                ));
            }
        }

        return defects;
    }

    private PhotoCheck evaluatePhotos(
            List<EvidenceMedia> photos,
            boolean r01Enabled,
            int r01MinCount,
            boolean r02Enabled,
            double r02MinIntervalSec
    ) {
        boolean countPassed = !r01Enabled || photos.size() >= r01MinCount;
        List<LocalDateTime> validTimes = photos.stream()
                .map(EvidenceMedia::getExifCaptureTime)
                .filter(t -> t != null)
                .sorted()
                .toList();

        if (!r02Enabled) {
            return new PhotoCheck(countPassed, true, validTimes.size(), null);
        }
        if (validTimes.size() < 2) {
            return new PhotoCheck(countPassed, false, validTimes.size(), null);
        }
        long diffMillis = Duration.between(validTimes.getFirst(), validTimes.getLast()).toMillis();
        double intervalSec = diffMillis / 1000.0;
        boolean intervalPassed = intervalSec > r02MinIntervalSec;
        return new PhotoCheck(countPassed, intervalPassed, validTimes.size(), intervalSec);
    }

    private VideoCheck evaluateVideos(List<EvidenceMedia> videos, boolean r03Enabled, double r03MinDurationSec) {
        if (!r03Enabled) {
            return new VideoCheck(true, null, null);
        }
        EvidenceMedia longest = videos.stream()
                .max(Comparator.comparing(
                        v -> v.getDurationSec() == null ? BigDecimal.ZERO : v.getDurationSec()
                ))
                .orElse(null);
        if (longest == null || longest.getDurationSec() == null) {
            return new VideoCheck(false, null, longest == null ? null : longest.getId());
        }
        double duration = longest.getDurationSec().doubleValue();
        return new VideoCheck(duration > r03MinDurationSec, duration, longest.getId());
    }

    private PreauditDefect buildR01Defect(Long packageId, Map<String, RuleConfig> rules, int actualCount, int minCount) {
        return buildDefect(
                packageId,
                null,
                DefectCode.R01_PHOTO_MIN_COUNT,
                ruleConfigCacheService.getRuleSeverity(rules, RULE_R01, DefectCode.R01_PHOTO_MIN_COUNT.getDefaultSeverity()),
                ruleConfigCacheService.getLegalBasis(rules, RULE_R01, "GA/T 832-2014 第4.2条"),
                String.format(Locale.ROOT, "当前照片数量 %d 张，少于规定最少张数 %d 张", actualCount, minCount)
        );
    }

    private PreauditDefect buildR02Defect(Long packageId, Map<String, RuleConfig> rules, PhotoCheck check, double minIntervalSec) {
        String message;
        if (check.validExifCount() < 2) {
            message = String.format(
                    Locale.ROOT,
                    "含有效原始 EXIF 拍摄时间的照片仅 %d 张（少于 2 张），无法满足首尾间隔严格大于 %.1f 秒要求",
                    check.validExifCount(),
                    minIntervalSec
            );
        } else {
            message = String.format(
                    Locale.ROOT,
                    "首尾有效 EXIF 拍摄时间间隔为 %.2f 秒，未达到严格大于 %.1f 秒的要求",
                    check.intervalSec(),
                    minIntervalSec
            );
        }
        return buildDefect(
                packageId,
                null,
                DefectCode.R02_PHOTO_MIN_INTERVAL_SEC,
                ruleConfigCacheService.getRuleSeverity(rules, RULE_R02, DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.getDefaultSeverity()),
                ruleConfigCacheService.getLegalBasis(rules, RULE_R02, "GA/T 832-2014 第4.3条"),
                message
        );
    }

    private PreauditDefect buildR03Defect(Long packageId, Map<String, RuleConfig> rules, VideoCheck check, double minDurationSec) {
        String message = check.maxDurationSec() == null
                ? String.format(Locale.ROOT, "未能解析到有效视频时长，未满足严格大于 %.1f 秒的要求", minDurationSec)
                : String.format(Locale.ROOT, "视频时长为 %.2f 秒，未达到严格大于 %.1f 秒的要求", check.maxDurationSec(), minDurationSec);
        return buildDefect(
                packageId,
                check.representativeMediaId(),
                DefectCode.R03_VIDEO_MIN_DURATION_SEC,
                ruleConfigCacheService.getRuleSeverity(rules, RULE_R03, DefectCode.R03_VIDEO_MIN_DURATION_SEC.getDefaultSeverity()),
                ruleConfigCacheService.getLegalBasis(rules, RULE_R03, "GA/T 832-2014 第4.4条"),
                message
        );
    }

    private PreauditDefect buildDefect(
            Long packageId,
            Long mediaId,
            DefectCode code,
            DefectSeverity severity,
            String ruleBasis,
            String detailMessage
    ) {
        PreauditDefect defect = new PreauditDefect();
        defect.setPackageId(packageId);
        defect.setMediaId(mediaId);
        defect.setDefectCode(code.name());
        defect.setDefectName(code.getDefaultName());
        defect.setSeverity(severity.name());
        defect.setSource(code.getSource().name());
        defect.setRuleBasis(ruleBasis);
        defect.setDetailMessage(detailMessage);
        return defect;
    }

    private String detectEditingSoftware(String exifRawJson) {
        if (exifRawJson == null || exifRawJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = jsonMapper.readTree(exifRawJson);
            String software = node.has("software") && !node.get("software").isNull()
                    ? node.get("software").asString()
                    : null;
            boolean flagged = node.has("softwareEdited") && node.get("softwareEdited").asBoolean(false);
            if (flagged || ExifMetadataExtractor.isEditingSoftware(software)) {
                return (software != null && !software.isBlank()) ? software : "编辑/截屏工具";
            }
        } catch (Exception ex) {
            log.debug("Failed to parse exifRawJson while checking editing software: {}", ex.getMessage());
        }
        return null;
    }

    private boolean isValidGps(BigDecimal lng, BigDecimal lat) {
        if (lng == null || lat == null) {
            return false;
        }
        return ExifMetadataExtractor.isValidGps(lng.doubleValue(), lat.doubleValue());
    }

    private record PhotoCheck(boolean countPassed, boolean intervalPassed, int validExifCount, Double intervalSec) {
    }

    private record VideoCheck(boolean durationPassed, Double maxDurationSec, Long representativeMediaId) {
    }
}
