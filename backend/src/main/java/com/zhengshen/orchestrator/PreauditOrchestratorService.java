package com.zhengshen.orchestrator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.compliance.ComplianceOutputGuard.GuardResult;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.GenerationMode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.common.util.PlateNormalizer;
import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.NormKnowledgeClause;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.PreauditOpinion;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.NormKnowledgeClauseMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.PreauditOpinionMapper;
import com.zhengshen.media.KeyframeRecord;
import com.zhengshen.orchestrator.BackendFallbackOpinionBuilder.BuiltOpinion;
import com.zhengshen.orchestrator.PipelineLockManager.LockHandle;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiCitedClause;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiHealthResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiMediaAnnotationGroup;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiOpinionClauseInput;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiOpinionDefectInput;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiOpinionGenerateRequest;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiOpinionGenerateResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionAnnotation;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionDefectOutput;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionImageInput;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectRequest;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.OrchestratorHealthResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.OrchestratorRerunResponse;
import com.zhengshen.queue.PriorityQueueService;
import com.zhengshen.review.dto.ReviewDtos.CitedClauseRefDto;
import com.zhengshen.rule.ComplianceRuleEngine;
import com.zhengshen.scoring.ReviewScoringService;
import com.zhengshen.storage.MediaStorageService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

@Service
public class PreauditOrchestratorService {

    public static final int MAX_VISION_IMAGES = 15;
    public static final long MAX_VISION_RAW_BYTES = 20L * 1024 * 1024;
    public static final long STALE_TIMEOUT_MINUTES = 5L;
    public static final String REDIS_HEARTBEAT_PREFIX = "zhengshen:heartbeat:pipeline:";

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Duration HEARTBEAT_TTL = Duration.ofMinutes(6);
    private static final int MAX_TRACKED_EXECUTIONS = 1024;
    private static final Set<DefectCode> ALLOWED_VISION_DEFECT_CODES = EnumSet.of(
            DefectCode.VISION_IMAGE_BLUR,
            DefectCode.VISION_OVEREXPOSED,
            DefectCode.VISION_UNDEREXPOSED,
            DefectCode.VISION_BACKLIGHT,
            DefectCode.VISION_OCCLUSION_RISK,
            DefectCode.VISION_SUSPECTED_RESHOOT,
            DefectCode.VISION_PLATE_MISMATCH,
            DefectCode.VISION_PLATE_UNCLEAR,
            DefectCode.VISION_VEHICLE_NOT_DETECTED,
            DefectCode.VISION_VEHICLE_INCONSISTENT,
            DefectCode.VISION_REFERENCE_MISSING,
            DefectCode.AI_SERVICE_DEGRADED
    );
    private static final List<String> PREAUDIT_ACTIVE_STATUSES = List.of(
            PackageStatus.UPLOADED.name(),
            PackageStatus.METADATA_PARSED.name(),
            PackageStatus.RULE_CHECKED.name(),
            PackageStatus.PREAUDIT_COMPLETED.name()
    );
    private static final Set<String> RERUN_ALLOWED_STATUSES = Set.of(
            PackageStatus.UPLOADED.name(),
            PackageStatus.METADATA_PARSED.name(),
            PackageStatus.RULE_CHECKED.name(),
            PackageStatus.PREAUDIT_COMPLETED.name(),
            PackageStatus.PREAUDIT_FAILED.name(),
            PackageStatus.QUEUED.name()
    );
    private static final Logger log = LoggerFactory.getLogger(PreauditOrchestratorService.class);

    private final EvidencePackageMapper evidencePackageMapper;
    private final EvidenceMediaMapper evidenceMediaMapper;
    private final PreauditDefectMapper preauditDefectMapper;
    private final PreauditOpinionMapper preauditOpinionMapper;
    private final NormKnowledgeClauseMapper normKnowledgeClauseMapper;
    private final MediaStorageService mediaStorageService;
    private final ComplianceRuleEngine complianceRuleEngine;
    private final ImageDownsampler imageDownsampler;
    private final AiServiceClient aiServiceClient;
    private final ComplianceOutputGuard complianceOutputGuard;
    private final BackendFallbackOpinionBuilder fallbackOpinionBuilder;
    private final ReviewScoringService reviewScoringService;
    private final PriorityQueueService priorityQueueService;
    private final PipelineLockManager pipelineLockManager;
    private final StringRedisTemplate stringRedisTemplate;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final ZhengshenProperties properties;
    private final ExecutorService aiIoExecutor;
    private final Semaphore pipelineSemaphore;
    private final ConcurrentHashMap<Long, LocalDateTime> activeStageHeartbeats = new ConcurrentHashMap<>();
    private final Map<Long, Boolean> lastExecutionVirtualThread = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                    return size() > MAX_TRACKED_EXECUTIONS;
                }
            }
    );

    public PreauditOrchestratorService(
            EvidencePackageMapper evidencePackageMapper,
            EvidenceMediaMapper evidenceMediaMapper,
            PreauditDefectMapper preauditDefectMapper,
            PreauditOpinionMapper preauditOpinionMapper,
            NormKnowledgeClauseMapper normKnowledgeClauseMapper,
            MediaStorageService mediaStorageService,
            ComplianceRuleEngine complianceRuleEngine,
            ImageDownsampler imageDownsampler,
            AiServiceClient aiServiceClient,
            ComplianceOutputGuard complianceOutputGuard,
            BackendFallbackOpinionBuilder fallbackOpinionBuilder,
            ReviewScoringService reviewScoringService,
            PriorityQueueService priorityQueueService,
            PipelineLockManager pipelineLockManager,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            PlatformTransactionManager transactionManager,
            JsonMapper jsonMapper,
            ZhengshenProperties properties,
            @Value("${zhengshen.ai-service.max-concurrent-pipelines:8}") int maxConcurrentPipelines
    ) {
        this.evidencePackageMapper = evidencePackageMapper;
        this.evidenceMediaMapper = evidenceMediaMapper;
        this.preauditDefectMapper = preauditDefectMapper;
        this.preauditOpinionMapper = preauditOpinionMapper;
        this.normKnowledgeClauseMapper = normKnowledgeClauseMapper;
        this.mediaStorageService = mediaStorageService;
        this.complianceRuleEngine = complianceRuleEngine;
        this.imageDownsampler = imageDownsampler;
        this.aiServiceClient = aiServiceClient;
        this.complianceOutputGuard = complianceOutputGuard;
        this.fallbackOpinionBuilder = fallbackOpinionBuilder;
        this.reviewScoringService = reviewScoringService;
        this.priorityQueueService = priorityQueueService;
        this.pipelineLockManager = pipelineLockManager;
        this.stringRedisTemplate = redisTemplateProvider.getIfAvailable();
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.jsonMapper = jsonMapper;
        this.properties = properties;
        this.pipelineSemaphore = new Semaphore(Math.max(1, maxConcurrentPipelines));
        AtomicInteger ioThreadIdx = new AtomicInteger(1);
        this.aiIoExecutor = new ThreadPoolExecutor(
                0,
                32,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                runnable -> {
                    Thread t = new Thread(runnable, "zhengshen-ai-io-" + ioThreadIdx.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @PreDestroy
    void shutdownAiIoExecutor() {
        aiIoExecutor.shutdownNow();
    }

    public boolean wasExecutedOnVirtualThread(Long packageId) {
        return Boolean.TRUE.equals(lastExecutionVirtualThread.get(packageId));
    }

    public void recordStageHeartbeat(Long packageId, LocalDateTime at) {
        if (packageId != null && at != null) {
            activeStageHeartbeats.put(packageId, at);
            writeHeartbeatToRedis(packageId, at);
        }
    }

    public record PreparedRerun(OrchestratorRerunResponse response, LockHandle lockHandle) {
    }

    public void processUploadedPackage(Long packageId, String traceId) {
        LockHandle handle = pipelineLockManager.tryAcquire(packageId);
        if (handle == null) {
            log.info("Pipeline lock already held for package {}, skipping duplicate trigger", packageId);
            return;
        }
        executePipelineWithAcquiredLock(packageId, handle, traceId);
    }

    public void executePipelineWithAcquiredLock(Long packageId, LockHandle handle, String traceId) {
        String previousMdc = MDC.get("traceId");
        if (traceId != null && !traceId.isBlank()) {
            MDC.put("traceId", traceId);
        }
        boolean permitAcquired = false;
        try {
            refreshHeartbeatAndLock(packageId, handle);
            acquirePipelinePermit(packageId, handle);
            permitAcquired = true;
            refreshHeartbeatAndLock(packageId, handle);
            executePipelineBody(packageId, handle);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Pipeline interrupted while waiting for execution permit on package {}", packageId);
        } finally {
            if (permitAcquired) {
                pipelineSemaphore.release();
            }
            clearStageHeartbeat(packageId);
            pipelineLockManager.release(handle);
            if (previousMdc != null) {
                MDC.put("traceId", previousMdc);
            } else {
                MDC.remove("traceId");
            }
        }
    }

    public PreparedRerun prepareRerun(Long packageId) {
        EvidencePackage initial = evidencePackageMapper.selectById(packageId);
        if (initial == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
        }
        if (!RERUN_ALLOWED_STATUSES.contains(initial.getStatus())) {
            throw new BusinessException(
                    ErrorCode.STATE_CONFLICT,
                    "当前案件处于 " + initial.getStatus() + " 状态，严禁执行重跑"
            );
        }

        LockHandle lockHandle = pipelineLockManager.tryAcquire(packageId);
        if (lockHandle == null) {
            throw new BusinessException(ErrorCode.STATE_CONFLICT, "该案件预审流水线正在执行中，请勿重复重跑");
        }

        boolean succeeded = false;
        try {
            LocalDateTime triggeredAt = LocalDateTime.now(SHANGHAI_ZONE);
            OrchestratorRerunResponse response = transactionTemplate.execute(status -> {
                EvidencePackage fresh = evidencePackageMapper.selectById(packageId);
                if (fresh == null) {
                    throw new BusinessException(ErrorCode.NOT_FOUND, "证据包不存在");
                }
                if (!RERUN_ALLOWED_STATUSES.contains(fresh.getStatus())) {
                    throw new BusinessException(
                            ErrorCode.STATE_CONFLICT,
                            "当前案件状态已变更为 " + fresh.getStatus() + "，禁止重跑"
                    );
                }

                PackageStatus previousStatus = PackageStatus.valueOf(fresh.getStatus());

                EvidencePackage updateEntity = new EvidencePackage();
                updateEntity.setId(fresh.getId());
                updateEntity.setStatus(PackageStatus.METADATA_PARSED.name());
                updateEntity.setVersion(fresh.getVersion());

                int rows = evidencePackageMapper.update(
                        updateEntity,
                        new LambdaUpdateWrapper<EvidencePackage>()
                                .eq(EvidencePackage::getId, fresh.getId())
                                .eq(EvidencePackage::getStatus, previousStatus.name())
                                .set(EvidencePackage::getStatusRemark, null)
                                .set(EvidencePackage::getDetectedPlate, null)
                                .set(EvidencePackage::getNormalizedDetectedPlate, null)
                                .set(EvidencePackage::getCompletenessScore, null)
                                .set(EvidencePackage::getDefectPenalty, null)
                                .set(EvidencePackage::getVisionConfidence, null)
                                .set(EvidencePackage::getHotspotScore, null)
                                .set(EvidencePackage::getReviewValueScore, null)
                                .set(EvidencePackage::getQueueTier, null)
                                .set(EvidencePackage::getSystemSuggestion, null)
                                .set(EvidencePackage::getAiDegraded, false)
                );
                if (rows == 0) {
                    throw new BusinessException(ErrorCode.STATE_CONFLICT, "案件状态发生并发变更，无法执行重跑");
                }

                preauditDefectMapper.delete(
                        new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, packageId)
                );

                EvidenceMedia mediaClear = new EvidenceMedia();
                evidenceMediaMapper.update(
                        mediaClear,
                        new LambdaUpdateWrapper<EvidenceMedia>()
                                .eq(EvidenceMedia::getPackageId, packageId)
                                .set(EvidenceMedia::getVisionAnnotationsJson, null)
                );

                return new OrchestratorRerunResponse(
                        fresh.getId(),
                        fresh.getPackageNo(),
                        previousStatus,
                        PackageStatus.METADATA_PARSED,
                        "ASYNC",
                        triggeredAt
                );
            });

            priorityQueueService.removeFromAllTiers(packageId);
            succeeded = true;
            return new PreparedRerun(response, lockHandle);
        } finally {
            if (!succeeded) {
                pipelineLockManager.release(lockHandle);
            }
        }
    }

    public void releaseLockSafely(LockHandle handle) {
        pipelineLockManager.release(handle);
    }

    public OrchestratorHealthResponse getHealth() {
        String databaseStatus = "UP";
        int queuedCount = 0;
        int failedCount = 0;
        try {
            Long qCount = evidencePackageMapper.selectCount(
                    new LambdaQueryWrapper<EvidencePackage>().eq(EvidencePackage::getStatus, PackageStatus.QUEUED.name())
            );
            Long fCount = evidencePackageMapper.selectCount(
                    new LambdaQueryWrapper<EvidencePackage>().eq(EvidencePackage::getStatus, PackageStatus.PREAUDIT_FAILED.name())
            );
            queuedCount = qCount == null ? 0 : qCount.intValue();
            failedCount = fCount == null ? 0 : fCount.intValue();
        } catch (Exception ex) {
            databaseStatus = "DOWN";
        }

        String redisStatus = "DOWN";
        if (stringRedisTemplate != null && stringRedisTemplate.getConnectionFactory() != null) {
            try (RedisConnection conn = stringRedisTemplate.getConnectionFactory().getConnection()) {
                String pong = conn.ping();
                if (pong != null && !pong.isBlank()) {
                    redisStatus = "UP";
                }
            } catch (Exception ignored) {
                redisStatus = "DOWN";
            }
        }

        String aiServiceStatus = "DOWN";
        String detectorEngine = "unknown";
        boolean detectorReady = false;
        String ocrEngine = "unknown";
        boolean ocrReady = false;
        try {
            AiHealthResponse aiHealth = aiServiceClient.checkHealth();
            detectorEngine = aiHealth.detectorEngine() != null ? aiHealth.detectorEngine() : "unknown";
            detectorReady = aiHealth.detectorReady();
            ocrEngine = aiHealth.ocrEngine() != null ? aiHealth.ocrEngine() : "unknown";
            ocrReady = aiHealth.ocrReady();
            aiServiceStatus = "ok".equalsIgnoreCase(aiHealth.status()) ? "UP" : "DEGRADED";
        } catch (Exception ignored) {
            aiServiceStatus = "DOWN";
        }

        String backendStatus = "UP".equals(databaseStatus) ? "UP" : "DEGRADED";

        return new OrchestratorHealthResponse(
                backendStatus,
                databaseStatus,
                redisStatus,
                aiServiceStatus,
                detectorEngine,
                detectorReady,
                ocrEngine,
                ocrReady,
                queuedCount,
                failedCount
        );
    }

    @Scheduled(fixedDelayString = "${zhengshen.orchestrator.stale-scan-ms:60000}")
    public int markStalePackagesFailedScheduled() {
        return markStalePackagesFailed(LocalDateTime.now(SHANGHAI_ZONE));
    }

    public int markStalePackagesFailed(LocalDateTime now) {
        LocalDateTime cutoff = now.minusMinutes(STALE_TIMEOUT_MINUTES);
        List<EvidencePackage> staleList = evidencePackageMapper.selectList(
                new LambdaQueryWrapper<EvidencePackage>()
                        .select(EvidencePackage::getId)
                        .in(EvidencePackage::getStatus, PREAUDIT_ACTIVE_STATUSES)
                        .le(EvidencePackage::getUpdatedAt, cutoff)
                        .orderByAsc(EvidencePackage::getUpdatedAt)
                        .last("LIMIT 200")
        );
        int failedMarked = 0;
        for (EvidencePackage stale : staleList) {
            String observedToken = pipelineLockManager.getLockToken(stale.getId());
            boolean locked = observedToken != null || pipelineLockManager.isLocked(stale.getId());
            if (locked && hasActiveHeartbeat(stale.getId(), cutoff)) {
                continue;
            }
            try {
                Boolean marked = transactionTemplate.execute(status -> {
                    EvidencePackage fresh = evidencePackageMapper.selectById(stale.getId());
                    if (fresh == null || !PREAUDIT_ACTIVE_STATUSES.contains(fresh.getStatus())) {
                        return false;
                    }
                    if (fresh.getUpdatedAt() != null && fresh.getUpdatedAt().isAfter(cutoff)) {
                        return false;
                    }
                    if (hasActiveHeartbeat(stale.getId(), cutoff)) {
                        return false;
                    }
                    EvidencePackage updateEntity = new EvidencePackage();
                    updateEntity.setId(fresh.getId());
                    updateEntity.setStatus(PackageStatus.PREAUDIT_FAILED.name());
                    updateEntity.setStatusRemark("预审流水线卡滞超过5分钟，已自动标记为失败待管理员重跑");
                    updateEntity.setVersion(fresh.getVersion());
                    int rows = evidencePackageMapper.update(
                            updateEntity,
                            new LambdaUpdateWrapper<EvidencePackage>()
                                    .eq(EvidencePackage::getId, fresh.getId())
                                    .in(EvidencePackage::getStatus, PREAUDIT_ACTIVE_STATUSES)
                    );
                    return rows > 0;
                });
                if (Boolean.TRUE.equals(marked)) {
                    boolean cleared = observedToken != null
                            && pipelineLockManager.forceClearIfTokenMatches(stale.getId(), observedToken);
                    if (observedToken == null || cleared) {
                        activeStageHeartbeats.computeIfPresent(stale.getId(), (id, ts) -> ts.isAfter(cutoff) ? ts : null);
                        if (!hasActiveHeartbeat(stale.getId(), cutoff)) {
                            deleteHeartbeatFromRedis(stale.getId());
                        }
                    }
                    failedMarked++;
                }
            } catch (Exception ex) {
                log.warn("Failed to mark stale package {} as PREAUDIT_FAILED: {}", stale.getId(), ex.getMessage());
            }
        }
        return failedMarked;
    }

    private void executePipelineBody(Long packageId, LockHandle handle) {
        long pipelineStart = System.nanoTime();
        lastExecutionVirtualThread.put(packageId, Thread.currentThread().isVirtual());
        EvidencePackage initial = evidencePackageMapper.selectById(packageId);
        if (initial == null || !PREAUDIT_ACTIVE_STATUSES.contains(initial.getStatus())) {
            return;
        }

        try {
            refreshHeartbeatAndLock(packageId, handle);
            long tRule = System.nanoTime();
            complianceRuleEngine.evaluatePackage(packageId);
            long ruleCheckMs = elapsedMillis(tRule);
            refreshHeartbeatAndLock(packageId, handle);

            EvidencePackage afterRule = evidencePackageMapper.selectById(packageId);
            if (afterRule == null || !PREAUDIT_ACTIVE_STATUSES.contains(afterRule.getStatus())) {
                return;
            }

            long tVision = System.nanoTime();
            runVisionStage(packageId, afterRule);
            long visionInspectMs = elapsedMillis(tVision);
            refreshHeartbeatAndLock(packageId, handle);

            EvidencePackage afterVision = evidencePackageMapper.selectById(packageId);
            if (afterVision == null || !PREAUDIT_ACTIVE_STATUSES.contains(afterVision.getStatus())) {
                return;
            }

            long tOpinion = System.nanoTime();
            runOpinionStage(packageId, afterVision);
            long opinionGenMs = elapsedMillis(tOpinion);
            refreshHeartbeatAndLock(packageId, handle);

            long tScore = System.nanoTime();
            EvidencePackage queuedPkg = reviewScoringService.scoreAndRoutePackage(packageId);
            if (queuedPkg != null) {
                priorityQueueService.enqueue(queuedPkg);
            }
            long scoreQueueMs = elapsedMillis(tScore);
            refreshHeartbeatAndLock(packageId, handle);
            long totalMs = elapsedMillis(pipelineStart);

            if (queuedPkg != null) {
                log.info(
                        "PREAUDIT_PIPELINE_METRICS packageId={} packageNo={} status={} queueTier={} aiDegraded={} virtualThread={} ruleCheckMs={} visionInspectMs={} opinionGenMs={} scoreQueueMs={} totalMs={}",
                        queuedPkg.getId(),
                        queuedPkg.getPackageNo(),
                        queuedPkg.getStatus(),
                        queuedPkg.getQueueTier(),
                        queuedPkg.getAiDegraded(),
                        Thread.currentThread().isVirtual(),
                        ruleCheckMs,
                        visionInspectMs,
                        opinionGenMs,
                        scoreQueueMs,
                        totalMs
                );
            }
        } catch (BusinessException ex) {
            if (ex.getErrorCode() == ErrorCode.OPTIMISTIC_LOCK_FAILED
                    || ex.getErrorCode() == ErrorCode.STATE_CONFLICT) {
                log.warn("Pipeline exited safely due to concurrent modification on package {}: {}",
                        packageId, ex.getMessage());
                return;
            }
            log.error("Fatal preaudit pipeline failure for package {}: {}", packageId, ex.getMessage(), ex);
            markPackageFailedSafely(packageId, "预审流水线非降级异常: " + truncate(ex.getMessage(), 200));
        } catch (Exception ex) {
            log.error("Fatal preaudit pipeline failure for package {}: {}", packageId, ex.getMessage(), ex);
            markPackageFailedSafely(packageId, "预审流水线非降级异常: " + truncate(ex.getMessage(), 200));
        }
    }

    private void runVisionStage(Long packageId, EvidencePackage pkg) {
        List<EvidenceMedia> mediaList = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .eq(EvidenceMedia::getPackageId, packageId)
                        .orderByAsc(EvidenceMedia::getId)
        );

        List<AiVisionImageInput> images = prepareVisionInputs(mediaList);
        if (images.isEmpty()) {
            persistVisionDegraded(
                    packageId,
                    "视频未抽取到有效关键帧或包内无可用图像，已切换降级人工复核模式"
            );
            return;
        }

        AiVisionInspectResponse response;
        try {
            AiVisionInspectRequest request = new AiVisionInspectRequest(
                    String.valueOf(packageId),
                    pkg.getReportedPlate(),
                    images
            );
            long hardTimeoutMs = computeVisionStageHardTimeoutMs();
            response = executeAiCallWithHardTimeout(
                    () -> aiServiceClient.inspectVision(request),
                    hardTimeoutMs,
                    "vision"
            );
            if (response == null) {
                throw new IllegalStateException("AI vision inspect returned null response");
            }
        } catch (Exception ex) {
            log.warn("AI vision inspection degraded for package {}: {}", packageId, ex.getMessage());
            persistVisionDegraded(
                    packageId,
                    "AI 视觉预审服务暂不可用或请求超时，已自动切换降级人工复核模式"
            );
            return;
        }
        persistVisionSuccess(packageId, mediaList, response);
    }

    private List<AiVisionImageInput> prepareVisionInputs(List<EvidenceMedia> mediaList) {
        List<AiVisionImageInput> inputs = new ArrayList<>();
        long accumulatedRawBytes = 0L;
        boolean sizeCapReached = false;

        for (EvidenceMedia media : mediaList) {
            if (sizeCapReached || inputs.size() >= MAX_VISION_IMAGES) {
                break;
            }
            if (MediaType.VIDEO.name().equals(media.getMediaType())) {
                if (media.getKeyframesJson() == null || media.getKeyframesJson().isBlank()) {
                    continue;
                }
                List<KeyframeRecord> keyframes;
                try {
                    keyframes = jsonMapper.readValue(media.getKeyframesJson(), new TypeReference<>() {
                    });
                } catch (Exception ex) {
                    log.debug("Failed to parse keyframesJson for media {}: {}", media.getId(), ex.getMessage());
                    continue;
                }
                for (KeyframeRecord kf : keyframes) {
                    if (inputs.size() >= MAX_VISION_IMAGES) {
                        break;
                    }
                    if (kf.storageKey() == null || kf.storageKey().isBlank()) {
                        continue;
                    }
                    try {
                        byte[] rawKf = mediaStorageService.readAll(kf.storageKey());
                        if (rawKf == null || rawKf.length == 0) {
                            continue;
                        }
                        byte[] sampled = imageDownsampler.downsampleIfNeeded(rawKf, "image/jpeg");
                        if (!inputs.isEmpty() && accumulatedRawBytes + sampled.length > MAX_VISION_RAW_BYTES) {
                            sizeCapReached = true;
                            break;
                        }
                        if (sampled.length > MAX_VISION_RAW_BYTES) {
                            continue;
                        }
                        accumulatedRawBytes += sampled.length;
                        inputs.add(new AiVisionImageInput(
                                String.valueOf(media.getId()),
                                MediaType.VIDEO.name(),
                                kf.index(),
                                Base64.getEncoder().encodeToString(sampled)
                        ));
                    } catch (IllegalArgumentException ex) {
                        log.warn("Skipped oversized keyframe {} of media {}: {}", kf.index(), media.getId(), ex.getMessage());
                    } catch (Exception ex) {
                        log.debug("Failed to read keyframe {} of media {}: {}", kf.index(), media.getId(), ex.getMessage());
                    }
                }
            } else if (MediaType.PHOTO.name().equals(media.getMediaType())) {
                if (media.getStorageKey() == null || media.getStorageKey().isBlank()) {
                    continue;
                }
                try {
                    byte[] rawBytes = mediaStorageService.readAll(media.getStorageKey());
                    if (rawBytes == null || rawBytes.length == 0) {
                        continue;
                    }
                    byte[] sampled = imageDownsampler.downsampleIfNeeded(rawBytes, media.getMimeType());
                    if (!inputs.isEmpty() && accumulatedRawBytes + sampled.length > MAX_VISION_RAW_BYTES) {
                        sizeCapReached = true;
                        break;
                    }
                    if (sampled.length > MAX_VISION_RAW_BYTES) {
                        continue;
                    }
                    accumulatedRawBytes += sampled.length;
                    inputs.add(new AiVisionImageInput(
                            String.valueOf(media.getId()),
                            MediaType.PHOTO.name(),
                            null,
                            Base64.getEncoder().encodeToString(sampled)
                    ));
                } catch (IllegalArgumentException ex) {
                    log.warn("Skipped oversized photo media {}: {}", media.getId(), ex.getMessage());
                } catch (Exception ex) {
                    log.debug("Failed to read photo media {}: {}", media.getId(), ex.getMessage());
                }
            }
        }
        return inputs;
    }

    private void persistVisionSuccess(
            Long packageId,
            List<EvidenceMedia> mediaList,
            AiVisionInspectResponse visionResp
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            EvidencePackage fresh = evidencePackageMapper.selectById(packageId);
            if (fresh == null || !PREAUDIT_ACTIVE_STATUSES.contains(fresh.getStatus())) {
                return;
            }

            preauditDefectMapper.delete(
                    new LambdaQueryWrapper<PreauditDefect>()
                            .eq(PreauditDefect::getPackageId, packageId)
                            .eq(PreauditDefect::getSource, DefectSource.VISION_AI.name())
            );

            Set<Long> validMediaIds = new HashSet<>();
            for (EvidenceMedia m : mediaList) {
                validMediaIds.add(m.getId());
            }

            Map<Long, List<Map<String, Object>>> annotationsByMedia = new HashMap<>();
            if (visionResp.mediaAnnotations() != null) {
                for (AiMediaAnnotationGroup group : visionResp.mediaAnnotations()) {
                    Long mId = parseLongOrNull(group.mediaId());
                    if (mId == null || !validMediaIds.contains(mId) || group.annotations() == null) {
                        continue;
                    }
                    List<Map<String, Object>> bucket = annotationsByMedia.computeIfAbsent(mId, k -> new ArrayList<>());
                    for (AiVisionAnnotation ann : group.annotations()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("x", ann.x());
                        item.put("y", ann.y());
                        item.put("w", ann.w());
                        item.put("h", ann.h());
                        item.put("label", ann.label());
                        item.put("category", ann.category());
                        item.put("confidence", ann.confidence());
                        item.put("keyframeIndex", group.keyframeIndex());
                        bucket.add(item);
                    }
                }
            }

            for (EvidenceMedia m : mediaList) {
                List<Map<String, Object>> list = annotationsByMedia.get(m.getId());
                String annotationsJson = (list == null || list.isEmpty()) ? null : jsonMapper.writeValueAsString(list);
                EvidenceMedia updateMedia = new EvidenceMedia();
                updateMedia.setId(m.getId());
                evidenceMediaMapper.update(
                        updateMedia,
                        new LambdaUpdateWrapper<EvidenceMedia>()
                                .eq(EvidenceMedia::getId, m.getId())
                                .set(EvidenceMedia::getVisionAnnotationsJson, annotationsJson)
                );
            }

            if (visionResp.defects() != null) {
                for (AiVisionDefectOutput d : visionResp.defects()) {
                    DefectCode code = parseDefectCodeOrNull(d.defectCode());
                    if (code == null || !ALLOWED_VISION_DEFECT_CODES.contains(code)) {
                        log.warn("Ignored disallowed or unknown AI vision defect_code '{}' for package {}",
                                d.defectCode(), packageId);
                        continue;
                    }
                    Long mId = parseLongOrNull(d.mediaId());
                    if (mId != null && !validMediaIds.contains(mId)) {
                        mId = null;
                    }
                    DefectSeverity severity = parseSeverityOrDefault(d.severity(), code.getDefaultSeverity());

                    String bboxJson = null;
                    if (d.bbox() != null) {
                        Map<String, Object> bboxMap = new LinkedHashMap<>();
                        bboxMap.put("x", d.bbox().x());
                        bboxMap.put("y", d.bbox().y());
                        bboxMap.put("w", d.bbox().w());
                        bboxMap.put("h", d.bbox().h());
                        bboxMap.put("label", d.bbox().label());
                        Integer kfIdx = d.bbox().keyframeIndex() != null ? d.bbox().keyframeIndex() : d.keyframeIndex();
                        if (kfIdx != null) {
                            bboxMap.put("keyframeIndex", kfIdx);
                        }
                        bboxJson = jsonMapper.writeValueAsString(bboxMap);
                    }

                    PreauditDefect entity = new PreauditDefect();
                    entity.setPackageId(packageId);
                    entity.setMediaId(mId);
                    entity.setDefectCode(code.name());
                    entity.setDefectName(truncate(
                            d.defectName() != null && !d.defectName().isBlank()
                                    ? d.defectName()
                                    : code.getDefaultName(),
                            128
                    ));
                    entity.setSeverity(severity.name());
                    entity.setSource(DefectSource.VISION_AI.name());
                    entity.setRuleBasis(null);
                    entity.setDetailMessage(truncate(
                            d.detailMessage() != null && !d.detailMessage().isBlank()
                                    ? d.detailMessage()
                                    : code.getDefaultName(),
                            500
                    ));
                    entity.setBboxJson(bboxJson);
                    double clampedConfidence = clampFinite(d.confidence(), 0.0, 1.0, 0.0);
                    entity.setConfidence(BigDecimal.valueOf(clampedConfidence).setScale(4, RoundingMode.HALF_UP));
                    preauditDefectMapper.insert(entity);
                }
            }

            double clampedVisionConfidence = clampFinite(visionResp.visionConfidence(), 0.0, 100.0, 50.0);
            EvidencePackage updatePkg = new EvidencePackage();
            updatePkg.setId(fresh.getId());
            updatePkg.setStatus(PackageStatus.PREAUDIT_COMPLETED.name());
            updatePkg.setAiDegraded(false);
            updatePkg.setVisionConfidence(
                    BigDecimal.valueOf(clampedVisionConfidence).setScale(2, RoundingMode.HALF_UP)
            );
            updatePkg.setVersion(fresh.getVersion());

            String detectedPlate = trimToNull(visionResp.detectedPlate());
            int rows = evidencePackageMapper.update(
                    updatePkg,
                    new LambdaUpdateWrapper<EvidencePackage>()
                            .eq(EvidencePackage::getId, fresh.getId())
                            .in(EvidencePackage::getStatus, PREAUDIT_ACTIVE_STATUSES)
                            .set(EvidencePackage::getDetectedPlate, detectedPlate)
                            .set(EvidencePackage::getNormalizedDetectedPlate, PlateNormalizer.normalizeToNull(detectedPlate))
                            .set(EvidencePackage::getStatusRemark, null)
            );
            if (rows == 0) {
                throw new BusinessException(ErrorCode.OPTIMISTIC_LOCK_FAILED, "视觉预审结果落库并发冲突");
            }
        });
    }

    private void persistVisionDegraded(Long packageId, String detailMessage) {
        transactionTemplate.executeWithoutResult(status -> {
            EvidencePackage fresh = evidencePackageMapper.selectById(packageId);
            if (fresh == null || !PREAUDIT_ACTIVE_STATUSES.contains(fresh.getStatus())) {
                return;
            }

            preauditDefectMapper.delete(
                    new LambdaQueryWrapper<PreauditDefect>()
                            .eq(PreauditDefect::getPackageId, packageId)
                            .eq(PreauditDefect::getSource, DefectSource.VISION_AI.name())
            );

            EvidenceMedia clearMedia = new EvidenceMedia();
            evidenceMediaMapper.update(
                    clearMedia,
                    new LambdaUpdateWrapper<EvidenceMedia>()
                            .eq(EvidenceMedia::getPackageId, packageId)
                            .set(EvidenceMedia::getVisionAnnotationsJson, null)
            );

            PreauditDefect degradedDefect = new PreauditDefect();
            degradedDefect.setPackageId(packageId);
            degradedDefect.setMediaId(null);
            degradedDefect.setDefectCode(DefectCode.AI_SERVICE_DEGRADED.name());
            degradedDefect.setDefectName(DefectCode.AI_SERVICE_DEGRADED.getDefaultName());
            degradedDefect.setSeverity(DefectSeverity.RISK.name());
            degradedDefect.setSource(DefectSource.VISION_AI.name());
            degradedDefect.setRuleBasis(null);
            degradedDefect.setDetailMessage(detailMessage);
            degradedDefect.setBboxJson(null);
            degradedDefect.setConfidence(new BigDecimal("1.0000"));
            preauditDefectMapper.insert(degradedDefect);

            EvidencePackage updatePkg = new EvidencePackage();
            updatePkg.setId(fresh.getId());
            updatePkg.setStatus(PackageStatus.PREAUDIT_COMPLETED.name());
            updatePkg.setAiDegraded(true);
            updatePkg.setVisionConfidence(new BigDecimal("50.00"));
            updatePkg.setStatusRemark("AI视觉服务降级，已由后端规则兜底并转入人工复核");
            updatePkg.setVersion(fresh.getVersion());

            int rows = evidencePackageMapper.update(
                    updatePkg,
                    new LambdaUpdateWrapper<EvidencePackage>()
                            .eq(EvidencePackage::getId, fresh.getId())
                            .in(EvidencePackage::getStatus, PREAUDIT_ACTIVE_STATUSES)
                            .set(EvidencePackage::getDetectedPlate, null)
                            .set(EvidencePackage::getNormalizedDetectedPlate, null)
            );
            if (rows == 0) {
                throw new BusinessException(ErrorCode.OPTIMISTIC_LOCK_FAILED, "视觉降级结果落库并发冲突");
            }
        });
    }

    private void runOpinionStage(Long packageId, EvidencePackage pkgAfterVision) {
        List<PreauditDefect> allDefects = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>()
                        .eq(PreauditDefect::getPackageId, packageId)
                        .orderByAsc(PreauditDefect::getId)
        );

        Set<String> defectCodes = new HashSet<>();
        for (PreauditDefect d : allDefects) {
            if (d.getDefectCode() != null) {
                defectCodes.add(d.getDefectCode());
            }
        }

        LambdaQueryWrapper<NormKnowledgeClause> clauseQuery = new LambdaQueryWrapper<NormKnowledgeClause>()
                .eq(NormKnowledgeClause::getEnabled, true);
        if (defectCodes.isEmpty()) {
            clauseQuery.isNull(NormKnowledgeClause::getDefectCodeRef);
        } else {
            clauseQuery.and(w -> w
                    .isNull(NormKnowledgeClause::getDefectCodeRef)
                    .or()
                    .in(NormKnowledgeClause::getDefectCodeRef, defectCodes)
            );
        }
        clauseQuery.orderByAsc(NormKnowledgeClause::getId);
        List<NormKnowledgeClause> candidateClauses = normKnowledgeClauseMapper.selectList(clauseQuery);

        List<AiOpinionDefectInput> defectInputs = allDefects.stream()
                .map(d -> new AiOpinionDefectInput(
                        d.getDefectCode(),
                        d.getDefectName(),
                        d.getSeverity(),
                        d.getSource(),
                        d.getDetailMessage()
                ))
                .toList();

        List<AiOpinionClauseInput> clauseInputs = candidateClauses.stream()
                .map(c -> new AiOpinionClauseInput(
                        c.getClauseCode(),
                        c.getRegulationName(),
                        c.getArticleNo(),
                        c.getClauseText(),
                        c.getDefectCodeRef(),
                        c.getTemplatePhrase()
                ))
                .toList();

        double visionConf = pkgAfterVision.getVisionConfidence() != null
                ? pkgAfterVision.getVisionConfidence().doubleValue()
                : 50.0;
        boolean degraded = Boolean.TRUE.equals(pkgAfterVision.getAiDegraded());

        String finalSummary;
        String finalMarkdown;
        String citedClausesJson;
        GenerationMode generationMode;
        boolean guardTriggered;

        try {
            AiOpinionGenerateRequest request = new AiOpinionGenerateRequest(
                    String.valueOf(packageId),
                    pkgAfterVision.getReportedPlate(),
                    pkgAfterVision.getDetectedPlate(),
                    visionConf,
                    degraded,
                    defectInputs,
                    clauseInputs
            );
            long hardTimeoutMs = computeOpinionStageHardTimeoutMs();
            AiOpinionGenerateResponse aiResp = executeAiCallWithHardTimeout(
                    () -> aiServiceClient.generateOpinion(request),
                    hardTimeoutMs,
                    "opinion"
            );

            GuardResult summaryGuard = complianceOutputGuard.inspectAndGuard(aiResp.summaryText());
            GuardResult mdGuard = complianceOutputGuard.inspectAndGuard(aiResp.reasoningMarkdown());
            List<CitedClauseRefDto> cited = new ArrayList<>();
            boolean citedBlocked = false;
            if (aiResp.citedClauses() != null) {
                for (AiCitedClause c : aiResp.citedClauses()) {
                    String refText = (c.regulationName() != null ? c.regulationName() : "")
                            + " "
                            + (c.articleNo() != null ? c.articleNo() : "");
                    if (complianceOutputGuard.inspectAndGuard(refText).guardTriggered()) {
                        citedBlocked = true;
                    } else {
                        cited.add(new CitedClauseRefDto(c.clauseCode(), c.regulationName(), c.articleNo()));
                    }
                }
            }
            boolean secondaryBlocked = summaryGuard.guardTriggered() || mdGuard.guardTriggered() || citedBlocked;
            String safeFallback = secondaryBlocked ? complianceOutputGuard.inspectAndGuard("").safeText() : null;

            guardTriggered = Boolean.TRUE.equals(aiResp.guardTriggered()) || secondaryBlocked;
            finalSummary = secondaryBlocked ? safeFallback : summaryGuard.safeText();
            finalMarkdown = secondaryBlocked ? safeFallback : mdGuard.safeText();
            citedClausesJson = jsonMapper.writeValueAsString(cited);
            generationMode = GenerationMode.RULE_TEMPLATE;
        } catch (Exception ex) {
            log.warn("AI opinion generation degraded for package {}, using BACKEND_FALLBACK: {}",
                    packageId, ex.getMessage());
            BuiltOpinion fallback = fallbackOpinionBuilder.buildFallbackOpinion(
                    pkgAfterVision,
                    allDefects,
                    candidateClauses
            );
            finalSummary = fallback.summaryText();
            finalMarkdown = fallback.reasoningMarkdown();
            citedClausesJson = jsonMapper.writeValueAsString(fallback.citedClauses());
            generationMode = fallback.generationMode();
            guardTriggered = fallback.guardTriggered();
        }

        upsertOpinion(packageId, finalSummary, finalMarkdown, citedClausesJson, generationMode, guardTriggered);
    }

    private void upsertOpinion(
            Long packageId,
            String summaryText,
            String reasoningMarkdown,
            String citedClausesJson,
            GenerationMode generationMode,
            boolean guardTriggered
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            EvidencePackage freshPkg = evidencePackageMapper.selectById(packageId);
            if (freshPkg == null || !PREAUDIT_ACTIVE_STATUSES.contains(freshPkg.getStatus())) {
                return;
            }

            PreauditOpinion existing = preauditOpinionMapper.selectOne(
                    new LambdaQueryWrapper<PreauditOpinion>()
                            .eq(PreauditOpinion::getPackageId, packageId)
                            .last("LIMIT 1")
            );

            if (existing != null) {
                PreauditOpinion update = new PreauditOpinion();
                update.setId(existing.getId());
                update.setSummaryText(summaryText);
                update.setReasoningMarkdown(reasoningMarkdown);
                update.setCitedClausesJson(citedClausesJson);
                update.setGenerationMode(generationMode.name());
                update.setGuardTriggered(guardTriggered);
                preauditOpinionMapper.update(
                        update,
                        new LambdaUpdateWrapper<PreauditOpinion>()
                                .eq(PreauditOpinion::getId, existing.getId())
                                .set(PreauditOpinion::getOfficerRevisedText, null)
                );
                return;
            }

            PreauditOpinion created = new PreauditOpinion();
            created.setPackageId(packageId);
            created.setSummaryText(summaryText);
            created.setReasoningMarkdown(reasoningMarkdown);
            created.setCitedClausesJson(citedClausesJson);
            created.setGenerationMode(generationMode.name());
            created.setGuardTriggered(guardTriggered);
            created.setOfficerRevisedText(null);
            try {
                preauditOpinionMapper.insert(created);
            } catch (DuplicateKeyException dupEx) {
                PreauditOpinion concurrent = preauditOpinionMapper.selectOne(
                        new LambdaQueryWrapper<PreauditOpinion>()
                                .eq(PreauditOpinion::getPackageId, packageId)
                                .last("LIMIT 1")
                );
                if (concurrent != null) {
                    PreauditOpinion update = new PreauditOpinion();
                    update.setId(concurrent.getId());
                    update.setSummaryText(summaryText);
                    update.setReasoningMarkdown(reasoningMarkdown);
                    update.setCitedClausesJson(citedClausesJson);
                    update.setGenerationMode(generationMode.name());
                    update.setGuardTriggered(guardTriggered);
                    preauditOpinionMapper.update(
                            update,
                            new LambdaUpdateWrapper<PreauditOpinion>()
                                    .eq(PreauditOpinion::getId, concurrent.getId())
                                    .set(PreauditOpinion::getOfficerRevisedText, null)
                    );
                }
            }
        });
    }

    private void markPackageFailedSafely(Long packageId, String remark) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                EvidencePackage fresh = evidencePackageMapper.selectById(packageId);
                if (fresh == null || !PREAUDIT_ACTIVE_STATUSES.contains(fresh.getStatus())) {
                    return;
                }
                EvidencePackage update = new EvidencePackage();
                update.setId(fresh.getId());
                update.setStatus(PackageStatus.PREAUDIT_FAILED.name());
                update.setStatusRemark(remark);
                update.setVersion(fresh.getVersion());
                evidencePackageMapper.update(
                        update,
                        new LambdaUpdateWrapper<EvidencePackage>()
                                .eq(EvidencePackage::getId, fresh.getId())
                                .in(EvidencePackage::getStatus, PREAUDIT_ACTIVE_STATUSES)
                );
            });
        } catch (Exception ex) {
            log.error("Unable to mark package {} as PREAUDIT_FAILED: {}", packageId, ex.getMessage());
        }
    }

    private long elapsedMillis(long startNano) {
        return Math.max(0L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private long computeVisionStageHardTimeoutMs() {
        ZhengshenProperties.AiService cfg = properties.getAiService();
        if (cfg.getVisionHardTimeoutMs() > 0) {
            return cfg.getVisionHardTimeoutMs();
        }
        long perAttemptMs = cfg.getVisionTimeoutMs() > 0
                ? cfg.getVisionTimeoutMs()
                : Math.max(1, cfg.getVisionTimeoutSeconds()) * 1000L;
        int maxRetries = Math.max(0, cfg.getMaxRetries());
        long retryDelayMs = Math.max(0L, cfg.getRetryDelayMs());
        long bufferMs = Math.min(2000L, Math.max(300L, perAttemptMs / 2));
        return (1L + maxRetries) * perAttemptMs + maxRetries * retryDelayMs + bufferMs;
    }

    private long computeOpinionStageHardTimeoutMs() {
        ZhengshenProperties.AiService cfg = properties.getAiService();
        if (cfg.getOpinionHardTimeoutMs() > 0) {
            return cfg.getOpinionHardTimeoutMs();
        }
        long perAttemptMs = cfg.getOpinionTimeoutMs() > 0
                ? cfg.getOpinionTimeoutMs()
                : Math.max(1, cfg.getOpinionTimeoutSeconds()) * 1000L;
        int maxRetries = Math.max(0, cfg.getMaxRetries());
        long retryDelayMs = Math.max(0L, cfg.getRetryDelayMs());
        long bufferMs = Math.min(1500L, Math.max(300L, perAttemptMs / 2));
        return (1L + maxRetries) * perAttemptMs + maxRetries * retryDelayMs + bufferMs;
    }

    private <T> T executeAiCallWithHardTimeout(Supplier<T> call, long hardTimeoutMs, String stageName) {
        String traceId = MDC.get("traceId");
        Future<T> future;
        try {
            future = aiIoExecutor.submit(() -> {
                String prev = MDC.get("traceId");
                if (traceId != null && !traceId.isBlank()) {
                    MDC.put("traceId", traceId);
                }
                try {
                    return call.get();
                } finally {
                    if (prev != null) {
                        MDC.put("traceId", prev);
                    } else {
                        MDC.remove("traceId");
                    }
                }
            });
        } catch (RejectedExecutionException ex) {
            throw new IllegalStateException("AI " + stageName + " executor rejected task due to saturation", ex);
        }
        try {
            return future.get(Math.max(100L, hardTimeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw new IllegalStateException(
                    "AI " + stageName + " stage exceeded hard timeout of " + hardTimeoutMs + "ms",
                    ex
            );
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("AI " + stageName + " stage interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            throw new IllegalStateException("AI " + stageName + " stage execution failed", cause);
        }
    }

    private void acquirePipelinePermit(Long packageId, LockHandle handle) throws InterruptedException {
        while (!pipelineSemaphore.tryAcquire(30L, TimeUnit.SECONDS)) {
            refreshHeartbeatAndLock(packageId, handle);
        }
    }

    private void refreshHeartbeatAndLock(Long packageId, LockHandle handle) {
        recordStageHeartbeat(packageId, LocalDateTime.now(SHANGHAI_ZONE));
        if (handle != null) {
            pipelineLockManager.renew(handle);
        }
    }

    private void writeHeartbeatToRedis(Long packageId, LocalDateTime at) {
        if (stringRedisTemplate == null || packageId == null || at == null) {
            return;
        }
        try {
            long epochMillis = at.atZone(SHANGHAI_ZONE).toInstant().toEpochMilli();
            stringRedisTemplate.opsForValue().set(
                    REDIS_HEARTBEAT_PREFIX + packageId,
                    String.valueOf(epochMillis),
                    HEARTBEAT_TTL
            );
        } catch (Exception ex) {
            log.debug("Redis unavailable while writing pipeline heartbeat for package {}: {}",
                    packageId, ex.getMessage());
        }
    }

    private LocalDateTime readHeartbeatFromRedis(Long packageId) {
        if (stringRedisTemplate == null || packageId == null) {
            return null;
        }
        try {
            String raw = stringRedisTemplate.opsForValue().get(REDIS_HEARTBEAT_PREFIX + packageId);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            long epochMillis = Long.parseLong(raw.trim());
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), SHANGHAI_ZONE);
        } catch (Exception ex) {
            log.debug("Failed to read pipeline heartbeat from Redis for package {}: {}",
                    packageId, ex.getMessage());
            return null;
        }
    }

    private void clearStageHeartbeat(Long packageId) {
        if (packageId == null) {
            return;
        }
        activeStageHeartbeats.remove(packageId);
        deleteHeartbeatFromRedis(packageId);
    }

    private void deleteHeartbeatFromRedis(Long packageId) {
        if (stringRedisTemplate == null || packageId == null) {
            return;
        }
        try {
            stringRedisTemplate.delete(REDIS_HEARTBEAT_PREFIX + packageId);
        } catch (Exception ex) {
            log.debug("Redis unavailable while clearing pipeline heartbeat for package {}: {}",
                    packageId, ex.getMessage());
        }
    }

    private boolean hasActiveHeartbeat(Long packageId, LocalDateTime cutoff) {
        LocalDateTime local = activeStageHeartbeats.get(packageId);
        LocalDateTime remote = readHeartbeatFromRedis(packageId);
        LocalDateTime latest;
        if (local == null) {
            latest = remote;
        } else if (remote == null) {
            latest = local;
        } else {
            latest = remote.isAfter(local) ? remote : local;
        }
        return latest != null && latest.isAfter(cutoff);
    }

    private double clampFinite(double value, double min, double max, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private Long parseLongOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private DefectCode parseDefectCodeOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return DefectCode.valueOf(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private DefectSeverity parseSeverityOrDefault(String raw, DefectSeverity fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return DefectSeverity.valueOf(raw.trim());
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    private String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }
}
