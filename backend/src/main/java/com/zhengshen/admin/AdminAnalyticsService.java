package com.zhengshen.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.admin.dto.AdminDtos.AnalyticsOverview;
import com.zhengshen.admin.dto.AdminDtos.DailyTrendItem;
import com.zhengshen.admin.dto.AdminDtos.DefectDistributionItem;
import com.zhengshen.admin.dto.AdminDtos.DistrictHeatmapItem;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.FinalDecision;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class AdminAnalyticsService {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final BigDecimal ZERO_TWO_SCALE = new BigDecimal("0.00");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final Set<String> QUEUED_OR_BEYOND_STATUSES = Set.of(
            PackageStatus.QUEUED.name(),
            PackageStatus.REVIEWING.name(),
            PackageStatus.ADOPTED.name(),
            PackageStatus.RETURNED_FOR_CORRECTION.name(),
            PackageStatus.REJECTED.name()
    );

    private final EvidencePackageMapper evidencePackageMapper;
    private final PreauditDefectMapper preauditDefectMapper;

    public AdminAnalyticsService(
            EvidencePackageMapper evidencePackageMapper,
            PreauditDefectMapper preauditDefectMapper
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.preauditDefectMapper = preauditDefectMapper;
    }

    public AnalyticsOverview getOverview(int days) {
        validateDays(days, 365);
        LocalDateTime windowStart = LocalDateTime.now(SHANGHAI_ZONE).minusDays(days);

        List<EvidencePackage> packages = evidencePackageMapper.selectList(
                new LambdaQueryWrapper<EvidencePackage>()
                        .select(
                                EvidencePackage::getStatus,
                                EvidencePackage::getIsDuplicate,
                                EvidencePackage::getAiDegraded,
                                EvidencePackage::getQueueTier,
                                EvidencePackage::getReviewValueScore
                        )
                        .ge(EvidencePackage::getCreatedAt, windowStart)
        );

        int totalPackages = packages.size();
        int queuedCount = 0;
        int reviewingCount = 0;
        int adoptedCount = 0;
        int returnedCount = 0;
        int rejectedCount = 0;
        int duplicateCount = 0;
        int failedCount = 0;
        int aiDegradedCount = 0;
        int highPriorityCount = 0;
        int minorDefectCount = 0;
        int proposedRejectCount = 0;

        BigDecimal scoreSum = BigDecimal.ZERO;
        int scoredCount = 0;

        for (EvidencePackage p : packages) {
            String status = p.getStatus();
            if (PackageStatus.QUEUED.name().equals(status)) {
                queuedCount++;
            } else if (PackageStatus.REVIEWING.name().equals(status)) {
                reviewingCount++;
            } else if (PackageStatus.ADOPTED.name().equals(status)) {
                adoptedCount++;
            } else if (PackageStatus.RETURNED_FOR_CORRECTION.name().equals(status)) {
                returnedCount++;
            } else if (PackageStatus.REJECTED.name().equals(status)) {
                rejectedCount++;
            } else if (PackageStatus.PREAUDIT_FAILED.name().equals(status)) {
                failedCount++;
            }

            if (Boolean.TRUE.equals(p.getIsDuplicate()) || PackageStatus.DUPLICATE_BLOCKED.name().equals(status)) {
                duplicateCount++;
            }
            if (Boolean.TRUE.equals(p.getAiDegraded())) {
                aiDegradedCount++;
            }

            if (QueueTier.HIGH_PRIORITY.name().equals(p.getQueueTier())) {
                highPriorityCount++;
            } else if (QueueTier.MINOR_DEFECT_CHECK.name().equals(p.getQueueTier())) {
                minorDefectCount++;
            } else if (QueueTier.PROPOSED_REJECT.name().equals(p.getQueueTier())) {
                proposedRejectCount++;
            }

            if (p.getReviewValueScore() != null) {
                scoreSum = scoreSum.add(p.getReviewValueScore());
                scoredCount++;
            }
        }

        int signedCount = adoptedCount + returnedCount + rejectedCount;
        BigDecimal avgReviewValueScore = scoredCount == 0
                ? ZERO_TWO_SCALE
                : scoreSum.divide(BigDecimal.valueOf(scoredCount), 2, RoundingMode.HALF_UP);
        BigDecimal adoptRate = signedCount == 0
                ? ZERO_TWO_SCALE
                : BigDecimal.valueOf(adoptedCount)
                        .multiply(HUNDRED)
                        .divide(BigDecimal.valueOf(signedCount), 2, RoundingMode.HALF_UP);

        return new AnalyticsOverview(
                totalPackages,
                queuedCount,
                reviewingCount,
                signedCount,
                adoptedCount,
                returnedCount,
                rejectedCount,
                duplicateCount,
                failedCount,
                aiDegradedCount,
                avgReviewValueScore,
                adoptRate,
                highPriorityCount,
                minorDefectCount,
                proposedRejectCount
        );
    }

    public List<DefectDistributionItem> getDefectDistribution(int days) {
        validateDays(days, 365);
        LocalDateTime windowStart = LocalDateTime.now(SHANGHAI_ZONE).minusDays(days);

        List<PreauditDefect> defects = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>()
                        .select(PreauditDefect::getDefectCode)
                        .ge(PreauditDefect::getCreatedAt, windowStart)
        );
        if (defects.isEmpty()) {
            return List.of();
        }

        Map<DefectCode, Integer> counts = new EnumMap<>(DefectCode.class);
        int totalDefects = 0;
        for (PreauditDefect d : defects) {
            if (d.getDefectCode() == null || d.getDefectCode().isBlank()) {
                continue;
            }
            DefectCode code;
            try {
                code = DefectCode.valueOf(d.getDefectCode().trim());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            counts.merge(code, 1, Integer::sum);
            totalDefects++;
        }
        if (totalDefects == 0) {
            return List.of();
        }

        List<DefectDistributionItem> result = new ArrayList<>(counts.size());
        for (Map.Entry<DefectCode, Integer> entry : counts.entrySet()) {
            DefectCode code = entry.getKey();
            int count = entry.getValue();
            BigDecimal ratio = BigDecimal.valueOf(count)
                    .multiply(HUNDRED)
                    .divide(BigDecimal.valueOf(totalDefects), 2, RoundingMode.HALF_UP);
            result.add(new DefectDistributionItem(
                    code,
                    code.getDefaultName(),
                    code.getDefaultSeverity(),
                    code.getSource(),
                    count,
                    ratio
            ));
        }

        result.sort(Comparator.comparingInt(DefectDistributionItem::count).reversed()
                .thenComparing(item -> item.defectCode().name()));
        return result;
    }

    public List<DistrictHeatmapItem> getDistrictHeatmap(int days) {
        validateDays(days, 365);
        LocalDateTime windowStart = LocalDateTime.now(SHANGHAI_ZONE).minusDays(days);

        List<EvidencePackage> packages = evidencePackageMapper.selectList(
                new LambdaQueryWrapper<EvidencePackage>()
                        .select(
                                EvidencePackage::getDistrictCode,
                                EvidencePackage::getStatus,
                                EvidencePackage::getIsDuplicate,
                                EvidencePackage::getQueueTier,
                                EvidencePackage::getReviewValueScore
                        )
                        .ge(EvidencePackage::getCreatedAt, windowStart)
        );
        if (packages.isEmpty()) {
            return List.of();
        }

        Map<String, DistrictBucket> buckets = new HashMap<>();
        for (EvidencePackage p : packages) {
            String district = (p.getDistrictCode() == null || p.getDistrictCode().isBlank())
                    ? "UNKNOWN"
                    : p.getDistrictCode().trim();
            DistrictBucket b = buckets.computeIfAbsent(district, DistrictBucket::new);
            b.packageCount++;
            boolean duplicate = Boolean.TRUE.equals(p.getIsDuplicate())
                    || PackageStatus.DUPLICATE_BLOCKED.name().equals(p.getStatus());
            if (!duplicate) {
                b.validCount++;
            }
            if (QueueTier.HIGH_PRIORITY.name().equals(p.getQueueTier())) {
                b.highPriorityCount++;
            }
            if (p.getReviewValueScore() != null) {
                b.scoreSum = b.scoreSum.add(p.getReviewValueScore());
                b.scoredCount++;
            }
        }

        List<DistrictHeatmapItem> result = new ArrayList<>(buckets.size());
        for (DistrictBucket b : buckets.values()) {
            BigDecimal avgScore = b.scoredCount == 0
                    ? ZERO_TWO_SCALE
                    : b.scoreSum.divide(BigDecimal.valueOf(b.scoredCount), 2, RoundingMode.HALF_UP);
            result.add(new DistrictHeatmapItem(
                    b.districtCode,
                    b.packageCount,
                    b.validCount,
                    b.highPriorityCount,
                    avgScore
            ));
        }

        result.sort(Comparator.comparingInt(DistrictHeatmapItem::packageCount).reversed()
                .thenComparing(DistrictHeatmapItem::districtCode));
        return result;
    }

    public List<DailyTrendItem> getDailyTrend(int days) {
        validateDays(days, 90);
        LocalDate today = LocalDate.now(SHANGHAI_ZONE);
        LocalDate startDate = today.minusDays(days - 1L);
        LocalDateTime startDateTime = startDate.atStartOfDay();

        Map<LocalDate, DailyBucket> dailyMap = new LinkedHashMap<>();
        for (int i = 0; i < days; i++) {
            LocalDate d = startDate.plusDays(i);
            dailyMap.put(d, new DailyBucket(d));
        }

        List<EvidencePackage> packages = evidencePackageMapper.selectList(
                new LambdaQueryWrapper<EvidencePackage>()
                        .select(
                                EvidencePackage::getCreatedAt,
                                EvidencePackage::getSignedAt,
                                EvidencePackage::getQueueTier,
                                EvidencePackage::getStatus,
                                EvidencePackage::getFinalDecision
                        )
                        .ge(EvidencePackage::getCreatedAt, startDateTime)
                        .or()
                        .ge(EvidencePackage::getSignedAt, startDateTime)
        );

        for (EvidencePackage p : packages) {
            if (p.getCreatedAt() != null) {
                DailyBucket createdBucket = dailyMap.get(p.getCreatedAt().toLocalDate());
                if (createdBucket != null) {
                    createdBucket.uploadedCount++;
                    if (p.getQueueTier() != null || QUEUED_OR_BEYOND_STATUSES.contains(p.getStatus())) {
                        createdBucket.queuedCount++;
                    }
                }
            }
            if (p.getSignedAt() != null) {
                DailyBucket signedBucket = dailyMap.get(p.getSignedAt().toLocalDate());
                if (signedBucket != null) {
                    signedBucket.signedCount++;
                    if (FinalDecision.ADOPTED.name().equals(p.getFinalDecision())) {
                        signedBucket.adoptedCount++;
                    } else if (FinalDecision.RETURNED_FOR_CORRECTION.name().equals(p.getFinalDecision())) {
                        signedBucket.returnedCount++;
                    } else if (FinalDecision.REJECTED.name().equals(p.getFinalDecision())) {
                        signedBucket.rejectedCount++;
                    }
                }
            }
        }

        List<DailyTrendItem> items = new ArrayList<>(dailyMap.size());
        for (DailyBucket b : dailyMap.values()) {
            items.add(new DailyTrendItem(
                    b.date.format(DATE_FORMATTER),
                    b.uploadedCount,
                    b.queuedCount,
                    b.signedCount,
                    b.adoptedCount,
                    b.returnedCount,
                    b.rejectedCount
            ));
        }
        return items;
    }

    private void validateDays(int days, int maxDays) {
        if (days < 1 || days > maxDays) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "统计天数须在 1 至 " + maxDays + " 天之间");
        }
    }

    private static final class DistrictBucket {
        final String districtCode;
        int packageCount;
        int validCount;
        int highPriorityCount;
        BigDecimal scoreSum = BigDecimal.ZERO;
        int scoredCount;

        DistrictBucket(String districtCode) {
            this.districtCode = districtCode;
        }
    }

    private static final class DailyBucket {
        final LocalDate date;
        int uploadedCount;
        int queuedCount;
        int signedCount;
        int adoptedCount;
        int returnedCount;
        int rejectedCount;

        DailyBucket(LocalDate date) {
            this.date = date;
        }
    }
}
