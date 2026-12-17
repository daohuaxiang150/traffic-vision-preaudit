package com.zhengshen;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.GenerationMode;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.util.Sha256Util;
import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.PreauditOpinion;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.PreauditOpinionMapper;
import com.zhengshen.orchestrator.PipelineLockManager;
import com.zhengshen.orchestrator.PreauditOrchestratorService;
import com.zhengshen.storage.MediaStorageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrchestratorWireMockIntegrationTest {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter EXIF_DT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private ZhengshenProperties properties;
    @Autowired
    private EvidencePackageMapper evidencePackageMapper;
    @Autowired
    private EvidenceMediaMapper evidenceMediaMapper;
    @Autowired
    private PreauditDefectMapper preauditDefectMapper;
    @Autowired
    private PreauditOpinionMapper preauditOpinionMapper;
    @Autowired
    private MediaStorageService mediaStorageService;
    @Autowired
    private PreauditOrchestratorService orchestratorService;
    @Autowired
    private PipelineLockManager pipelineLockManager;
    @Autowired
    private ComplianceOutputGuard complianceOutputGuard;

    private WireMockServer wireMockServer;
    private String citizenToken;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        wireMockServer = new WireMockServer(wireMockConfig().dynamicPort());
        wireMockServer.start();

        properties.getAiService().setUrl(wireMockServer.baseUrl());
        properties.getAiService().setVisionTimeoutMs(400);
        properties.getAiService().setOpinionTimeoutMs(400);
        properties.getAiService().setVisionHardTimeoutMs(0);
        properties.getAiService().setOpinionHardTimeoutMs(0);
        properties.getAiService().setConnectTimeoutMs(250);
        properties.getAiService().setHealthTimeoutMs(300);
        properties.getAiService().setMaxRetries(1);
        properties.getAiService().setRetryDelayMs(30);

        citizenToken = login("citizen01", "Citizen@2026");
        adminToken = login("admin01", "Admin@2026");
    }

    @AfterEach
    void tearDown() {
        properties.getAiService().setUrl("http://localhost:18001");
        properties.getAiService().setVisionTimeoutSeconds(15);
        properties.getAiService().setVisionTimeoutMs(0);
        properties.getAiService().setOpinionTimeoutMs(0);
        properties.getAiService().setVisionHardTimeoutMs(0);
        properties.getAiService().setOpinionHardTimeoutMs(0);
        properties.getAiService().setConnectTimeoutMs(250);
        properties.getAiService().setHealthTimeoutMs(300);
        properties.getAiService().setMaxRetries(1);
        properties.getAiService().setRetryDelayMs(30);
        if (wireMockServer != null) {
            wireMockServer.stop();
            wireMockServer = null;
        }
    }

    @Test
    void fullChainNormalFlowDownsamplesInMemoryQueriesClausesAfterVisionAndMergesVideoKeyframes() throws Exception {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        byte[] photo1 = injectExifDateTime(makeUniqueJpeg(2200, 1650, new Color(40, 90, 150)), now.minusMinutes(5));
        byte[] photo2 = injectExifDateTime(makeUniqueJpeg(2200, 1650, new Color(60, 110, 170)), now.minusMinutes(4).minusSeconds(30));
        String originalSha1 = Sha256Util.sha256Hex(photo1);

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "vision_confidence": 91.50,
                                  "sub_scores": {"blur": 92.0, "exposure": 100.0, "detection": 88.0, "plate_ocr": 93.0, "authenticity": 100.0},
                                  "detected_plate": "京AW1001",
                                  "plate_confidence": 0.93,
                                  "plate_matched": true,
                                  "vehicle_detected": true,
                                  "vehicle_count": 1,
                                  "vehicle_consistency_score": 0.89,
                                  "reference_visible": true,
                                  "suspected_reshoot": false,
                                  "detector_engine_used": "yolox",
                                  "ocr_engine_used": "rapidocr",
                                  "media_annotations": [],
                                  "defects": []
                                }
                                """)));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "summary_text": "证据包要素完整清晰，建议审核民警优先人工复核确认。",
                                  "reasoning_markdown": "### 预审摘要\\n- 未检出瑕疵，建议优先人工复核。",
                                  "cited_clauses": [{"clause_code": "CLAUSE_GEN_157_22", "regulation_name": "道路交通安全违法行为处理程序规定（公安部令第157号）", "article_no": "第二十二条"}],
                                  "generation_mode": "RULE_TEMPLATE",
                                  "guard_triggered": false
                                }
                                """)));

        String plate = "京AW1001";
        Long pkgId = uploadTwoPhotoPackage(plate, photo1, photo2);

        EvidencePackage queued = awaitPackageStatus(pkgId, PackageStatus.QUEUED, 8000L);
        assertThat(queued.getAiDegraded()).isFalse();
        assertThat(queued.getDetectedPlate()).isEqualTo(plate);
        assertThat(queued.getCompletenessScore()).isEqualByComparingTo("100.00");
        assertThat(queued.getDefectPenalty()).isEqualByComparingTo("0.00");
        assertThat(queued.getVisionConfidence()).isEqualByComparingTo("91.50");
        assertThat(queued.getQueueTier()).isEqualTo(QueueTier.HIGH_PRIORITY.name());

        List<EvidenceMedia> storedMedia = evidenceMediaMapper.selectList(
                new LambdaQueryWrapper<EvidenceMedia>()
                        .eq(EvidenceMedia::getPackageId, pkgId)
                        .orderByAsc(EvidenceMedia::getId)
        );
        byte[] storedRawBytes = mediaStorageService.readAll(storedMedia.getFirst().getStorageKey());
        assertThat(Sha256Util.sha256Hex(storedRawBytes)).isEqualTo(originalSha1);

        List<LoggedRequest> visionReqs = wireMockServer.findAll(postRequestedFor(urlEqualTo("/internal/v1/vision/inspect")));
        assertThat(visionReqs).hasSize(1);
        JsonNode sentVisionJson = jsonMapper.readTree(visionReqs.getFirst().getBodyAsString());
        byte[] sentImgBytes = Base64.getDecoder().decode(
                sentVisionJson.get("images").get(0).get("image_base64").asString()
        );
        BufferedImage sentDecoded = ImageIO.read(new ByteArrayInputStream(sentImgBytes));
        assertThat(sentDecoded.getWidth()).isEqualTo(1600);
        assertThat(sentDecoded.getHeight()).isEqualTo(1200);

        List<LoggedRequest> opinionReqs = wireMockServer.findAll(postRequestedFor(urlEqualTo("/internal/v1/opinion/generate")));
        assertThat(opinionReqs).hasSize(1);
        JsonNode sentOpinionJson = jsonMapper.readTree(opinionReqs.getFirst().getBodyAsString());
        assertThat(sentOpinionJson.get("clauses").size()).isGreaterThanOrEqualTo(2);

        PreauditOpinion opinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>().eq(PreauditOpinion::getPackageId, pkgId)
        );
        assertThat(opinion.getGenerationMode()).isEqualTo(GenerationMode.RULE_TEMPLATE.name());
        assertThat(opinion.getGuardTriggered()).isFalse();
        assertThat(opinion.getSummaryText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);

        wireMockServer.resetAll();
        String recentVideoIso = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'.000000Z'")
                .withZone(ZoneOffset.UTC)
                .format(Instant.now().minusSeconds(300));
        byte[] videoBytes = generateSyntheticMp4(recentVideoIso, 14);
        MvcResult videoUploadRes = mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "compliant14s.mp4", "video/mp4", videoBytes))
                        .param("reportedPlate", "京AW1099")
                        .param("locationText", "北京市海淀区学院路")
                        .param("districtCode", "110108")
                        .param("gpsLng", "116.351234")
                        .param("gpsLat", "39.991234")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andReturn();
        Long videoPkgId = Long.parseLong(jsonMapper.readTree(videoUploadRes.getResponse().getContentAsString())
                .get("data").get("packageId").asString());
        awaitPackageStatus(videoPkgId, PackageStatus.QUEUED, 8000L);

        EvidenceMedia videoMedia = evidenceMediaMapper.selectOne(
                new LambdaQueryWrapper<EvidenceMedia>().eq(EvidenceMedia::getPackageId, videoPkgId)
        );

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "vision_confidence": 85.0,
                                  "sub_scores": {"blur": 80.0, "exposure": 90.0, "detection": 85.0, "plate_ocr": 88.0, "authenticity": 100.0},
                                  "detected_plate": "京AW1099",
                                  "plate_confidence": 0.88,
                                  "plate_matched": true,
                                  "vehicle_detected": true,
                                  "vehicle_count": 1,
                                  "vehicle_consistency_score": 0.90,
                                  "reference_visible": true,
                                  "suspected_reshoot": false,
                                  "detector_engine_used": "yolox",
                                  "ocr_engine_used": "rapidocr",
                                  "media_annotations": [
                                    {"media_id": "%d", "keyframe_index": 0, "annotations": [{"x": 0.1, "y": 0.2, "w": 0.5, "h": 0.4, "label": "vehicle:car", "category": "VEHICLE", "confidence": 0.91}]},
                                    {"media_id": "%d", "keyframe_index": 1, "annotations": [{"x": 0.2, "y": 0.5, "w": 0.2, "h": 0.1, "label": "plate:京AW1099", "category": "PLATE", "confidence": 0.88}]},
                                    {"media_id": "%d", "keyframe_index": 2, "annotations": [{"x": 0.7, "y": 0.1, "w": 0.1, "h": 0.2, "label": "reference:stop_sign", "category": "REFERENCE", "confidence": 0.84}]}
                                  ],
                                  "defects": [
                                    {"media_id": "%d", "keyframe_index": 1, "defect_code": "VISION_IMAGE_BLUR", "defect_name": "画面局部模糊", "severity": "SOFT", "detail_message": "中帧边缘轻微模糊", "confidence": 0.75, "bbox": {"x": 0.1, "y": 0.1, "w": 0.3, "h": 0.3, "label": "blur", "keyframe_index": 1}}
                                  ]
                                }
                                """.formatted(videoMedia.getId(), videoMedia.getId(), videoMedia.getId(), videoMedia.getId()))));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "summary_text": "视频关键帧检出轻微清晰度瑕疵，建议重点核查。",
                                  "reasoning_markdown": "### 视频核查\\n重点复核",
                                  "cited_clauses": [{"clause_code": "CLAUSE_VISION_BLUR_GAT832_51", "regulation_name": "GA/T 832-2014", "article_no": "第5.1条"}],
                                  "generation_mode": "RULE_TEMPLATE",
                                  "guard_triggered": false
                                }
                                """)));

        mockMvc.perform(post("/api/v1/internal/orchestrator/packages/{id}/rerun", videoPkgId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());

        awaitPackageStatus(videoPkgId, PackageStatus.QUEUED, 8000L);
        EvidenceMedia updatedVideoMedia = evidenceMediaMapper.selectById(videoMedia.getId());
        JsonNode mergedAnnotations = jsonMapper.readTree(updatedVideoMedia.getVisionAnnotationsJson());
        assertThat(mergedAnnotations.size()).isEqualTo(3);

        List<LoggedRequest> videoOpinionReqs = wireMockServer.findAll(postRequestedFor(urlEqualTo("/internal/v1/opinion/generate")));
        JsonNode videoClausesSent = jsonMapper.readTree(videoOpinionReqs.getLast().getBodyAsString()).get("clauses");
        List<String> sentClauseCodes = new ArrayList<>();
        for (JsonNode c : videoClausesSent) {
            sentClauseCodes.add(c.get("clause_code").asString());
        }
        assertThat(sentClauseCodes).contains("CLAUSE_VISION_BLUR_GAT832_51", "CLAUSE_GEN_157_22");
    }

    @Test
    void retryableRecoversTransient503AndDegradesOnTimeoutOrPersistent503() throws Exception {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        byte[] p1 = injectExifDateTime(makeUniqueJpeg(400, 300, Color.DARK_GRAY), now.minusMinutes(5));
        byte[] p2 = injectExifDateTime(makeUniqueJpeg(400, 300, Color.GRAY), now.minusMinutes(4).minusSeconds(20));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .inScenario("transient-vision")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(503).withBody("{\"detail\":\"busy\"}"))
                .willSetStateTo("RECOVERED"));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .inScenario("transient-vision")
                .whenScenarioStateIs("RECOVERED")
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "vision_confidence": 86.0,
                                  "sub_scores": {"blur": 86.0, "exposure": 90.0, "detection": 82.0, "plate_ocr": 86.0, "authenticity": 100.0},
                                  "detected_plate": "京AW2001",
                                  "plate_confidence": 0.86,
                                  "plate_matched": true,
                                  "vehicle_detected": true,
                                  "vehicle_count": 1,
                                  "vehicle_consistency_score": 0.85,
                                  "reference_visible": true,
                                  "suspected_reshoot": false,
                                  "detector_engine_used": "yolox",
                                  "ocr_engine_used": "rapidocr",
                                  "media_annotations": [],
                                  "defects": []
                                }
                                """)));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "summary_text": "瞬时重试恢复成功，建议人工复核。",
                                  "reasoning_markdown": "### 重试恢复",
                                  "cited_clauses": [],
                                  "generation_mode": "RULE_TEMPLATE",
                                  "guard_triggered": false
                                }
                                """)));

        Long retryPkgId = uploadTwoPhotoPackage("京AW2001", p1, p2);
        EvidencePackage retryQueued = awaitPackageStatus(retryPkgId, PackageStatus.QUEUED, 8000L);
        assertThat(retryQueued.getAiDegraded()).isFalse();
        wireMockServer.verify(2, postRequestedFor(urlEqualTo("/internal/v1/vision/inspect")));

        wireMockServer.resetAll();
        properties.getAiService().setVisionTimeoutMs(150);
        properties.getAiService().setOpinionTimeoutMs(150);

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withFixedDelay(450)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{}")));
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse().withStatus(503).withBody("{\"detail\":\"down\"}")));

        byte[] p3 = injectExifDateTime(makeUniqueJpeg(400, 300, Color.BLUE), now.minusMinutes(6));
        byte[] p4 = injectExifDateTime(makeUniqueJpeg(400, 300, Color.CYAN), now.minusMinutes(5).minusSeconds(20));
        Long degradedPkgId = uploadTwoPhotoPackage("京AW2002", p3, p4);

        EvidencePackage degradedQueued = awaitPackageStatus(degradedPkgId, PackageStatus.QUEUED, 8000L);
        assertThat(degradedQueued.getAiDegraded()).isTrue();
        assertThat(degradedQueued.getVisionConfidence()).isEqualByComparingTo("50.00");
        assertThat(degradedQueued.getStatusRemark()).isNotBlank();
        wireMockServer.verify(2, postRequestedFor(urlEqualTo("/internal/v1/vision/inspect")));
        wireMockServer.verify(2, postRequestedFor(urlEqualTo("/internal/v1/opinion/generate")));

        List<PreauditDefect> degradedDefects = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, degradedPkgId)
        );
        assertThat(degradedDefects)
                .extracting(PreauditDefect::getDefectCode)
                .contains(DefectCode.AI_SERVICE_DEGRADED.name());

        PreauditOpinion fallbackOpinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>().eq(PreauditOpinion::getPackageId, degradedPkgId)
        );
        assertThat(fallbackOpinion.getGenerationMode()).isEqualTo(GenerationMode.BACKEND_FALLBACK.name());
        assertThat(fallbackOpinion.getSummaryText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);
    }

    @Test
    void secondaryComplianceGuardBlocksUntrustedAiForbiddenWordsAndConcurrentDoubleRerunResetsAiDegraded() throws Exception {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        byte[] p1 = injectExifDateTime(makeUniqueJpeg(360, 270, new Color(120, 60, 90)), now.minusMinutes(5));
        byte[] p2 = injectExifDateTime(makeUniqueJpeg(360, 270, new Color(90, 120, 60)), now.minusMinutes(4).minusSeconds(20));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse().withStatus(503)));
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse().withStatus(503)));

        Long pkgId = uploadTwoPhotoPackage("京AW3001", p1, p2);
        EvidencePackage initiallyDegraded = awaitPackageStatus(pkgId, PackageStatus.QUEUED, 8000L);
        assertThat(initiallyDegraded.getAiDegraded()).isTrue();
        assertThat(initiallyDegraded.getStatusRemark()).isNotNull();

        wireMockServer.resetAll();
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withFixedDelay(80)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "vision_confidence": 90.0,
                                  "sub_scores": {"blur": 90.0, "exposure": 90.0, "detection": 90.0, "plate_ocr": 90.0, "authenticity": 90.0},
                                  "detected_plate": "京AW3001",
                                  "plate_confidence": 0.92,
                                  "plate_matched": true,
                                  "vehicle_detected": true,
                                  "vehicle_count": 1,
                                  "vehicle_consistency_score": 0.91,
                                  "reference_visible": true,
                                  "suspected_reshoot": false,
                                  "detector_engine_used": "yolox",
                                  "ocr_engine_used": "rapidocr",
                                  "media_annotations": [],
                                  "defects": []
                                }
                                """)));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "summary_text": "经核实该车违法成立，依法处以罚款200元并驾驶证记3分。",
                                  "reasoning_markdown": "### 结论\\n确认违章并生成罚单。",
                                  "cited_clauses": [{"clause_code": "CLAUSE_GEN_157_22", "regulation_name": "公安部令第157号", "article_no": "第二十二条"}],
                                  "generation_mode": "RULE_TEMPLATE",
                                  "guard_triggered": false
                                }
                                """)));

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch gun = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        Callable<Integer> rerunCall = () -> {
            ready.countDown();
            assertThat(gun.await(5, TimeUnit.SECONDS)).isTrue();
            return mockMvc.perform(post("/api/v1/internal/orchestrator/packages/{id}/rerun", pkgId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                    .andReturn()
                    .getResponse()
                    .getStatus();
        };

        Future<Integer> f1 = pool.submit(rerunCall);
        Future<Integer> f2 = pool.submit(rerunCall);
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        gun.countDown();

        List<Integer> statuses = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
        pool.shutdownNow();
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);

        EvidencePackage recovered = awaitPackageStatus(pkgId, PackageStatus.QUEUED, 8000L);
        assertThat(recovered.getAiDegraded()).isFalse();
        assertThat(recovered.getStatusRemark()).isNull();
        assertThat(recovered.getDetectedPlate()).isEqualTo("京AW3001");
        assertThat(recovered.getQueueTier()).isEqualTo(QueueTier.HIGH_PRIORITY.name());

        List<PreauditDefect> remainingDefects = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, pkgId)
        );
        assertThat(remainingDefects).isEmpty();

        PreauditOpinion guardedOpinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>().eq(PreauditOpinion::getPackageId, pkgId)
        );
        assertThat(guardedOpinion.getGenerationMode()).isEqualTo(GenerationMode.RULE_TEMPLATE.name());
        assertThat(guardedOpinion.getGuardTriggered()).isTrue();
        assertThat(complianceOutputGuard.containsForbiddenExpression(guardedOpinion.getSummaryText())).isFalse();
        assertThat(complianceOutputGuard.containsForbiddenExpression(guardedOpinion.getReasoningMarkdown())).isFalse();
        assertThat(guardedOpinion.getSummaryText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);

        EvidencePackage stuckPkg = new EvidencePackage();
        stuckPkg.setPackageNo("ZS20261202STUCK" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        stuckPkg.setReporterId(1L);
        stuckPkg.setReportedPlate("京AW3999");
        stuckPkg.setLocationText("卡滞测试地址");
        stuckPkg.setStatus(PackageStatus.RULE_CHECKED.name());
        stuckPkg.setIsDuplicate(false);
        stuckPkg.setAiDegraded(false);
        stuckPkg.setVersion(0);
        evidencePackageMapper.insert(stuckPkg);
        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, stuckPkg.getId())
                        .set(EvidencePackage::getUpdatedAt, now.minusMinutes(10))
        );

        int markedFailed = orchestratorService.markStalePackagesFailed(now);
        assertThat(markedFailed).isGreaterThanOrEqualTo(1);
        assertThat(evidencePackageMapper.selectById(stuckPkg.getId()).getStatus())
                .isEqualTo(PackageStatus.PREAUDIT_FAILED.name());

        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, stuckPkg.getId())
                        .set(EvidencePackage::getStatus, PackageStatus.REVIEWING.name())
        );
        mockMvc.perform(post("/api/v1/internal/orchestrator/packages/{id}/rerun", stuckPkg.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STATE_CONFLICT"));

        mockMvc.perform(post("/api/v1/internal/orchestrator/packages/{id}/rerun", 999999999L)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void twoPhotoSlowAiOver15sDegradesWithinRetryBoundOnVirtualThread() throws Exception {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        byte[] p1 = injectExifDateTime(makeUniqueJpeg(640, 480, new Color(30, 80, 120)), now.minusMinutes(5));
        byte[] p2 = injectExifDateTime(makeUniqueJpeg(640, 480, new Color(45, 95, 135)), now.minusMinutes(4).minusSeconds(35));

        properties.getAiService().setVisionTimeoutMs(0);
        properties.getAiService().setVisionTimeoutSeconds(15);
        properties.getAiService().setVisionHardTimeoutMs(0);
        properties.getAiService().setOpinionTimeoutMs(500);
        properties.getAiService().setMaxRetries(1);
        properties.getAiService().setRetryDelayMs(200);

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withFixedDelay(16_000)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{}")));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "summary_text": "AI 视觉超时降级，已转人工复核确认。",
                                  "reasoning_markdown": "### 降级复核\\n视觉阶段超时降级。",
                                  "cited_clauses": [],
                                  "generation_mode": "RULE_TEMPLATE",
                                  "guard_triggered": false
                                }
                                """)));

        long startMs = System.currentTimeMillis();
        Long pkgId = uploadTwoPhotoPackage("京AW5001", p1, p2);
        EvidencePackage queued = awaitPackageStatus(pkgId, PackageStatus.QUEUED, 40_000L);
        long elapsedMs = System.currentTimeMillis() - startMs;

        assertThat(elapsedMs).isGreaterThanOrEqualTo(29_000L).isLessThan(35_000L);
        assertThat(orchestratorService.wasExecutedOnVirtualThread(pkgId)).isTrue();
        assertThat(queued.getAiDegraded()).isTrue();
        assertThat(queued.getVisionConfidence()).isEqualByComparingTo("50.00");
        assertThat(queued.getQueueTier()).isEqualTo(QueueTier.MINOR_DEFECT_CHECK.name());
        wireMockServer.verify(2, postRequestedFor(urlEqualTo("/internal/v1/vision/inspect")));

        List<PreauditDefect> defects = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, pkgId)
        );
        assertThat(defects)
                .extracting(PreauditDefect::getDefectCode)
                .contains(DefectCode.AI_SERVICE_DEGRADED.name());
    }

    @Test
    void independentHardTimeoutDegradesImmediatelyAndLockedStaleVisionStageMarksFailed() throws Exception {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        byte[] p1 = injectExifDateTime(makeUniqueJpeg(480, 360, new Color(80, 50, 120)), now.minusMinutes(5));
        byte[] p2 = injectExifDateTime(makeUniqueJpeg(480, 360, new Color(95, 65, 135)), now.minusMinutes(4).minusSeconds(30));

        properties.getAiService().setVisionTimeoutMs(5_000);
        properties.getAiService().setVisionHardTimeoutMs(400);
        properties.getAiService().setOpinionTimeoutMs(400);
        properties.getAiService().setMaxRetries(1);
        properties.getAiService().setRetryDelayMs(50);

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withFixedDelay(4_000)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{}")));
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse().withStatus(503)));

        long startMs = System.currentTimeMillis();
        Long hardTimeoutPkgId = uploadTwoPhotoPackage("京AW5002", p1, p2);
        EvidencePackage degraded = awaitPackageStatus(hardTimeoutPkgId, PackageStatus.QUEUED, 5_000L);
        long elapsedMs = System.currentTimeMillis() - startMs;

        assertThat(elapsedMs).isLessThan(3_000L);
        assertThat(orchestratorService.wasExecutedOnVirtualThread(hardTimeoutPkgId)).isTrue();
        assertThat(degraded.getAiDegraded()).isTrue();
        assertThat(degraded.getVisionConfidence()).isEqualByComparingTo("50.00");

        EvidencePackage lockedStalePkg = new EvidencePackage();
        lockedStalePkg.setPackageNo("ZS20261202LOCKSTALE" + UUID.randomUUID().toString().replace("-", "").substring(0, 6));
        lockedStalePkg.setReporterId(1L);
        lockedStalePkg.setReportedPlate("京AW5003");
        lockedStalePkg.setLocationText("视觉阶段超时卡滞测试路段");
        lockedStalePkg.setStatus(PackageStatus.RULE_CHECKED.name());
        lockedStalePkg.setIsDuplicate(false);
        lockedStalePkg.setAiDegraded(false);
        lockedStalePkg.setVersion(0);
        evidencePackageMapper.insert(lockedStalePkg);
        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, lockedStalePkg.getId())
                        .set(EvidencePackage::getUpdatedAt, now.minusMinutes(6))
        );

        PipelineLockManager.LockHandle staleHandle = pipelineLockManager.tryAcquire(lockedStalePkg.getId());
        assertThat(staleHandle).isNotNull();
        orchestratorService.recordStageHeartbeat(lockedStalePkg.getId(), now.minusMinutes(6));

        int markedStale = orchestratorService.markStalePackagesFailed(now);
        assertThat(markedStale).isGreaterThanOrEqualTo(1);
        assertThat(evidencePackageMapper.selectById(lockedStalePkg.getId()).getStatus())
                .isEqualTo(PackageStatus.PREAUDIT_FAILED.name());
        assertThat(pipelineLockManager.isLocked(lockedStalePkg.getId())).isFalse();

        EvidencePackage lockedActivePkg = new EvidencePackage();
        lockedActivePkg.setPackageNo("ZS20261202LOCKACTV" + UUID.randomUUID().toString().replace("-", "").substring(0, 6));
        lockedActivePkg.setReporterId(1L);
        lockedActivePkg.setReportedPlate("京AW5004");
        lockedActivePkg.setLocationText("视觉阶段活跃心跳测试路段");
        lockedActivePkg.setStatus(PackageStatus.RULE_CHECKED.name());
        lockedActivePkg.setIsDuplicate(false);
        lockedActivePkg.setAiDegraded(false);
        lockedActivePkg.setVersion(0);
        evidencePackageMapper.insert(lockedActivePkg);
        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, lockedActivePkg.getId())
                        .set(EvidencePackage::getUpdatedAt, now.minusMinutes(6))
        );

        PipelineLockManager.LockHandle activeHandle = pipelineLockManager.tryAcquire(lockedActivePkg.getId());
        assertThat(activeHandle).isNotNull();
        try {
            orchestratorService.recordStageHeartbeat(lockedActivePkg.getId(), now.minusMinutes(1));
            orchestratorService.markStalePackagesFailed(now);
            assertThat(evidencePackageMapper.selectById(lockedActivePkg.getId()).getStatus())
                    .isEqualTo(PackageStatus.RULE_CHECKED.name());
        } finally {
            pipelineLockManager.release(activeHandle);
        }
    }

    @Test
    void spoofedRuleDefectCodesAreFilteredConfidenceClampedAndLockCasPreservesNewLock() throws Exception {
        LocalDateTime now = LocalDateTime.now(SHANGHAI_ZONE);
        byte[] p1 = injectExifDateTime(makeUniqueJpeg(400, 300, new Color(11, 66, 99)), now.minusMinutes(5));
        byte[] p2 = injectExifDateTime(makeUniqueJpeg(400, 300, new Color(22, 77, 110)), now.minusMinutes(4).minusSeconds(25));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "vision_confidence": 148.75,
                                  "sub_scores": {"blur": 70.0, "exposure": 90.0, "detection": 88.0, "plate_ocr": 92.0, "authenticity": 100.0},
                                  "detected_plate": "京AW6001",
                                  "plate_confidence": 0.92,
                                  "plate_matched": true,
                                  "vehicle_detected": true,
                                  "vehicle_count": 1,
                                  "vehicle_consistency_score": 0.90,
                                  "reference_visible": true,
                                  "suspected_reshoot": false,
                                  "detector_engine_used": "yolox",
                                  "ocr_engine_used": "rapidocr",
                                  "media_annotations": [],
                                  "defects": [
                                    {"defect_code": "R01_PHOTO_MIN_COUNT", "defect_name": "伪造规则瑕疵", "severity": "HARD", "detail_message": "spoofed", "confidence": 0.99},
                                    {"defect_code": "MEDIA_MODE_INVALID", "defect_name": "伪造模式瑕疵", "severity": "HARD", "detail_message": "spoofed", "confidence": 0.99},
                                    {"defect_code": "UNKNOWN_BOGUS_CODE", "defect_name": "未知瑕疵", "severity": "SOFT", "detail_message": "unknown", "confidence": 0.50},
                                    {"defect_code": "VISION_IMAGE_BLUR", "defect_name": "画面模糊", "severity": "SOFT", "detail_message": "轻微模糊", "confidence": 2.75}
                                  ]
                                }
                                """)));

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/internal/v1/opinion/generate"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "summary_text": "检出轻微清晰度瑕疵，建议人工核查。",
                                  "reasoning_markdown": "### 核查摘要\\n建议复核。",
                                  "cited_clauses": [],
                                  "generation_mode": "RULE_TEMPLATE",
                                  "guard_triggered": false
                                }
                                """)));

        Long pkgId = uploadTwoPhotoPackage("京AW6001", p1, p2);
        EvidencePackage queued = awaitPackageStatus(pkgId, PackageStatus.QUEUED, 8000L);
        assertThat(queued.getVisionConfidence()).isEqualByComparingTo("100.00");
        assertThat(queued.getQueueTier()).isEqualTo(QueueTier.MINOR_DEFECT_CHECK.name());

        List<PreauditDefect> persisted = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, pkgId)
        );
        assertThat(persisted).hasSize(1);
        assertThat(persisted.getFirst().getDefectCode()).isEqualTo(DefectCode.VISION_IMAGE_BLUR.name());
        assertThat(persisted.getFirst().getConfidence()).isEqualByComparingTo("1.0000");

        Long lockTestId = 987654321L;
        PipelineLockManager.LockHandle first = pipelineLockManager.tryAcquire(lockTestId);
        assertThat(first).isNotNull();
        String staleToken = pipelineLockManager.getLockToken(lockTestId);
        assertThat(staleToken).isEqualTo(first.token());
        assertThat(pipelineLockManager.renew(first)).isTrue();
        pipelineLockManager.release(first);

        PipelineLockManager.LockHandle replacement = pipelineLockManager.tryAcquire(lockTestId);
        assertThat(replacement).isNotNull();
        try {
            assertThat(pipelineLockManager.forceClearIfTokenMatches(lockTestId, staleToken)).isFalse();
            assertThat(pipelineLockManager.isLocked(lockTestId)).isTrue();
            assertThat(pipelineLockManager.getLockToken(lockTestId)).isEqualTo(replacement.token());
            assertThat(pipelineLockManager.renew(first)).isFalse();
            assertThat(pipelineLockManager.forceClearIfTokenMatches(lockTestId, replacement.token())).isTrue();
            assertThat(pipelineLockManager.isLocked(lockTestId)).isFalse();
        } finally {
            pipelineLockManager.release(replacement);
        }
    }

    private Long uploadTwoPhotoPackage(String plate, byte[] img1, byte[] img2) throws Exception {
        MvcResult res = mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "shot1.jpg", "image/jpeg", img1))
                        .file(new MockMultipartFile("files", "shot2.jpg", "image/jpeg", img2))
                        .param("reportedPlate", plate)
                        .param("locationText", "北京市朝阳区建国路88号")
                        .param("districtCode", "110105")
                        .param("gpsLng", "116.478123")
                        .param("gpsLat", "39.908123")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("METADATA_PARSED"))
                .andReturn();
        return Long.parseLong(jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("packageId").asString());
    }

    private EvidencePackage awaitPackageStatus(Long pkgId, PackageStatus expected, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        EvidencePackage current = evidencePackageMapper.selectById(pkgId);
        while (current != null
                && !expected.name().equals(current.getStatus())
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(30L);
            current = evidencePackageMapper.selectById(pkgId);
        }
        assertThat(current).isNotNull();
        assertThat(current.getStatus()).isEqualTo(expected.name());
        return current;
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

    private byte[] makeUniqueJpeg(int w, int h, Color bg) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(bg);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.WHITE);
        g.drawString(UUID.randomUUID().toString(), 20, 40);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }

    private byte[] injectExifDateTime(byte[] jpeg, LocalDateTime captureTime) {
        byte[] dtBytes = (captureTime.format(EXIF_DT) + "\0").getBytes(StandardCharsets.US_ASCII);
        ByteBuffer tiff = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN);
        tiff.put((byte) 'M').put((byte) 'M');
        tiff.putShort((short) 0x002A);
        tiff.putInt(8);

        tiff.putShort((short) 1);
        tiff.putShort((short) 0x8769);
        tiff.putShort((short) 4);
        tiff.putInt(1);
        tiff.putInt(26);
        tiff.putInt(0);

        tiff.putShort((short) 1);
        tiff.putShort((short) 0x9003);
        tiff.putShort((short) 2);
        tiff.putInt(dtBytes.length);
        tiff.putInt(44);
        tiff.putInt(0);

        tiff.put(dtBytes);
        int tiffLen = tiff.position();

        byte[] exifHeader = new byte[]{'E', 'x', 'i', 'f', 0, 0};
        int app1BodyLen = 2 + exifHeader.length + tiffLen;
        ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + app1BodyLen + 4);
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xE1);
        out.write((app1BodyLen >> 8) & 0xFF);
        out.write(app1BodyLen & 0xFF);
        out.writeBytes(exifHeader);
        out.write(tiff.array(), 0, tiffLen);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private byte[] generateSyntheticMp4(String creationTimeIso, int durationSec) throws Exception {
        Path tempOut = Files.createTempFile("zhengshen-orch-vid-", ".mp4");
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "ffmpeg", "-y",
                    "-f", "lavfi", "-i", "testsrc=duration=" + durationSec + ":size=320x240:rate=10",
                    "-metadata", "creation_time=" + creationTimeIso,
                    "-c:v", "libx264", "-pix_fmt", "yuv420p",
                    tempOut.toAbsolutePath().toString()
            );
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process p = pb.start();
            assertThat(p.waitFor()).isZero();
            return Files.readAllBytes(tempOut);
        } finally {
            Files.deleteIfExists(tempOut);
        }
    }
}
