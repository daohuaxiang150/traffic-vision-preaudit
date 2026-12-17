package com.zhengshen.queue;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.ReviewAction;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.common.enums.UserRole;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.common.util.PlateNormalizer;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.ReviewSignoffLog;
import com.zhengshen.entity.SysUser;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.ReviewSignoffLogMapper;
import com.zhengshen.mapper.SysUserMapper;
import com.zhengshen.queue.dto.QueueDtos.QueueClaimResponse;
import com.zhengshen.queue.dto.QueueDtos.QueuePackageItem;
import com.zhengshen.queue.dto.QueueDtos.QueueReleaseResponse;
import com.zhengshen.security.AuthenticatedUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class PriorityQueueService {

    public static final String REDIS_QUEUE_PREFIX = "zhengshen:queue:";
    public static final String REDIS_CLAIM_LOCK_PREFIX = "zhengshen:lock:claim:";
    public static final long CLAIM_TIMEOUT_MINUTES = 30L;

    private static final String REDIS_QUEUE_REBUILD_LOCK_PREFIX = "zhengshen:lock:queue-rebuild:";
    private static final BigDecimal MAX_REVIEW_SCORE = new BigDecimal("100");
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Duration CLAIM_LOCK_TTL = Duration.ofSeconds(10);
    private static final Duration REBUILD_LOCK_TTL = Duration.ofSeconds(15);
    private static final int MAX_TIE_BUCKET_EXPANSION = 500;
    private static final Comparator<EvidencePackage> QUEUE_PACKAGE_ORDER = Comparator
            .comparing(EvidencePackage::getReviewValueScore, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(EvidencePackage::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(EvidencePackage::getId, Comparator.nullsLast(Comparator.naturalOrder()));
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );
    private static final DefaultRedisScript<Long> ENQUEUE_SCRIPT = new DefaultRedisScript<>(
            "redis.call('zrem', KEYS[1], ARGV[1]); "
                    + "redis.call('zrem', KEYS[2], ARGV[1]); "
                    + "redis.call('zrem', KEYS[3], ARGV[1]); "
                    + "return redis.call('zadd', KEYS[4], tonumber(ARGV[2]), ARGV[1])",
            Long.class
    );
    private static final DefaultRedisScript<Long> REMOVE_ALL_TIERS_SCRIPT = new DefaultRedisScript<>(
            "local n = 0; "
                    + "n = n + redis.call('zrem', KEYS[1], ARGV[1]); "
                    + "n = n + redis.call('zrem', KEYS[2], ARGV[1]); "
                    + "n = n + redis.call('zrem', KEYS[3], ARGV[1]); "
                    + "return n",
            Long.class
    );
    private static final Logger log = LoggerFactory.getLogger(PriorityQueueService.class);

    private final EvidencePackageMapper evidencePackageMapper;
    private final EvidenceMediaMapper evidenceMediaMapper;
    private final PreauditDefectMapper preauditDefectMapper;
    private final ReviewSignoffLogMapper reviewSignoffLogMapper;
    private final SysUserMapper sysUserMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final TransactionTemplate transactionTemplate;

    public PriorityQueueService(
            EvidencePackageMapper evidencePackageMapper,
            EvidenceMediaMapper evidenceMediaMapper,
            PreauditDefectMapper preauditDefectMapper,
            ReviewSignoffLogMapper reviewSignoffLogMapper,
            SysUserMapper sysUserMapper,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            PlatformTransactionManager transactionManager
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.preauditDefectMapper = preauditDefectMapper;
        this.reviewSignoffLogMapper = reviewSignoffLogMapper;
        this.sysUserMapper = sysUserMapper;
        this.stringRedisTemplate = redisTemplateProvider.getIfAvailable();
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public static String queueKey(QueueTier tier) {
        return REDIS_QUEUE_PREFIX + tier.name();
    }

    public static double computeZSetScore(BigDecimal reviewValueScore, LocalDateTime createdAt) {
        BigDecimal clamped = reviewValueScore == null ? BigDecimal.ZERO : reviewValueScore;
        if (clamped.compareTo(BigDecimal.ZERO) < 0) {
            clamped = BigDecimal.ZERO;
        } else if (clamped.compareTo(MAX_REVIEW_SCORE) > 0) {
            clamped = MAX_REVIEW_SCORE;
        }
        long scaledScore = clamped.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValue();
        long createdEpochSec = createdAt == null ? 0L : createdAt.atZone(SHANGHAI_ZONE).toEpochSecond();
        long composite = scaledScore * 10_000_000_000L + (4_000_000_000L - createdEpochSec);
        return (double) composite;
    }

    public void enqueue(EvidencePackage pkg) {
        if (pkg == null || pkg.getId() == null || pkg.getQueueTier() == null || stringRedisTemplate == null) {
            return;
        }
        QueueTier targetTier;
        try {
            targetTier = QueueTier.valueOf(pkg.getQueueTier());
        } catch (IllegalArgumentException ex) {
            return;
        }
        String member = String.valueOf(pkg.getId());
        double score = computeZSetScore(pkg.getReviewValueScore(), pkg.getCreatedAt());
        String scoreArg = BigDecimal.valueOf(score).toPlainString();
        List<String> keys = List.of(
                queueKey(QueueTier.HIGH_PRIORITY),
                queueKey(QueueTier.MINOR_DEFECT_CHECK),
                queueKey(QueueTier.PROPOSED_REJECT),
                queueKey(targetTier)
        );
        try {
            stringRedisTemplate.execute(ENQUEUE_SCRIPT, keys, member, scoreArg);
        } catch (Exception ex) {
            log.warn("Redis unavailable during queue enqueue for package {}: {}", pkg.getId(), ex.getMessage());
        }
    }

    public void removeFromAllTiers(Long packageId) {
        if (packageId == null || stringRedisTemplate == null) {
            return;
        }
        String member = String.valueOf(packageId);
        List<String> keys = List.of(
                queueKey(QueueTier.HIGH_PRIORITY),
                queueKey(QueueTier.MINOR_DEFECT_CHECK),
                queueKey(QueueTier.PROPOSED_REJECT)
        );
        try {
            stringRedisTemplate.execute(REMOVE_ALL_TIERS_SCRIPT, keys, member);
        } catch (Exception ex) {
            log.debug("Redis unavailable during cross-tier ZREM for package {}: {}", packageId, ex.getMessage());
        }
    }

    public PageResult<QueuePackageItem> listQueue(
            QueueTier tier,
            String statusParam,
            String districtCode,
            String plate,
            boolean onlyMine,
            int page,
            int size,
            AuthenticatedUser currentUser
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));

        PackageStatus filterStatus = null;
        if (statusParam != null && !statusParam.isBlank()) {
            String normalizedStatus = statusParam.trim();
            if ("QUEUED".equals(normalizedStatus)) {
                filterStatus = PackageStatus.QUEUED;
            } else if ("REVIEWING".equals(normalizedStatus)) {
                filterStatus = PackageStatus.REVIEWING;
            } else {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "队列状态筛选仅支持 QUEUED 或 REVIEWING");
            }
        }

        boolean hasExtraFilter = onlyMine
                || (districtCode != null && !districtCode.isBlank())
                || (plate != null && !plate.isBlank());

        if (tier != null && !hasExtraFilter && (filterStatus == null || filterStatus == PackageStatus.QUEUED)) {
            PageResult<QueuePackageItem> redisResult = tryReadQueueFromRedis(tier, filterStatus, safePage, safeSize);
            if (redisResult != null) {
                return redisResult;
            }
        }

        return queryQueueFromDb(tier, filterStatus, districtCode, plate, onlyMine, safePage, safeSize, currentUser);
    }

    public QueueClaimResponse claimPackage(Long packageId, AuthenticatedUser currentUser, String clientIp) {
        SysUser officer = requireActiveOfficerWithBadge(currentUser);
        String lockKey = REDIS_CLAIM_LOCK_PREFIX + packageId;
        String lockToken = UUID.randomUUID().toString();
        boolean redisLockAcquired = false;

        if (stringRedisTemplate != null) {
            try {
                Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, CLAIM_LOCK_TTL);
                if (Boolean.FALSE.equals(locked)) {
                    throw new BusinessException(ErrorCode.STATE_CONFLICT, "该案件正在被其他民警领取，请刷新重试");
                }
                redisLockAcquired = Boolean.TRUE.equals(locked);
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ex) {
                log.debug("Redis unavailable during claim lock for package {}, degrading to DB optimistic lock: {}",
                        packageId, ex.getMessage());
            }
        }

        try {
            QueueClaimResponse claimed = transactionTemplate.execute(status -> executeClaimInTransaction(packageId, officer, clientIp));
            removeFromAllTiers(packageId);
            return claimed;
        } finally {
            if (redisLockAcquired) {
                releaseRedisLockQuietly(lockKey, lockToken);
            }
        }
    }

    public QueueReleaseResponse releasePackage(
            Long packageId,
            String reason,
            AuthenticatedUser currentUser,
            String clientIp
    ) {
        if (currentUser == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "未登录");
        }
        SysUser actor = sysUserMapper.selectById(currentUser.id());
        if (actor == null || !"ACTIVE".equals(actor.getStatus())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前账号不存在或已停用");
        }

        String lockKey = REDIS_CLAIM_LOCK_PREFIX + packageId;
        String lockToken = UUID.randomUUID().toString();
        boolean redisLockAcquired = false;
        if (stringRedisTemplate != null) {
            try {
                Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, CLAIM_LOCK_TTL);
                if (Boolean.FALSE.equals(locked)) {
                    throw new BusinessException(ErrorCode.STATE_CONFLICT, "该案件正在进行并发状态变更，请刷新重试");
                }
                redisLockAcquired = Boolean.TRUE.equals(locked);
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ex) {
                log.debug("Redis unavailable during release lock for package {}, degrading to DB optimistic lock: {}",
                        packageId, ex.getMessage());
            }
        }

        try {
            EvidencePackage releasedPkg = transactionTemplate.execute(status ->
                    executeReleaseInTransaction(packageId, reason, actor, clientIp)
            );
            if (releasedPkg == null) {
                throw new BusinessException(ErrorCode.STATE_CONFLICT, "释放案件失败，状态已变更");
            }
            enqueue(releasedPkg);
            return new QueueReleaseResponse(
                    releasedPkg.getId(),
                    releasedPkg.getPackageNo(),
                    PackageStatus.valueOf(releasedPkg.getStatus()),
                    releasedPkg.getVersion()
            );
        } finally {
            if (redisLockAcquired) {
                releaseRedisLockQuietly(lockKey, lockToken);
            }
        }
    }

    @Scheduled(fixedDelayString = "${zhengshen.queue.timeout-scan-ms:60000}")
    public int releaseExpiredClaimsScheduled() {
        return releaseExpiredClaims(LocalDateTime.now(SHANGHAI_ZONE));
    }

    public int releaseExpiredClaims(LocalDateTime now) {
        LocalDateTime cutoff = now.minusMinutes(CLAIM_TIMEOUT_MINUTES);
        List<EvidencePackage> expiredList = evidencePackageMapper.selectList(
                new LambdaQueryWrapper<EvidencePackage>()
                        .select(EvidencePackage::getId)
                        .eq(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
                        .and(w -> w
                                .isNull(EvidencePackage::getClaimedAt)
                                .or()
                                .le(EvidencePackage::getClaimedAt, cutoff)
                        )
                        .orderByAsc(EvidencePackage::getClaimedAt)
                        .last("LIMIT 200")
        );
        int releasedCount = 0;
        for (EvidencePackage stale : expiredList) {
            String lockKey = REDIS_CLAIM_LOCK_PREFIX + stale.getId();
            String lockToken = UUID.randomUUID().toString();
            boolean redisLockAcquired = false;
            if (stringRedisTemplate != null) {
                try {
                    Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, lockToken, CLAIM_LOCK_TTL);
                    if (Boolean.FALSE.equals(locked)) {
                        continue;
                    }
                    redisLockAcquired = Boolean.TRUE.equals(locked);
                } catch (Exception ex) {
                    log.debug("Redis unavailable during timeout release lock for package {}: {}",
                            stale.getId(), ex.getMessage());
                }
            }
            try {
                EvidencePackage released = transactionTemplate.execute(status -> {
                    EvidencePackage fresh = evidencePackageMapper.selectById(stale.getId());
                    if (fresh == null || !PackageStatus.REVIEWING.name().equals(fresh.getStatus())) {
                        return null;
                    }
                    if (fresh.getClaimedAt() != null && fresh.getClaimedAt().isAfter(cutoff)) {
                        return null;
                    }
                    EvidencePackage updateEntity = new EvidencePackage();
                    updateEntity.setId(fresh.getId());
                    updateEntity.setStatus(PackageStatus.QUEUED.name());
                    updateEntity.setVersion(fresh.getVersion());

                    int rows = evidencePackageMapper.update(
                            updateEntity,
                            new LambdaUpdateWrapper<EvidencePackage>()
                                    .eq(EvidencePackage::getId, fresh.getId())
                                    .eq(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
                                    .set(EvidencePackage::getAssignedOfficerId, null)
                                    .set(EvidencePackage::getClaimedAt, null)
                    );
                    if (rows == 0) {
                        return null;
                    }

                    ReviewSignoffLog auditLog = new ReviewSignoffLog();
                    auditLog.setPackageId(fresh.getId());
                    auditLog.setOfficerId(0L);
                    auditLog.setOfficerName("SYSTEM_TIMEOUT");
                    auditLog.setOfficerBadgeNo(null);
                    auditLog.setAction(ReviewAction.RELEASE.name());
                    auditLog.setDecision(null);
                    auditLog.setOpinionSnapshot("领取超过30分钟未终审，系统超时自动释放回队列");
                    auditLog.setEvidenceHashSnapshot(fresh.getPackageHash());
                    auditLog.setClientIp("127.0.0.1");
                    auditLog.setOperatedAt(now);
                    reviewSignoffLogMapper.insert(auditLog);

                    return evidencePackageMapper.selectById(fresh.getId());
                });
                if (released != null) {
                    enqueue(released);
                    releasedCount++;
                }
            } catch (Exception ex) {
                log.warn("Failed to auto-release expired package {}: {}", stale.getId(), ex.getMessage());
            } finally {
                if (redisLockAcquired) {
                    releaseRedisLockQuietly(lockKey, lockToken);
                }
            }
        }
        return releasedCount;
    }

    private QueueClaimResponse executeClaimInTransaction(Long packageId, SysUser officer, String clientIp) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        if (!PackageStatus.QUEUED.name().equals(pkg.getStatus())) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "当前案件状态不是待领取排队态");
        }

        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        EvidencePackage updateEntity = new EvidencePackage();
        updateEntity.setId(pkg.getId());
        updateEntity.setStatus(PackageStatus.REVIEWING.name());
        updateEntity.setAssignedOfficerId(officer.getId());
        updateEntity.setClaimedAt(now);
        updateEntity.setVersion(pkg.getVersion());

        int rows = evidencePackageMapper.update(
                updateEntity,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, pkg.getId())
                        .eq(EvidencePackage::getStatus, PackageStatus.QUEUED.name())
        );
        if (rows == 0) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "案件已被其他民警抢先领取或状态已变更");
        }

        ReviewSignoffLog auditLog = new ReviewSignoffLog();
        auditLog.setPackageId(pkg.getId());
        auditLog.setOfficerId(officer.getId());
        auditLog.setOfficerName(officer.getRealName());
        auditLog.setOfficerBadgeNo(officer.getBadgeNo());
        auditLog.setAction(ReviewAction.CLAIM.name());
        auditLog.setDecision(null);
        auditLog.setOpinionSnapshot(null);
        auditLog.setEvidenceHashSnapshot(pkg.getPackageHash());
        auditLog.setClientIp(clientIp);
        auditLog.setOperatedAt(now);
        reviewSignoffLogMapper.insert(auditLog);

        return new QueueClaimResponse(
                pkg.getId(),
                pkg.getPackageNo(),
                PackageStatus.REVIEWING,
                officer.getId(),
                now,
                updateEntity.getVersion()
        );
    }

    private EvidencePackage executeReleaseInTransaction(
            Long packageId,
            String reason,
            SysUser actor,
            String clientIp
    ) {
        EvidencePackage pkg = evidencePackageMapper.selectById(packageId);
        if (pkg == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        if (!PackageStatus.REVIEWING.name().equals(pkg.getStatus())) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "仅处于复核中(REVIEWING)状态的案件可释放");
        }

        boolean isAdmin = UserRole.ROLE_ADMIN.name().equals(actor.getRole());
        boolean isAssignedHolder = UserRole.ROLE_OFFICER.name().equals(actor.getRole())
                && actor.getId().equals(pkg.getAssignedOfficerId());
        if (!isAdmin && !isAssignedHolder) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅当前持单民警或系统管理员可释放该案件");
        }

        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        EvidencePackage updateEntity = new EvidencePackage();
        updateEntity.setId(pkg.getId());
        updateEntity.setStatus(PackageStatus.QUEUED.name());
        updateEntity.setVersion(pkg.getVersion());

        int rows = evidencePackageMapper.update(
                updateEntity,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, pkg.getId())
                        .eq(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
                        .set(EvidencePackage::getAssignedOfficerId, null)
                        .set(EvidencePackage::getClaimedAt, null)
        );
        if (rows == 0) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "释放冲突，案件状态已变更");
        }

        ReviewSignoffLog auditLog = new ReviewSignoffLog();
        auditLog.setPackageId(pkg.getId());
        auditLog.setOfficerId(actor.getId());
        auditLog.setOfficerName(actor.getRealName());
        auditLog.setOfficerBadgeNo(actor.getBadgeNo());
        auditLog.setAction(ReviewAction.RELEASE.name());
        auditLog.setDecision(null);
        auditLog.setOpinionSnapshot(reason != null && !reason.isBlank() ? reason.trim() : null);
        auditLog.setEvidenceHashSnapshot(pkg.getPackageHash());
        auditLog.setClientIp(clientIp);
        auditLog.setOperatedAt(now);
        reviewSignoffLogMapper.insert(auditLog);

        return evidencePackageMapper.selectById(pkg.getId());
    }

    private PageResult<QueuePackageItem> tryReadQueueFromRedis(
            QueueTier tier,
            PackageStatus filterStatus,
            int safePage,
            int safeSize
    ) {
        if (stringRedisTemplate == null) {
            return null;
        }
        if (filterStatus == null) {
            Long reviewingInTier = evidencePackageMapper.selectCount(
                    new LambdaQueryWrapper<EvidencePackage>()
                            .eq(EvidencePackage::getQueueTier, tier.name())
                            .eq(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
            );
            if (reviewingInTier != null && reviewingInTier > 0) {
                return null;
            }
        }

        Long dbQueuedCount = evidencePackageMapper.selectCount(
                new LambdaQueryWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getQueueTier, tier.name())
                        .eq(EvidencePackage::getStatus, PackageStatus.QUEUED.name())
        );
        long expectedQueued = dbQueuedCount == null ? 0L : dbQueuedCount;

        try {
            String key = queueKey(tier);
            Long zCard = stringRedisTemplate.opsForZSet().zCard(key);
            if (zCard == null || zCard != expectedQueued) {
                rebuildTierZSetSafely(tier);
                return null;
            }
            if (zCard == 0L) {
                return new PageResult<>(List.of(), 0L, safePage, safeSize);
            }
            long start = (long) (safePage - 1) * safeSize;
            long end = start + safeSize - 1;
            long probeStart = Math.max(0L, start - 1L);
            long probeEnd = end + 1L;
            Set<ZSetOperations.TypedTuple<String>> probedSet =
                    stringRedisTemplate.opsForZSet().reverseRangeWithScores(key, probeStart, probeEnd);
            if (probedSet == null || probedSet.isEmpty()) {
                return new PageResult<>(List.of(), zCard, safePage, safeSize);
            }
            List<ZSetOperations.TypedTuple<String>> probed = new ArrayList<>(probedSet);
            int pageStartIdx = (int) (start - probeStart);
            if (pageStartIdx >= probed.size()) {
                return new PageResult<>(List.of(), zCard, safePage, safeSize);
            }
            int pageEndExclusive = Math.min(probed.size(), pageStartIdx + safeSize);
            List<ZSetOperations.TypedTuple<String>> pageSlice = probed.subList(pageStartIdx, pageEndExclusive);

            Double topScoreObj = pageSlice.getFirst().getScore();
            Double bottomScoreObj = pageSlice.getLast().getScore();
            if (topScoreObj == null || bottomScoreObj == null
                    || !Double.isFinite(topScoreObj) || !Double.isFinite(bottomScoreObj)) {
                rebuildTierZSetSafely(tier);
                return null;
            }
            double topScore = topScoreObj;
            double bottomScore = bottomScoreObj;

            boolean topBoundaryTied = pageStartIdx > 0
                    && probed.get(pageStartIdx - 1).getScore() != null
                    && Double.compare(probed.get(pageStartIdx - 1).getScore(), topScore) == 0;
            boolean bottomBoundaryTied = pageEndExclusive < probed.size()
                    && probed.get(pageEndExclusive).getScore() != null
                    && Double.compare(probed.get(pageEndExclusive).getScore(), bottomScore) == 0;

            long baseRank = start;
            Set<Long> candidateIds = new LinkedHashSet<>();
            Map<Long, Double> redisScores = new HashMap<>();
            if (topBoundaryTied) {
                Long higherCount = stringRedisTemplate.opsForZSet()
                        .count(key, topScore + 0.5d, Double.POSITIVE_INFINITY);
                if (higherCount == null) {
                    return null;
                }
                baseRank = higherCount;
                Set<String> topBucket = stringRedisTemplate.opsForZSet()
                        .reverseRangeByScore(key, topScore, topScore);
                if (topBucket == null || topBucket.size() > MAX_TIE_BUCKET_EXPANSION) {
                    return null;
                }
                for (String m : topBucket) {
                    Long id = Long.parseLong(m);
                    candidateIds.add(id);
                    redisScores.put(id, topScore);
                }
            }
            for (ZSetOperations.TypedTuple<String> tuple : pageSlice) {
                if (tuple.getValue() != null) {
                    Long id = Long.parseLong(tuple.getValue());
                    candidateIds.add(id);
                    if (tuple.getScore() != null) {
                        redisScores.put(id, tuple.getScore());
                    }
                }
            }
            if (bottomBoundaryTied && (!topBoundaryTied || Double.compare(bottomScore, topScore) != 0)) {
                Set<String> bottomBucket = stringRedisTemplate.opsForZSet()
                        .reverseRangeByScore(key, bottomScore, bottomScore);
                if (bottomBucket == null || bottomBucket.size() > MAX_TIE_BUCKET_EXPANSION) {
                    return null;
                }
                for (String m : bottomBucket) {
                    Long id = Long.parseLong(m);
                    candidateIds.add(id);
                    redisScores.put(id, bottomScore);
                }
            }
            if (candidateIds.isEmpty()) {
                return new PageResult<>(List.of(), zCard, safePage, safeSize);
            }
            List<EvidencePackage> dbRows = evidencePackageMapper.selectList(
                    new LambdaQueryWrapper<EvidencePackage>()
                            .in(EvidencePackage::getId, candidateIds)
                            .eq(EvidencePackage::getStatus, PackageStatus.QUEUED.name())
                            .eq(EvidencePackage::getQueueTier, tier.name())
            );
            if (dbRows.size() != candidateIds.size()) {
                rebuildTierZSetSafely(tier);
                return null;
            }
            for (EvidencePackage row : dbRows) {
                Double recorded = redisScores.get(row.getId());
                if (recorded != null) {
                    double expected = computeZSetScore(row.getReviewValueScore(), row.getCreatedAt());
                    if (Double.compare(recorded, expected) != 0) {
                        rebuildTierZSetSafely(tier);
                        return null;
                    }
                }
            }
            List<EvidencePackage> sorted = new ArrayList<>(dbRows);
            sorted.sort(QUEUE_PACKAGE_ORDER);

            long sliceOffsetLong = start - baseRank;
            if (sliceOffsetLong < 0L || sliceOffsetLong > sorted.size()) {
                rebuildTierZSetSafely(tier);
                return null;
            }
            int sliceOffset = (int) sliceOffsetLong;
            int sliceEnd = Math.min(sorted.size(), sliceOffset + safeSize);
            List<EvidencePackage> orderedPackages = new ArrayList<>(sorted.subList(sliceOffset, sliceEnd));
            return new PageResult<>(hydrateQueueItems(orderedPackages), zCard, safePage, safeSize);
        } catch (Exception ex) {
            log.debug("Redis unavailable when listing queue {}, degrading to DB: {}", tier, ex.getMessage());
            return null;
        }
    }

    private PageResult<QueuePackageItem> queryQueueFromDb(
            QueueTier tier,
            PackageStatus filterStatus,
            String districtCode,
            String plate,
            boolean onlyMine,
            int safePage,
            int safeSize,
            AuthenticatedUser currentUser
    ) {
        LambdaQueryWrapper<EvidencePackage> wrapper = new LambdaQueryWrapper<>();
        if (filterStatus != null) {
            wrapper.eq(EvidencePackage::getStatus, filterStatus.name());
        } else {
            wrapper.in(EvidencePackage::getStatus, List.of(
                    PackageStatus.QUEUED.name(),
                    PackageStatus.REVIEWING.name()
            ));
        }
        if (tier != null) {
            wrapper.eq(EvidencePackage::getQueueTier, tier.name());
        }
        if (districtCode != null && !districtCode.isBlank()) {
            wrapper.eq(EvidencePackage::getDistrictCode, districtCode.trim());
        }
        if (onlyMine && currentUser != null) {
            wrapper.eq(EvidencePackage::getAssignedOfficerId, currentUser.id());
        }
        if (plate != null && !plate.isBlank()) {
            String rawTrimmed = plate.trim();
            String escapedRaw = escapeLike(rawTrimmed);
            String normalized = PlateNormalizer.normalize(rawTrimmed);
            String escapedNormalized = escapeLike(normalized);
            String rawPattern = "%" + escapedRaw + "%";
            String normalizedPattern = "%" + escapedNormalized + "%";
            wrapper.and(w -> {
                w.apply("reported_plate LIKE {0} ESCAPE '!'", rawPattern)
                        .or()
                        .apply("detected_plate LIKE {0} ESCAPE '!'", rawPattern);
                if (!escapedNormalized.isEmpty()) {
                    w.or()
                            .apply("normalized_plate LIKE {0} ESCAPE '!'", normalizedPattern)
                            .or()
                            .apply("normalized_detected_plate LIKE {0} ESCAPE '!'", normalizedPattern);
                }
            });
        }
        wrapper.orderByDesc(EvidencePackage::getReviewValueScore)
                .orderByAsc(EvidencePackage::getCreatedAt)
                .orderByAsc(EvidencePackage::getId);

        Page<EvidencePackage> mpPage = evidencePackageMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<QueuePackageItem> items = hydrateQueueItems(mpPage.getRecords());
        return new PageResult<>(items, mpPage.getTotal(), safePage, safeSize);
    }

    private List<QueuePackageItem> hydrateQueueItems(List<EvidencePackage> packages) {
        if (packages == null || packages.isEmpty()) {
            return List.of();
        }
        List<Long> pkgIds = packages.stream().map(EvidencePackage::getId).toList();

        Map<Long, Integer> mediaCounts = new HashMap<>();
        List<EvidenceMedia> mediaList = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .select(EvidenceMedia::getPackageId)
                        .in(EvidenceMedia::getPackageId, pkgIds)
        );
        for (EvidenceMedia m : mediaList) {
            mediaCounts.merge(m.getPackageId(), 1, Integer::sum);
        }

        Map<Long, int[]> defectCounts = new HashMap<>();
        List<PreauditDefect> defectList = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>()
                        .select(PreauditDefect::getPackageId, PreauditDefect::getSeverity)
                        .in(PreauditDefect::getPackageId, pkgIds)
        );
        for (PreauditDefect d : defectList) {
            int[] counts = defectCounts.computeIfAbsent(d.getPackageId(), k -> new int[3]);
            if (DefectSeverity.HARD.name().equals(d.getSeverity())) {
                counts[0]++;
            } else if (DefectSeverity.RISK.name().equals(d.getSeverity())) {
                counts[1]++;
            } else if (DefectSeverity.SOFT.name().equals(d.getSeverity())) {
                counts[2]++;
            }
        }

        List<QueuePackageItem> result = new ArrayList<>(packages.size());
        for (EvidencePackage pkg : packages) {
            int[] counts = defectCounts.getOrDefault(pkg.getId(), new int[]{0, 0, 0});
            result.add(new QueuePackageItem(
                    pkg.getId(),
                    pkg.getPackageNo(),
                    pkg.getReportedPlate(),
                    pkg.getDetectedPlate(),
                    pkg.getLocationText(),
                    pkg.getDistrictCode(),
                    pkg.getCaptureStartTime(),
                    pkg.getCaptureEndTime(),
                    PackageStatus.valueOf(pkg.getStatus()),
                    pkg.getCompletenessScore(),
                    pkg.getDefectPenalty(),
                    pkg.getVisionConfidence(),
                    pkg.getHotspotScore(),
                    pkg.getReviewValueScore(),
                    pkg.getQueueTier() != null ? QueueTier.valueOf(pkg.getQueueTier()) : null,
                    pkg.getSystemSuggestion() != null ? SystemSuggestion.valueOf(pkg.getSystemSuggestion()) : null,
                    Boolean.TRUE.equals(pkg.getAiDegraded()),
                    counts[0],
                    counts[1],
                    counts[2],
                    mediaCounts.getOrDefault(pkg.getId(), 0),
                    pkg.getAssignedOfficerId(),
                    pkg.getClaimedAt(),
                    pkg.getCreatedAt(),
                    pkg.getVersion()
            ));
        }
        return result;
    }

    private SysUser requireActiveOfficerWithBadge(AuthenticatedUser currentUser) {
        if (currentUser == null || currentUser.role() != UserRole.ROLE_OFFICER) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅审核民警可执行该操作");
        }
        SysUser officer = sysUserMapper.selectById(currentUser.id());
        if (officer == null
                || !"ACTIVE".equals(officer.getStatus())
                || !UserRole.ROLE_OFFICER.name().equals(officer.getRole())
                || officer.getBadgeNo() == null
                || officer.getBadgeNo().isBlank()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅具备有效非空警号的审核民警可执行领单");
        }
        return officer;
    }

    private void rebuildTierZSetSafely(QueueTier tier) {
        if (stringRedisTemplate == null || tier == null) {
            return;
        }
        String rebuildLockKey = REDIS_QUEUE_REBUILD_LOCK_PREFIX + tier.name();
        String lockToken = UUID.randomUUID().toString();
        boolean lockAcquired = false;
        try {
            Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(rebuildLockKey, lockToken, REBUILD_LOCK_TTL);
            if (!Boolean.TRUE.equals(locked)) {
                return;
            }
            lockAcquired = true;
            List<EvidencePackage> queuedInTier = evidencePackageMapper.selectList(
                    new LambdaQueryWrapper<EvidencePackage>()
                            .select(
                                    EvidencePackage::getId,
                                    EvidencePackage::getReviewValueScore,
                                    EvidencePackage::getCreatedAt
                            )
                            .eq(EvidencePackage::getQueueTier, tier.name())
                            .eq(EvidencePackage::getStatus, PackageStatus.QUEUED.name())
            );
            String targetKey = queueKey(tier);
            if (queuedInTier == null || queuedInTier.isEmpty()) {
                stringRedisTemplate.delete(targetKey);
                return;
            }
            Set<ZSetOperations.TypedTuple<String>> tuples = new HashSet<>(queuedInTier.size());
            for (EvidencePackage pkg : queuedInTier) {
                if (pkg.getId() != null) {
                    tuples.add(new DefaultTypedTuple<>(
                            String.valueOf(pkg.getId()),
                            computeZSetScore(pkg.getReviewValueScore(), pkg.getCreatedAt())
                    ));
                }
            }
            if (tuples.isEmpty()) {
                stringRedisTemplate.delete(targetKey);
                return;
            }
            String tempKey = targetKey + ":rebuild:" + lockToken;
            try {
                stringRedisTemplate.opsForZSet().add(tempKey, tuples);
                stringRedisTemplate.expire(tempKey, Duration.ofSeconds(60));
                stringRedisTemplate.rename(tempKey, targetKey);
                stringRedisTemplate.persist(targetKey);
            } catch (Exception ex) {
                try {
                    stringRedisTemplate.delete(tempKey);
                } catch (Exception ignored) {
                }
                throw ex;
            }
        } catch (Exception ex) {
            log.warn("Failed to rebuild Redis queue ZSet for tier {}: {}", tier, ex.getMessage());
        } finally {
            if (lockAcquired) {
                releaseRedisLockQuietly(rebuildLockKey, lockToken);
            }
        }
    }

    private static String escapeLike(String raw) {
        return raw.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    private void releaseRedisLockQuietly(String lockKey, String lockToken) {
        if (stringRedisTemplate == null) {
            return;
        }
        try {
            stringRedisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(lockKey), lockToken);
        } catch (Exception ex) {
            log.debug("Failed to release claim lock {}: {}", lockKey, ex.getMessage());
        }
    }
}
