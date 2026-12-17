package com.zhengshen.evidence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.util.HaversineCalculator;
import com.zhengshen.common.util.PlateNormalizer;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.media.ExifMetadataExtractor;
import com.zhengshen.rule.ComplianceRuleEngine;
import com.zhengshen.rule.RuleConfigCacheService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

@Service
public class DuplicateDetectionService {

    private static final double SPATIAL_DEDUP_METERS = 50.0;
    private static final double BOUNDING_BOX_DELTA_LAT = 0.001;
    private static final long TIME_WINDOW_SQL_BUFFER_SECONDS = 60L;
    private static final int LOCK_STRIPE_COUNT = 256;
    private static final Set<String> EXCLUDED_STATUSES = Set.of(
            PackageStatus.RETURNED_FOR_CORRECTION.name(),
            PackageStatus.REJECTED.name(),
            PackageStatus.DUPLICATE_BLOCKED.name()
    );

    private final EvidenceMediaMapper evidenceMediaMapper;
    private final EvidencePackageMapper evidencePackageMapper;
    private final RuleConfigCacheService ruleConfigCacheService;
    private final ReentrantLock[] lockStripes;

    public DuplicateDetectionService(
            EvidenceMediaMapper evidenceMediaMapper,
            EvidencePackageMapper evidencePackageMapper,
            RuleConfigCacheService ruleConfigCacheService
    ) {
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.evidencePackageMapper = evidencePackageMapper;
        this.ruleConfigCacheService = ruleConfigCacheService;
        this.lockStripes = new ReentrantLock[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            this.lockStripes[i] = new ReentrantLock();
        }
    }

    public record DuplicateCheckResult(boolean duplicate, Long duplicateOfId, String reason) {
        public static DuplicateCheckResult none() {
            return new DuplicateCheckResult(false, null, null);
        }

        public static DuplicateCheckResult matched(Long duplicateOfId, String reason) {
            return new DuplicateCheckResult(true, duplicateOfId, reason);
        }
    }

    public <T> T executeWithDedupLock(Collection<String> mediaHashes, String reportedPlate, Supplier<T> action) {
        TreeSet<Integer> stripeIndices = new TreeSet<>();
        if (mediaHashes != null) {
            for (String hash : mediaHashes) {
                if (hash != null && !hash.isBlank()) {
                    stripeIndices.add(Math.floorMod(("H:" + hash).hashCode(), LOCK_STRIPE_COUNT));
                }
            }
        }
        String normalizedPlate = PlateNormalizer.normalize(reportedPlate);
        if (!normalizedPlate.isEmpty()) {
            stripeIndices.add(Math.floorMod(("P:" + normalizedPlate).hashCode(), LOCK_STRIPE_COUNT));
        }
        if (stripeIndices.isEmpty()) {
            return action.get();
        }

        List<ReentrantLock> acquired = new ArrayList<>(stripeIndices.size());
        try {
            for (int index : stripeIndices) {
                ReentrantLock lock = lockStripes[index];
                lock.lock();
                acquired.add(lock);
            }
            return action.get();
        } finally {
            for (int i = acquired.size() - 1; i >= 0; i--) {
                acquired.get(i).unlock();
            }
        }
    }

    public DuplicateCheckResult detect(
            Collection<String> mediaHashes,
            String reportedPlate,
            BigDecimal gpsLng,
            BigDecimal gpsLat,
            LocalDateTime captureStartTime,
            LocalDateTime submissionTime
    ) {
        if (mediaHashes != null && !mediaHashes.isEmpty()) {
            List<EvidenceMedia> sameHashMedias = evidenceMediaMapper.selectList(
                    new LambdaQueryWrapper<EvidenceMedia>()
                            .select(EvidenceMedia::getId, EvidenceMedia::getPackageId)
                            .in(EvidenceMedia::getSha256Hash, mediaHashes)
                            .orderByAsc(EvidenceMedia::getId)
            );
            if (!sameHashMedias.isEmpty()) {
                Set<Long> pkgIds = new LinkedHashSet<>();
                for (EvidenceMedia matchedMedia : sameHashMedias) {
                    if (matchedMedia.getPackageId() != null) {
                        pkgIds.add(matchedMedia.getPackageId());
                    }
                }
                if (!pkgIds.isEmpty()) {
                    List<EvidencePackage> existingPkgs = evidencePackageMapper.selectList(
                            new LambdaQueryWrapper<EvidencePackage>()
                                    .select(EvidencePackage::getId, EvidencePackage::getPackageNo, EvidencePackage::getStatus)
                                    .in(EvidencePackage::getId, pkgIds)
                    );
                    Map<Long, EvidencePackage> pkgById = new HashMap<>(existingPkgs.size());
                    for (EvidencePackage pkg : existingPkgs) {
                        pkgById.put(pkg.getId(), pkg);
                    }
                    for (EvidenceMedia matchedMedia : sameHashMedias) {
                        EvidencePackage existingPkg = pkgById.get(matchedMedia.getPackageId());
                        if (existingPkg != null && !EXCLUDED_STATUSES.contains(existingPkg.getStatus())) {
                            return DuplicateCheckResult.matched(
                                    existingPkg.getId(),
                                    "检测到与已有案件(" + existingPkg.getPackageNo() + ")存在完全相同的媒体文件哈希，已自动拦截为重复提交"
                            );
                        }
                    }
                }
            }
        }

        Map<String, RuleConfig> rules = ruleConfigCacheService.loadActiveRules();
        boolean r07Enabled = ruleConfigCacheService.isRuleEnabled(rules, ComplianceRuleEngine.RULE_R07, true);
        if (!r07Enabled) {
            return DuplicateCheckResult.none();
        }
        if (gpsLng == null || gpsLat == null || !ExifMetadataExtractor.isValidGps(gpsLng.doubleValue(), gpsLat.doubleValue())) {
            return DuplicateCheckResult.none();
        }
        String normalizedPlate = PlateNormalizer.normalize(reportedPlate);
        if (normalizedPlate.isEmpty()) {
            return DuplicateCheckResult.none();
        }

        LocalDateTime currentRefTime = captureStartTime != null ? captureStartTime : submissionTime;
        if (currentRefTime == null) {
            return DuplicateCheckResult.none();
        }

        int windowMinutes = ruleConfigCacheService.getIntRuleValue(rules, ComplianceRuleEngine.RULE_R07, 30);
        long windowSeconds = Math.max(0, windowMinutes) * 60L;
        long windowMillis = windowSeconds * 1000L;

        double latVal = gpsLat.doubleValue();
        double lngVal = gpsLng.doubleValue();
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(latVal)));
        double deltaLng = Math.min(180.0, BOUNDING_BOX_DELTA_LAT / cosLat);
        BigDecimal minLat = BigDecimal.valueOf(Math.max(-90.0, latVal - BOUNDING_BOX_DELTA_LAT))
                .setScale(6, RoundingMode.FLOOR);
        BigDecimal maxLat = BigDecimal.valueOf(Math.min(90.0, latVal + BOUNDING_BOX_DELTA_LAT))
                .setScale(6, RoundingMode.CEILING);

        LocalDateTime timeStart = currentRefTime.minusSeconds(windowSeconds + TIME_WINDOW_SQL_BUFFER_SECONDS);
        LocalDateTime timeEnd = currentRefTime.plusSeconds(windowSeconds + TIME_WINDOW_SQL_BUFFER_SECONDS);

        LambdaQueryWrapper<EvidencePackage> candidateQuery = new LambdaQueryWrapper<EvidencePackage>()
                .select(
                        EvidencePackage::getId,
                        EvidencePackage::getPackageNo,
                        EvidencePackage::getReportedPlate,
                        EvidencePackage::getNormalizedPlate,
                        EvidencePackage::getGpsLng,
                        EvidencePackage::getGpsLat,
                        EvidencePackage::getCaptureStartTime,
                        EvidencePackage::getCreatedAt,
                        EvidencePackage::getStatus
                )
                .eq(EvidencePackage::getNormalizedPlate, normalizedPlate)
                .notIn(EvidencePackage::getStatus, EXCLUDED_STATUSES)
                .isNotNull(EvidencePackage::getGpsLng)
                .isNotNull(EvidencePackage::getGpsLat)
                .between(EvidencePackage::getGpsLat, minLat, maxLat);

        if (lngVal - deltaLng >= -180.0 && lngVal + deltaLng <= 180.0) {
            BigDecimal minLng = BigDecimal.valueOf(lngVal - deltaLng).setScale(6, RoundingMode.FLOOR);
            BigDecimal maxLng = BigDecimal.valueOf(lngVal + deltaLng).setScale(6, RoundingMode.CEILING);
            candidateQuery.between(EvidencePackage::getGpsLng, minLng, maxLng);
        }

        candidateQuery.and(w -> w
                        .between(EvidencePackage::getCaptureStartTime, timeStart, timeEnd)
                        .or(sub -> sub.isNull(EvidencePackage::getCaptureStartTime)
                                .between(EvidencePackage::getCreatedAt, timeStart, timeEnd)))
                .orderByDesc(EvidencePackage::getId);

        List<EvidencePackage> candidates = evidencePackageMapper.selectList(candidateQuery);

        for (EvidencePackage candidate : candidates) {
            if (!PlateNormalizer.equalsNormalized(candidate.getReportedPlate(), normalizedPlate)) {
                continue;
            }
            if (!ExifMetadataExtractor.isValidGps(candidate.getGpsLng().doubleValue(), candidate.getGpsLat().doubleValue())) {
                continue;
            }
            LocalDateTime candidateRefTime = candidate.getCaptureStartTime() != null
                    ? candidate.getCaptureStartTime()
                    : candidate.getCreatedAt();
            if (candidateRefTime == null) {
                continue;
            }
            long diffMillis = Math.abs(Duration.between(currentRefTime, candidateRefTime).toMillis());
            if (diffMillis > windowMillis) {
                continue;
            }
            double distMeters = HaversineCalculator.distanceMeters(
                    latVal,
                    lngVal,
                    candidate.getGpsLat().doubleValue(),
                    candidate.getGpsLng().doubleValue()
            );
            if (distMeters <= SPATIAL_DEDUP_METERS) {
                return DuplicateCheckResult.matched(
                        candidate.getId(),
                        "检测到同车牌在 " + windowMinutes + " 分钟且 50 米范围内已存在有效案件("
                                + candidate.getPackageNo() + ")，已自动拦截为重复提交"
                );
            }
        }

        return DuplicateCheckResult.none();
    }
}
