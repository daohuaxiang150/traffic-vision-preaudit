package com.zhengshen.scoring;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.media.ExifMetadataExtractor;
import com.zhengshen.scoring.ScoringWeightCacheService.ScoringWeightsSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class ReviewScoringService {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal HUNDRED = new BigDecimal("100.00");
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final BigDecimal DEGRADED_VISION_SCORE = new BigDecimal("50.00");
    private static final List<String> PREAUDIT_ACTIVE_STATUSES = List.of(
            PackageStatus.UPLOADED.name(),
            PackageStatus.METADATA_PARSED.name(),
            PackageStatus.RULE_CHECKED.name(),
            PackageStatus.PREAUDIT_COMPLETED.name()
    );

    private final EvidencePackageMapper evidencePackageMapper;
    private final EvidenceMediaMapper evidenceMediaMapper;
    private final PreauditDefectMapper preauditDefectMapper;
    private final ScoringWeightCacheService scoringWeightCacheService;

    public ReviewScoringService(
            EvidencePackageMapper evidencePackageMapper,
            EvidenceMediaMapper evidenceMediaMapper,
            PreauditDefectMapper preauditDefectMapper,
            ScoringWeightCacheService scoringWeightCacheService
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.preauditDefectMapper = preauditDefectMapper;
        this.scoringWeightCacheService = scoringWeightCacheService;
    }

    public record ScoringOutcome(
            BigDecimal completenessScore,
            BigDecimal defectPenalty,
            BigDecimal visionConfidence,
            BigDecimal hotspotScore,
            BigDecimal reviewValueScore,
            QueueTier queueTier,
            SystemSuggestion systemSuggestion,
            int hardCount,
            int riskCount,
            int softCount
    ) {
    }

    @Transactional
    public EvidencePackage scoreAndRoutePackage(Long packageId) {
        return scoreAndRoutePackage(packageId, LocalDateTime.now(SHANGHAI_ZONE));
    }

    @Transactional
    public EvidencePackage scoreAndRoutePackage(Long packageId, LocalDateTime serverNow) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        if (!PREAUDIT_ACTIVE_STATUSES.contains(pkg.getStatus())) {
            return null;
        }

        List<EvidenceMedia> mediaList = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .select(
                                EvidenceMedia::getId,
                                EvidenceMedia::getExifCaptureTime,
                                EvidenceMedia::getExifGpsLng,
                                EvidenceMedia::getExifGpsLat
                        )
                        .eq(EvidenceMedia::getPackageId, packageId)
                        .orderByAsc(EvidenceMedia::getId)
        );
        List<PreauditDefect> defects = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>()
                        .select(
                                PreauditDefect::getId,
                                PreauditDefect::getDefectCode,
                                PreauditDefect::getSeverity
                        )
                        .eq(PreauditDefect::getPackageId, packageId)
                        .orderByAsc(PreauditDefect::getId)
        );

        long recentValidCount = 0L;
        if (pkg.getDistrictCode() != null && !pkg.getDistrictCode().isBlank()) {
            LocalDateTime sevenDaysAgo = serverNow.minusDays(7);
            List<EvidencePackage> recentIds = evidencePackageMapper.selectList(
                    new LambdaQueryWrapper<EvidencePackage>()
                            .select(EvidencePackage::getId)
                            .eq(EvidencePackage::getDistrictCode, pkg.getDistrictCode().trim())
                            .eq(EvidencePackage::getIsDuplicate, false)
                            .ne(EvidencePackage::getId, pkg.getId())
                            .ge(EvidencePackage::getCreatedAt, sevenDaysAgo)
                            .last("LIMIT 20")
            );
            recentValidCount = recentIds == null ? 0L : recentIds.size();
        }

        ScoringWeightsSnapshot weights = scoringWeightCacheService.loadActiveWeights();
        ScoringOutcome outcome = calculateScore(pkg, mediaList, defects, recentValidCount, weights);

        EvidencePackage updateEntity = new EvidencePackage();
        updateEntity.setId(pkg.getId());
        updateEntity.setCompletenessScore(outcome.completenessScore());
        updateEntity.setDefectPenalty(outcome.defectPenalty());
        updateEntity.setVisionConfidence(outcome.visionConfidence());
        updateEntity.setHotspotScore(outcome.hotspotScore());
        updateEntity.setReviewValueScore(outcome.reviewValueScore());
        updateEntity.setQueueTier(outcome.queueTier().name());
        updateEntity.setSystemSuggestion(outcome.systemSuggestion().name());
        updateEntity.setStatus(PackageStatus.QUEUED.name());
        updateEntity.setVersion(pkg.getVersion());

        int rows = evidencePackageMapper.update(
                updateEntity,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, pkg.getId())
                        .in(EvidencePackage::getStatus, PREAUDIT_ACTIVE_STATUSES)
        );
        if (rows == 0) {
            return null;
        }
        return evidencePackageMapper.selectById(pkg.getId());
    }

    public ScoringOutcome calculateScore(
            EvidencePackage pkg,
            List<EvidenceMedia> mediaList,
            List<PreauditDefect> defects,
            long districtRecentValidCount,
            ScoringWeightsSnapshot weights
    ) {
        Set<String> defectCodes = new HashSet<>();
        int hardCount = 0;
        int riskCount = 0;
        int softCount = 0;

        if (defects != null) {
            for (PreauditDefect d : defects) {
                if (d.getDefectCode() != null) {
                    defectCodes.add(d.getDefectCode());
                }
                if (DefectSeverity.HARD.name().equals(d.getSeverity())) {
                    hardCount++;
                } else if (DefectSeverity.RISK.name().equals(d.getSeverity())) {
                    riskCount++;
                } else if (DefectSeverity.SOFT.name().equals(d.getSeverity())) {
                    softCount++;
                }
            }
        }

        BigDecimal mediaItemScore = (!defectCodes.contains(DefectCode.R01_PHOTO_MIN_COUNT.name())
                && !defectCodes.contains(DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name())
                && !defectCodes.contains(DefectCode.R03_VIDEO_MIN_DURATION_SEC.name())
                && !defectCodes.contains(DefectCode.MEDIA_MODE_INVALID.name()))
                ? new BigDecimal("40.00")
                : ZERO;

        boolean hasCaptureTime = pkg.getCaptureStartTime() != null
                || pkg.getCaptureEndTime() != null
                || (mediaList != null && mediaList.stream().anyMatch(m -> m.getExifCaptureTime() != null));
        BigDecimal timeItemScore = (hasCaptureTime
                && !defectCodes.contains(DefectCode.R05_EXIF_TIME_MISSING.name())
                && !defectCodes.contains(DefectCode.R04_FUTURE_CAPTURE_TIME.name()))
                ? new BigDecimal("20.00")
                : ZERO;

        boolean hasValidGps = isValidGps(pkg.getGpsLng(), pkg.getGpsLat())
                || (mediaList != null && mediaList.stream().anyMatch(m -> isValidGps(m.getExifGpsLng(), m.getExifGpsLat())));
        BigDecimal gpsItemScore = (hasValidGps
                && !defectCodes.contains(DefectCode.R06_GPS_MISSING.name())
                && !defectCodes.contains(DefectCode.R06_GPS_DRIFT_EXCEEDED.name()))
                ? new BigDecimal("20.00")
                : ZERO;

        BigDecimal visionElementsScore;
        boolean degraded = Boolean.TRUE.equals(pkg.getAiDegraded());
        if (degraded) {
            visionElementsScore = new BigDecimal("10.00");
        } else {
            BigDecimal plateVisible = (pkg.getDetectedPlate() != null
                    && !pkg.getDetectedPlate().isBlank()
                    && !defectCodes.contains(DefectCode.VISION_PLATE_UNCLEAR.name()))
                    ? new BigDecimal("10.00")
                    : ZERO;
            BigDecimal referenceVisible = !defectCodes.contains(DefectCode.VISION_REFERENCE_MISSING.name())
                    ? new BigDecimal("10.00")
                    : ZERO;
            visionElementsScore = plateVisible.add(referenceVisible);
        }

        BigDecimal completenessScore = clamp0To100(
                mediaItemScore.add(timeItemScore).add(gpsItemScore).add(visionElementsScore)
        ).setScale(2, RoundingMode.HALF_UP);

        int rawPenalty = Math.min(100, 45 * hardCount + 25 * riskCount + 12 * softCount);
        BigDecimal defectPenalty = BigDecimal.valueOf(rawPenalty).setScale(2, RoundingMode.HALF_UP);

        BigDecimal visionConfidence;
        if (degraded) {
            visionConfidence = DEGRADED_VISION_SCORE;
        } else if (pkg.getVisionConfidence() == null) {
            visionConfidence = DEGRADED_VISION_SCORE;
        } else {
            visionConfidence = clamp0To100(pkg.getVisionConfidence()).setScale(2, RoundingMode.HALF_UP);
        }

        BigDecimal hotspotScore;
        if (pkg.getDistrictCode() == null || pkg.getDistrictCode().isBlank()) {
            hotspotScore = new BigDecimal("20.00");
        } else {
            long cappedN = Math.max(0L, Math.min(20L, districtRecentValidCount));
            hotspotScore = BigDecimal.valueOf(Math.min(100L, 20L + 4L * cappedN)).setScale(2, RoundingMode.HALF_UP);
        }

        ScoringWeightsSnapshot effectiveWeights = weights != null ? weights : ScoringWeightsSnapshot.defaults();
        BigDecimal defectReward = HUNDRED.subtract(defectPenalty);
        BigDecimal rawS = effectiveWeights.wCompleteness().multiply(completenessScore)
                .add(effectiveWeights.wDefect().multiply(defectReward))
                .add(effectiveWeights.wVision().multiply(visionConfidence))
                .add(effectiveWeights.wHotspot().multiply(hotspotScore));
        BigDecimal reviewValueScore = clamp0To100(rawS).setScale(2, RoundingMode.HALF_UP);

        QueueTier queueTier;
        SystemSuggestion systemSuggestion;
        if (hardCount > 0 || reviewValueScore.compareTo(effectiveWeights.tierMinorMin()) < 0) {
            queueTier = QueueTier.PROPOSED_REJECT;
            systemSuggestion = SystemSuggestion.SUGGEST_RETURN;
        } else if (hardCount == 0
                && riskCount == 0
                && softCount == 0
                && reviewValueScore.compareTo(effectiveWeights.tierHighMin()) >= 0) {
            queueTier = QueueTier.HIGH_PRIORITY;
            systemSuggestion = SystemSuggestion.SUGGEST_PRIORITY_REVIEW;
        } else {
            queueTier = QueueTier.MINOR_DEFECT_CHECK;
            systemSuggestion = SystemSuggestion.SUGGEST_FOCUSED_CHECK;
        }

        return new ScoringOutcome(
                completenessScore,
                defectPenalty,
                visionConfidence,
                hotspotScore,
                reviewValueScore,
                queueTier,
                systemSuggestion,
                hardCount,
                riskCount,
                softCount
        );
    }

    private BigDecimal clamp0To100(BigDecimal val) {
        if (val.compareTo(ZERO) < 0) {
            return ZERO;
        }
        if (val.compareTo(HUNDRED) > 0) {
            return HUNDRED;
        }
        return val;
    }

    private boolean isValidGps(BigDecimal lng, BigDecimal lat) {
        if (lng == null || lat == null) {
            return false;
        }
        return ExifMetadataExtractor.isValidGps(lng.doubleValue(), lat.doubleValue());
    }
}
