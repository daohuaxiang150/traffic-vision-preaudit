package com.zhengshen;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.ReviewSignoffLog;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.ReviewSignoffLogMapper;
import com.zhengshen.orchestrator.PipelineLockManager;
import com.zhengshen.queue.PriorityQueueService;
import com.zhengshen.scoring.ScoringWeightCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ValkeyQueueIntegrationTest {

    @Container
    static final GenericContainer<?> VALKEY = new GenericContainer<>(DockerImageName.parse("valkey/valkey:9-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerValkeyProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", VALKEY::getHost);
        registry.add("spring.data.redis.port", () -> VALKEY.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.timeout", () -> "500ms");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private PriorityQueueService priorityQueueService;
    @Autowired
    private EvidencePackageMapper evidencePackageMapper;

    @Autowired
    private ReviewSignoffLogMapper reviewSignoffLogMapper;
    @Autowired
    private PipelineLockManager pipelineLockManager;

    private String officerToken;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        officerToken = login("officer01", "Officer@2026");
        adminToken = login("admin01", "Admin@2026");
    }

    @Test
    @Order(1)
    void zsetCompositeScoreOrdersByScoreDescThenSameScoreFifo() throws Exception {
        clearAllQueuedInDbAndValkey();

        LocalDateTime baseTime = LocalDateTime.of(2026, 12, 1, 9, 0, 0);
        EvidencePackage earlierSameScore = insertQueuedPackage(
                "京AV0001", new BigDecimal("85.00"), QueueTier.HIGH_PRIORITY, baseTime
        );
        EvidencePackage laterSameScore = insertQueuedPackage(
                "京AV0002", new BigDecimal("85.00"), QueueTier.HIGH_PRIORITY, baseTime.plusSeconds(15)
        );
        EvidencePackage topScore = insertQueuedPackage(
                "京AV0003", new BigDecimal("92.50"), QueueTier.HIGH_PRIORITY, baseTime.plusSeconds(30)
        );

        priorityQueueService.enqueue(laterSameScore);
        priorityQueueService.enqueue(earlierSameScore);
        priorityQueueService.enqueue(topScore);

        String zsetKey = PriorityQueueService.queueKey(QueueTier.HIGH_PRIORITY);
        Set<String> rawOrder = stringRedisTemplate.opsForZSet().reverseRange(zsetKey, 0, -1);
        assertThat(rawOrder).containsExactly(
                String.valueOf(topScore.getId()),
                String.valueOf(earlierSameScore.getId()),
                String.valueOf(laterSameScore.getId())
        );

        MvcResult apiRes = mockMvc.perform(get("/api/v1/officer/queue")
                        .param("tier", "HIGH_PRIORITY")
                        .param("status", "QUEUED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andReturn();

        JsonNode records = jsonMapper.readTree(apiRes.getResponse().getContentAsString())
                .get("data").get("records");
        List<String> returnedIds = new ArrayList<>();
        for (JsonNode item : records) {
            returnedIds.add(item.get("packageId").asString());
        }
        assertThat(returnedIds).containsExactly(
                String.valueOf(topScore.getId()),
                String.valueOf(earlierSameScore.getId()),
                String.valueOf(laterSameScore.getId())
        );
    }

    @Test
    @Order(2)
    void enqueueRemovesStaleMemberAcrossAllThreeTiers() {
        clearAllQueuedInDbAndValkey();

        LocalDateTime now = LocalDateTime.of(2026, 12, 1, 10, 0, 0);
        EvidencePackage pkg = insertQueuedPackage(
                "京AV1001", new BigDecimal("62.00"), QueueTier.MINOR_DEFECT_CHECK, now
        );
        priorityQueueService.enqueue(pkg);

        String member = String.valueOf(pkg.getId());
        assertThat(stringRedisTemplate.opsForZSet()
                .score(PriorityQueueService.queueKey(QueueTier.MINOR_DEFECT_CHECK), member)).isNotNull();

        pkg.setReviewValueScore(new BigDecimal("88.00"));
        pkg.setQueueTier(QueueTier.HIGH_PRIORITY.name());
        evidencePackageMapper.updateById(pkg);
        priorityQueueService.enqueue(pkg);

        assertThat(stringRedisTemplate.opsForZSet()
                .score(PriorityQueueService.queueKey(QueueTier.MINOR_DEFECT_CHECK), member)).isNull();
        assertThat(stringRedisTemplate.opsForZSet()
                .score(PriorityQueueService.queueKey(QueueTier.PROPOSED_REJECT), member)).isNull();
        assertThat(stringRedisTemplate.opsForZSet()
                .score(PriorityQueueService.queueKey(QueueTier.HIGH_PRIORITY), member)).isNotNull();
    }

    @Test
    @Order(3)
    void claimReleaseTimeoutAutoReleaseAndWeightsCacheEvictionWorkWithValkey() throws Exception {
        clearAllQueuedInDbAndValkey();

        LocalDateTime now = LocalDateTime.now();
        EvidencePackage pkg = insertQueuedPackage(
                "京AV2001", new BigDecimal("86.00"), QueueTier.HIGH_PRIORITY, now
        );
        priorityQueueService.enqueue(pkg);
        String member = String.valueOf(pkg.getId());
        String highKey = PriorityQueueService.queueKey(QueueTier.HIGH_PRIORITY);

        mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVIEWING"))
                .andExpect(jsonPath("$.data.assignedOfficerId").value("2"));

        assertThat(stringRedisTemplate.opsForZSet().score(highKey, member)).isNull();

        mockMvc.perform(post("/api/v1/officer/queue/{id}/release", pkg.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"临时交接班释放\"}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("QUEUED"));

        assertThat(stringRedisTemplate.opsForZSet().score(highKey, member)).isNotNull();

        mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk());

        EvidencePackage claimed = evidencePackageMapper.selectById(pkg.getId());
        LocalDateTime thirtyOneMinFuture = claimed.getClaimedAt().plusMinutes(31);
        int autoReleased = priorityQueueService.releaseExpiredClaims(thirtyOneMinFuture);
        assertThat(autoReleased).isGreaterThanOrEqualTo(1);

        assertThat(stringRedisTemplate.opsForZSet().score(highKey, member)).isNotNull();
        List<ReviewSignoffLog> timeoutLogs = reviewSignoffLogMapper.selectList(
                new LambdaQueryWrapper<ReviewSignoffLog>()
                        .eq(ReviewSignoffLog::getPackageId, pkg.getId())
                        .eq(ReviewSignoffLog::getOfficerName, "SYSTEM_TIMEOUT")
        );
        assertThat(timeoutLogs).hasSize(1);
        assertThat(timeoutLogs.getFirst().getOfficerId()).isEqualTo(0L);

        mockMvc.perform(get("/api/v1/admin/weights")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
        assertThat(stringRedisTemplate.hasKey(ScoringWeightCacheService.REDIS_WEIGHTS_KEY)).isTrue();

        stringRedisTemplate.opsForValue().set(ScoringWeightCacheService.REDIS_WEIGHTS_KEY, "stale-marker");
        mockMvc.perform(put("/api/v1/admin/weights")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "wCompleteness": 0.30,
                                  "wDefect": 0.35,
                                  "wVision": 0.20,
                                  "wHotspot": 0.15,
                                  "tierHighMin": 75,
                                  "tierMinorMin": 40
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
        assertThat(stringRedisTemplate.opsForValue().get(ScoringWeightCacheService.REDIS_WEIGHTS_KEY))
                .isNotEqualTo("stale-marker");

        mockMvc.perform(get("/api/v1/internal/orchestrator/health")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.redisStatus").value("UP"));
    }

    @Test
    @Order(4)
    void valkeyPipelineLockCasAndQueueSelfHealingRebuildWorkCorrectly() throws Exception {
        clearAllQueuedInDbAndValkey();

        Long lockPkgId = 777888999L;
        PipelineLockManager.LockHandle h1 = pipelineLockManager.tryAcquire(lockPkgId);
        assertThat(h1).isNotNull();
        assertThat(h1.redisBacked()).isTrue();
        String oldToken = pipelineLockManager.getLockToken(lockPkgId);
        assertThat(oldToken).isEqualTo(h1.token());
        assertThat(pipelineLockManager.renew(h1)).isTrue();
        pipelineLockManager.release(h1);

        PipelineLockManager.LockHandle h2 = pipelineLockManager.tryAcquire(lockPkgId);
        assertThat(h2).isNotNull();
        try {
            assertThat(pipelineLockManager.forceClearIfTokenMatches(lockPkgId, oldToken)).isFalse();
            assertThat(pipelineLockManager.isLocked(lockPkgId)).isTrue();
            assertThat(pipelineLockManager.getLockToken(lockPkgId)).isEqualTo(h2.token());
            assertThat(pipelineLockManager.forceClearIfTokenMatches(lockPkgId, h2.token())).isTrue();
            assertThat(pipelineLockManager.isLocked(lockPkgId)).isFalse();
        } finally {
            pipelineLockManager.release(h2);
        }

        LocalDateTime t0 = LocalDateTime.of(2026, 12, 1, 10, 30, 0);
        EvidencePackage p1 = insertQueuedPackage("京AV2501", new BigDecimal("88.00"), QueueTier.HIGH_PRIORITY, t0);
        String highKey = PriorityQueueService.queueKey(QueueTier.HIGH_PRIORITY);
        stringRedisTemplate.opsForZSet().add(highKey, "999999991", 1.0);
        stringRedisTemplate.opsForZSet().add(highKey, "999999992", 2.0);

        mockMvc.perform(get("/api/v1/officer/queue")
                        .param("tier", "HIGH_PRIORITY")
                        .param("status", "QUEUED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].packageId").value(String.valueOf(p1.getId())));

        assertThat(stringRedisTemplate.opsForZSet().zCard(highKey)).isEqualTo(1L);
        assertThat(stringRedisTemplate.opsForZSet().score(highKey, String.valueOf(p1.getId()))).isNotNull();
        assertThat(stringRedisTemplate.getExpire(highKey)).isEqualTo(-1L);
    }

    @Test
    @Order(5)
    void sameScoreSameSecondTieBreakMatchesDatabaseOrderAcrossPages() throws Exception {
        clearAllQueuedInDbAndValkey();

        LocalDateTime sameSecondEarly = LocalDateTime.of(2026, 12, 1, 10, 45, 12, 100_000_000);
        LocalDateTime sameSecondLate = LocalDateTime.of(2026, 12, 1, 10, 45, 12, 850_000_000);

        EvidencePackage top = insertQueuedPackage(
                "京AV4000", new BigDecimal("95.00"), QueueTier.HIGH_PRIORITY, sameSecondLate
        );
        EvidencePackage firstSmallId = insertQueuedPackage(
                "京AV4001", new BigDecimal("85.00"), QueueTier.HIGH_PRIORITY, sameSecondEarly
        );
        EvidencePackage secondLargeIdSameMilli = insertQueuedPackage(
                "京AV4002", new BigDecimal("85.00"), QueueTier.HIGH_PRIORITY, sameSecondEarly
        );
        EvidencePackage thirdLaterMilliSameSecond = insertQueuedPackage(
                "京AV4003", new BigDecimal("85.00"), QueueTier.HIGH_PRIORITY, sameSecondLate
        );
        EvidencePackage bottom = insertQueuedPackage(
                "京AV4004", new BigDecimal("78.00"), QueueTier.HIGH_PRIORITY, sameSecondEarly
        );

        assertThat(firstSmallId.getId()).isLessThan(secondLargeIdSameMilli.getId());
        assertThat(PriorityQueueService.computeZSetScore(firstSmallId.getReviewValueScore(), firstSmallId.getCreatedAt()))
                .isEqualTo(PriorityQueueService.computeZSetScore(secondLargeIdSameMilli.getReviewValueScore(), secondLargeIdSameMilli.getCreatedAt()))
                .isEqualTo(PriorityQueueService.computeZSetScore(thirdLaterMilliSameSecond.getReviewValueScore(), thirdLaterMilliSameSecond.getCreatedAt()));

        priorityQueueService.enqueue(thirdLaterMilliSameSecond);
        priorityQueueService.enqueue(secondLargeIdSameMilli);
        priorityQueueService.enqueue(firstSmallId);
        priorityQueueService.enqueue(bottom);
        priorityQueueService.enqueue(top);

        List<String> expectedOrder = List.of(
                String.valueOf(top.getId()),
                String.valueOf(firstSmallId.getId()),
                String.valueOf(secondLargeIdSameMilli.getId()),
                String.valueOf(thirdLaterMilliSameSecond.getId()),
                String.valueOf(bottom.getId())
        );

        List<String> paginatedIds = new ArrayList<>();
        for (int page = 1; page <= 3; page++) {
            MvcResult res = mockMvc.perform(get("/api/v1/officer/queue")
                            .param("tier", "HIGH_PRIORITY")
                            .param("status", "QUEUED")
                            .param("page", String.valueOf(page))
                            .param("size", "2")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(5))
                    .andReturn();
            JsonNode records = jsonMapper.readTree(res.getResponse().getContentAsString())
                    .get("data").get("records");
            for (JsonNode item : records) {
                paginatedIds.add(item.get("packageId").asString());
            }
        }
        assertThat(paginatedIds).containsExactlyElementsOf(expectedOrder);

        MvcResult fullPage = mockMvc.perform(get("/api/v1/officer/queue")
                        .param("tier", "HIGH_PRIORITY")
                        .param("status", "QUEUED")
                        .param("page", "1")
                        .param("size", "10")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andReturn();
        List<String> fullIds = new ArrayList<>();
        for (JsonNode item : jsonMapper.readTree(fullPage.getResponse().getContentAsString()).get("data").get("records")) {
            fullIds.add(item.get("packageId").asString());
        }
        assertThat(fullIds).containsExactlyElementsOf(expectedOrder);

        MvcResult plateFiltered = mockMvc.perform(get("/api/v1/officer/queue")
                        .param("tier", "HIGH_PRIORITY")
                        .param("status", "QUEUED")
                        .param("plate", "京a·v-4002")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andReturn();
        assertThat(jsonMapper.readTree(plateFiltered.getResponse().getContentAsString())
                .get("data").get("records").get(0).get("packageId").asString())
                .isEqualTo(String.valueOf(secondLargeIdSameMilli.getId()));
    }

    @Test
    @Order(6)
    void valkeyOutageAutomaticallyDegradesQueueListingAndClaimToDatabase() throws Exception {
        clearAllQueuedInDbAndValkey();

        LocalDateTime t0 = LocalDateTime.of(2026, 12, 1, 11, 0, 0);
        EvidencePackage p1 = insertQueuedPackage("京AV3001", new BigDecimal("81.00"), QueueTier.HIGH_PRIORITY, t0);
        EvidencePackage p2 = insertQueuedPackage("京AV3002", new BigDecimal("93.00"), QueueTier.HIGH_PRIORITY, t0.plusSeconds(10));
        priorityQueueService.enqueue(p1);
        priorityQueueService.enqueue(p2);

        VALKEY.stop();

        MvcResult degradedQueue = mockMvc.perform(get("/api/v1/officer/queue")
                        .param("tier", "HIGH_PRIORITY")
                        .param("status", "QUEUED")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andReturn();

        JsonNode records = jsonMapper.readTree(degradedQueue.getResponse().getContentAsString())
                .get("data").get("records");
        assertThat(records.get(0).get("packageId").asString()).isEqualTo(String.valueOf(p2.getId()));
        assertThat(records.get(1).get("packageId").asString()).isEqualTo(String.valueOf(p1.getId()));

        mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", p2.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVIEWING"));

        mockMvc.perform(get("/api/v1/internal/orchestrator/health")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.backendStatus").value("UP"))
                .andExpect(jsonPath("$.data.databaseStatus").value("UP"))
                .andExpect(jsonPath("$.data.redisStatus").value("DOWN"));
    }

    private void clearAllQueuedInDbAndValkey() {
        EvidencePackage dummy = new EvidencePackage();
        evidencePackageMapper.update(
                dummy,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .in(EvidencePackage::getStatus, List.of(
                                PackageStatus.QUEUED.name(),
                                PackageStatus.REVIEWING.name()
                        ))
                        .set(EvidencePackage::getStatus, PackageStatus.REJECTED.name())
        );
        if (VALKEY.isRunning()) {
            for (QueueTier t : QueueTier.values()) {
                stringRedisTemplate.delete(PriorityQueueService.queueKey(t));
            }
        }
    }

    private EvidencePackage insertQueuedPackage(
            String plate,
            BigDecimal score,
            QueueTier tier,
            LocalDateTime createdAt
    ) {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setPackageNo("ZS20261202VK" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        pkg.setReporterId(1L);
        pkg.setReportedPlate(plate);
        pkg.setDetectedPlate(plate);
        pkg.setLocationText("Valkey测试路段");
        pkg.setDistrictCode("110105");
        pkg.setStatus(PackageStatus.QUEUED.name());
        pkg.setIsDuplicate(false);
        pkg.setPackageHash("b".repeat(64));
        pkg.setCompletenessScore(new BigDecimal("100.00"));
        pkg.setDefectPenalty(new BigDecimal("0.00"));
        pkg.setVisionConfidence(new BigDecimal("90.00"));
        pkg.setHotspotScore(new BigDecimal("40.00"));
        pkg.setReviewValueScore(score);
        pkg.setQueueTier(tier.name());
        pkg.setSystemSuggestion(SystemSuggestion.SUGGEST_PRIORITY_REVIEW.name());
        pkg.setAiDegraded(false);
        pkg.setVersion(0);
        evidencePackageMapper.insert(pkg);

        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, pkg.getId())
                        .set(EvidencePackage::getCreatedAt, createdAt)
        );
        return evidencePackageMapper.selectById(pkg.getId());
    }

    private String login(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("accessToken").asString();
    }
}
