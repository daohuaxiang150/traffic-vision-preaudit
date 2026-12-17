package com.zhengshen;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.admin.AdminGovernanceService;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateUserStatusRequest;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.PreauditOpinion;
import com.zhengshen.entity.ReviewSignoffLog;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.PreauditOpinionMapper;
import com.zhengshen.mapper.ReviewSignoffLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReviewSignoffAndAdminIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private EvidencePackageMapper evidencePackageMapper;
    @Autowired
    private EvidenceMediaMapper evidenceMediaMapper;
    @Autowired
    private PreauditDefectMapper preauditDefectMapper;
    @Autowired
    private PreauditOpinionMapper preauditOpinionMapper;
    @Autowired
    private ReviewSignoffLogMapper reviewSignoffLogMapper;
    @Autowired
    private AdminGovernanceService adminGovernanceService;

    private String citizenToken;
    private String officer1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        citizenToken = login("citizen01", "Citizen@2026");
        officer1Token = login("officer01", "Officer@2026");
        adminToken = login("admin01", "Admin@2026");
    }

    @Test
    void pureDbOptimisticLockConcurrentClaimYieldsOneSuccessAndSevenConflicts() throws Exception {
        EvidencePackage pkg = createQueuedPackageWithMediaAndOpinion();

        int contenders = 8;
        List<String> officerTokens = new ArrayList<>(contenders);
        for (int i = 1; i <= contenders; i++) {
            String uname = "conc_officer_" + i + "_" + UUID.randomUUID().toString().substring(0, 6);
            createUserViaAdmin(uname, "Officer@2026", "并发民警" + i, "JC3000" + i, "ROLE_OFFICER");
            officerTokens.add(login(uname, "Officer@2026"));
        }

        CountDownLatch ready = new CountDownLatch(contenders);
        CountDownLatch startGun = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(contenders);

        record ClaimResult(int httpStatus, String code) {
        }

        List<Callable<ClaimResult>> tasks = new ArrayList<>(contenders);
        for (String token : officerTokens) {
            tasks.add(() -> {
                ready.countDown();
                assertThat(startGun.await(5, TimeUnit.SECONDS)).isTrue();
                MvcResult res = mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                        .andReturn();
                int st = res.getResponse().getStatus();
                String code = jsonMapper.readTree(res.getResponse().getContentAsString()).get("code").asString();
                return new ClaimResult(st, code);
            });
        }

        List<Future<ClaimResult>> futures = new ArrayList<>(contenders);
        for (Callable<ClaimResult> t : tasks) {
            futures.add(pool.submit(t));
        }
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        startGun.countDown();

        int okCount = 0;
        int conflictCount = 0;
        for (Future<ClaimResult> f : futures) {
            ClaimResult r = f.get(10, TimeUnit.SECONDS);
            if (r.httpStatus() == 200 && "OK".equals(r.code())) {
                okCount++;
            } else if (r.httpStatus() == 409 && "STATE_CONFLICT".equals(r.code())) {
                conflictCount++;
            }
        }
        pool.shutdownNow();

        assertThat(okCount).isEqualTo(1);
        assertThat(conflictCount).isEqualTo(contenders - 1);

        EvidencePackage after = evidencePackageMapper.selectById(pkg.getId());
        assertThat(after.getStatus()).isEqualTo(PackageStatus.REVIEWING.name());
        assertThat(after.getAssignedOfficerId()).isNotNull();
        assertThat(after.getVersion()).isEqualTo(1);
    }

    @Test
    void signoffEnforcesHolderOfficerBadgeReasonOptimisticLockAndBlocksAdminProxy() throws Exception {
        EvidencePackage pkg = createQueuedPackageWithMediaAndOpinion();

        String officer2Uname = "holder_peer_" + UUID.randomUUID().toString().substring(0, 6);
        createUserViaAdmin(officer2Uname, "Officer@2026", "张协审", "JC10002", "ROLE_OFFICER");
        String officer2Token = login(officer2Uname, "Officer@2026");

        String noBadgeUname = "nobadge_off_" + UUID.randomUUID().toString().substring(0, 6);
        createUserViaAdmin(noBadgeUname, "Officer@2026", "无警号员", null, "ROLE_OFFICER");
        String noBadgeOfficerToken = login(noBadgeUname, "Officer@2026");

        mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + noBadgeOfficerToken))
                .andExpect(status().isForbidden());

        MvcResult claimRes = mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andReturn();
        int reviewingVersion = jsonMapper.readTree(claimRes.getResponse().getContentAsString())
                .get("data").get("version").asInt();

        mockMvc.perform(get("/api/v1/officer/reviews/{id}", pkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(reviewingVersion))
                .andExpect(jsonPath("$.data.aiDegraded").value(false))
                .andExpect(jsonPath("$.data.mediaList[0].accessUrl").isNotEmpty())
                .andExpect(jsonPath("$.data.mediaList[0].visionAnnotations.length()").value(1));

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", pkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ADOPTED\",\"version\":" + reviewingVersion + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", pkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ADOPTED\",\"version\":" + reviewingVersion + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer2Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", pkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"RETURNED_FOR_CORRECTION\",\"revisedOpinionText\":\"   \",\"version\":" + reviewingVersion + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", pkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ADOPTED\",\"version\":" + (reviewingVersion + 5) + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OPTIMISTIC_LOCK_FAILED"));

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", pkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"RETURNED_FOR_CORRECTION\",\"revisedOpinionText\":\"请补充含清晰禁停标志的远景照片\",\"version\":" + reviewingVersion + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETURNED_FOR_CORRECTION"))
                .andExpect(jsonPath("$.data.finalDecision").value("RETURNED_FOR_CORRECTION"))
                .andExpect(jsonPath("$.data.finalOfficerId").value("2"))
                .andExpect(jsonPath("$.data.version").value(reviewingVersion + 1))
                .andExpect(jsonPath("$.data.logId").isNotEmpty());

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", pkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"ADOPTED\",\"version\":" + (reviewingVersion + 1) + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));

        List<ReviewSignoffLog> logs = reviewSignoffLogMapper.selectList(
                new LambdaQueryWrapper<ReviewSignoffLog>()
                        .eq(ReviewSignoffLog::getPackageId, pkg.getId())
                        .eq(ReviewSignoffLog::getAction, "SIGN_OFF")
        );
        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst().getOfficerBadgeNo()).isEqualTo("JC10001");
        assertThat(logs.getFirst().getOpinionSnapshot()).isEqualTo("请补充含清晰禁停标志的远景照片");

        mockMvc.perform(get("/api/v1/officer/reviews/logs")
                        .param("packageId", String.valueOf(pkg.getId()))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));

        mockMvc.perform(get("/api/v1/officer/reviews/my-stats")
                        .param("days", "30")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.returnedCount").isNumber())
                .andExpect(jsonPath("$.data.avgReviewMinutes").isNumber());
    }

    @Test
    void adminGovernanceCrudWeightValidationAndAnalyticsEmptySafeDivision() throws Exception {
        long waitDeadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < waitDeadline) {
            Long activeCount = evidencePackageMapper.selectCount(
                    new LambdaQueryWrapper<EvidencePackage>().in(
                            EvidencePackage::getStatus,
                            List.of(
                                    PackageStatus.UPLOADED.name(),
                                    PackageStatus.METADATA_PARSED.name(),
                                    PackageStatus.RULE_CHECKED.name(),
                                    PackageStatus.PREAUDIT_COMPLETED.name()
                            )
                    )
            );
            if (activeCount == null || activeCount == 0L) {
                break;
            }
            Thread.sleep(25L);
        }
        evidencePackageMapper.delete(null);
        preauditDefectMapper.delete(null);

        mockMvc.perform(get("/api/v1/admin/analytics/overview")
                        .param("days", "7")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalPackages").value(0))
                .andExpect(jsonPath("$.data.avgReviewValueScore").value(0.0))
                .andExpect(jsonPath("$.data.adoptRate").value(0.0));

        mockMvc.perform(get("/api/v1/admin/analytics/defects")
                        .param("days", "7")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        mockMvc.perform(get("/api/v1/admin/analytics/heatmap")
                        .param("days", "7")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        mockMvc.perform(get("/api/v1/admin/analytics/trend")
                        .param("days", "7")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(7))
                .andExpect(jsonPath("$.data[0].uploadedCount").value(0));

        createQueuedPackageWithMediaAndOpinion();
        mockMvc.perform(get("/api/v1/admin/analytics/overview")
                        .param("days", "7")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalPackages").value(1))
                .andExpect(jsonPath("$.data.highPriorityCount").value(1));

        mockMvc.perform(put("/api/v1/admin/weights")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "wCompleteness": 0.45,
                                  "wDefect": 0.35,
                                  "wVision": 0.20,
                                  "wHotspot": 0.15,
                                  "tierHighMin": 75,
                                  "tierMinorMin": 40
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEIGHT_SUM_INVALID"));

        mockMvc.perform(put("/api/v1/admin/weights")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "wCompleteness": 0.30,
                                  "wDefect": 0.35,
                                  "wVision": 0.20,
                                  "wHotspot": 0.15,
                                  "tierHighMin": 40,
                                  "tierMinorMin": 75
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(put("/api/v1/admin/weights")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "wCompleteness": 0.25,
                                  "wDefect": 0.35,
                                  "wVision": 0.25,
                                  "wHotspot": 0.15,
                                  "tierHighMin": 76,
                                  "tierMinorMin": 42
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.wCompleteness").value(0.25))
                .andExpect(jsonPath("$.data.tierHighMin").value(76.0));

        mockMvc.perform(put("/api/v1/admin/weights")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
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

        mockMvc.perform(put("/api/v1/admin/rules/R02_PHOTO_MIN_INTERVAL_SEC")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"ruleValue\":\"10\",\"enabled\":true}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleCode").value("R02_PHOTO_MIN_INTERVAL_SEC"));

        String clauseCode = "CLAUSE_TEST_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        MvcResult createClauseRes = mockMvc.perform(post("/api/v1/admin/clauses")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clauseCode": "%s",
                                  "regulationName": "测试取证规范",
                                  "articleNo": "第九十九条",
                                  "clauseText": "测试条文原文内容",
                                  "defectCodeRef": "VISION_OVEREXPOSED",
                                  "templatePhrase": "检出高光过曝风险，建议人工核对原图。",
                                  "enabled": true
                                }
                                """.formatted(clauseCode))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        String clauseId = jsonMapper.readTree(createClauseRes.getResponse().getContentAsString())
                .get("data").get("id").asString();

        mockMvc.perform(put("/api/v1/admin/clauses/{id}", clauseId)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "clauseCode": "%s",
                                  "regulationName": "测试取证规范修订",
                                  "articleNo": "第九十九条",
                                  "clauseText": "测试条文原文内容修订",
                                  "defectCodeRef": null,
                                  "templatePhrase": "通用辅助核查提示。",
                                  "enabled": false
                                }
                                """.formatted(clauseCode))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defectCodeRef").isEmpty())
                .andExpect(jsonPath("$.data.enabled").value(false));

        mockMvc.perform(delete("/api/v1/admin/clauses/{id}", clauseId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));

        String newAdminManagedUser = "managed_u_" + UUID.randomUUID().toString().substring(0, 6);
        String createdUserId = createUserViaAdmin(
                newAdminManagedUser, "Officer@2026", "待停用民警", "JC49999", "ROLE_OFFICER"
        );

        mockMvc.perform(patch("/api/v1/admin/users/{id}/status", createdUserId)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\"}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISABLED"));

        mockMvc.perform(put("/api/v1/admin/weights")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "wCompleteness": 0.25005,
                                  "wDefect": 0.25005,
                                  "wVision": 0.25005,
                                  "wHotspot": 0.24995,
                                  "tierHighMin": 75,
                                  "tierMinorMin": 40
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("WEIGHT_SUM_INVALID"));

        mockMvc.perform(patch("/api/v1/admin/users/{id}/status", 3L)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\"}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(put("/api/v1/admin/users/{id}", 3L)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "realName": "王管理",
                                  "role": "ROLE_OFFICER"
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        assertThatThrownBy(() -> adminGovernanceService.updateUserStatus(
                3L,
                new AdminUpdateUserStatusRequest("DISABLED")
        ))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        mockMvc.perform(put("/api/v1/admin/users/{id}", createdUserId)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "realName": "待停用民警",
                                  "badgeNo": "JC49999",
                                  "role": "ROLE_OFFICER",
                                  "password": "        "
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(put("/api/v1/admin/rules/R01_PHOTO_MIN_COUNT")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"ruleValue\":\"0\",\"enabled\":true}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(put("/api/v1/admin/rules/R04_MAX_REPORT_DELAY_HOURS")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"ruleValue\":\"9000\",\"enabled\":true}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        String dupBadgeUser = "dup_badge_" + UUID.randomUUID().toString().substring(0, 6);
        mockMvc.perform(post("/api/v1/admin/users")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username": "%s",
                                  "password": "Officer@2026",
                                  "realName": "重复警号测试",
                                  "badgeNo": "JC10001",
                                  "role": "ROLE_OFFICER"
                                }
                                """.formatted(dupBadgeUser))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("警号已存在"));

        mockMvc.perform(put("/api/v1/admin/users/{id}", createdUserId)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "realName": "待停用民警",
                                  "badgeNo": "JC10001",
                                  "role": "ROLE_OFFICER"
                                }
                                """)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.message").value("警号已存在"));

        createUserViaAdmin("null_badge_a_" + UUID.randomUUID().toString().substring(0, 6), "Citizen@2026", "无警号市民A", null, "ROLE_CITIZEN");
        createUserViaAdmin("null_badge_b_" + UUID.randomUUID().toString().substring(0, 6), "Citizen@2026", "无警号市民B", "   ", "ROLE_CITIZEN");

        EvidencePackage noOpinionPkg = createQueuedPackageWithMediaAndOpinion();
        preauditOpinionMapper.delete(
                new LambdaQueryWrapper<PreauditOpinion>().eq(PreauditOpinion::getPackageId, noOpinionPkg.getId())
        );
        MvcResult claimNoOpinion = mockMvc.perform(post("/api/v1/officer/queue/{id}/claim", noOpinionPkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk())
                .andReturn();
        int noOpVersion = jsonMapper.readTree(claimNoOpinion.getResponse().getContentAsString())
                .get("data").get("version").asInt();

        mockMvc.perform(post("/api/v1/officer/reviews/{id}/signoff", noOpinionPkg.getId())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"RETURNED_FOR_CORRECTION\",\"revisedOpinionText\":\"该车确认违章需补充材料\",\"version\":" + noOpVersion + "}")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officer1Token))
                .andExpect(status().isOk());

        PreauditOpinion createdOpinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>().eq(PreauditOpinion::getPackageId, noOpinionPkg.getId())
        );
        assertThat(createdOpinion).isNotNull();
        assertThat(createdOpinion.getGuardTriggered()).isTrue();
        assertThat(createdOpinion.getSummaryText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);
        assertThat(createdOpinion.getSummaryText()).doesNotContain("确认违章");
    }

    private EvidencePackage createQueuedPackageWithMediaAndOpinion() {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setPackageNo("ZS20261202RV" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        pkg.setReporterId(1L);
        pkg.setReportedPlate("京AR8801");
        pkg.setDetectedPlate("京AR8801");
        pkg.setLocationText("北京市朝阳区东三环中路");
        pkg.setDistrictCode("110105");
        pkg.setStatus(PackageStatus.QUEUED.name());
        pkg.setIsDuplicate(false);
        pkg.setPackageHash("c".repeat(64));
        pkg.setCompletenessScore(new BigDecimal("100.00"));
        pkg.setDefectPenalty(new BigDecimal("0.00"));
        pkg.setVisionConfidence(new BigDecimal("88.00"));
        pkg.setHotspotScore(new BigDecimal("20.00"));
        pkg.setReviewValueScore(new BigDecimal("85.60"));
        pkg.setQueueTier(QueueTier.HIGH_PRIORITY.name());
        pkg.setSystemSuggestion(SystemSuggestion.SUGGEST_PRIORITY_REVIEW.name());
        pkg.setAiDegraded(false);
        pkg.setVersion(0);
        evidencePackageMapper.insert(pkg);

        EvidenceMedia media = new EvidenceMedia();
        media.setPackageId(pkg.getId());
        media.setMediaType(MediaType.PHOTO.name());
        media.setOriginalFilename("ev1.jpg");
        media.setStorageKey("2026/12/ev1-" + UUID.randomUUID() + ".jpg");
        media.setMimeType("image/jpeg");
        media.setFileSize(123456L);
        media.setSha256Hash("d".repeat(64));
        media.setVisionAnnotationsJson(jsonMapper.writeValueAsString(List.of(
                Map.of(
                        "x", 0.2,
                        "y", 0.3,
                        "w", 0.4,
                        "h", 0.3,
                        "label", "plate:京AR8801",
                        "category", "PLATE",
                        "confidence", 0.94
                )
        )));
        evidenceMediaMapper.insert(media);

        PreauditDefect defect = new PreauditDefect();
        defect.setPackageId(pkg.getId());
        defect.setMediaId(media.getId());
        defect.setDefectCode(DefectCode.VISION_IMAGE_BLUR.name());
        defect.setDefectName(DefectCode.VISION_IMAGE_BLUR.getDefaultName());
        defect.setSeverity(DefectSeverity.SOFT.name());
        defect.setSource(DefectSource.VISION_AI.name());
        defect.setDetailMessage("局部轻微模糊");
        preauditDefectMapper.insert(defect);

        PreauditOpinion opinion = new PreauditOpinion();
        opinion.setPackageId(pkg.getId());
        opinion.setSummaryText("系统自动预审辅助摘要文本");
        opinion.setReasoningMarkdown("### 预审摘要\n辅助参考");
        opinion.setCitedClausesJson("[]");
        opinion.setGenerationMode("RULE_TEMPLATE");
        opinion.setGuardTriggered(false);
        preauditOpinionMapper.insert(opinion);

        return pkg;
    }

    private String createUserViaAdmin(
            String username,
            String password,
            String realName,
            String badgeNo,
            String role
    ) throws Exception {
        String badgeJson = badgeNo == null ? "null" : "\"" + badgeNo + "\"";
        String payload = """
                {
                  "username": "%s",
                  "password": "%s",
                  "realName": "%s",
                  "badgeNo": %s,
                  "role": "%s"
                }
                """.formatted(username, password, realName, badgeJson, role);

        MvcResult res = mockMvc.perform(post("/api/v1/admin/users")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("id").asString();
    }

    private String login(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("accessToken").asString();
    }
}
