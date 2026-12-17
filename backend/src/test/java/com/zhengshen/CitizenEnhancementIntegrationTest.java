package com.zhengshen;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.util.HaversineCalculator;
import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.evidence.EvidenceIngestionService;
import com.zhengshen.evidence.PlatePreviewRecognitionService;
import com.zhengshen.evidence.dto.PlateRecognizeDtos.PlateRecognizeResponse;
import com.zhengshen.location.AdminRegionCatalogService;
import com.zhengshen.location.CoordinateConverter;
import com.zhengshen.location.LocationDtos.LocationSearchResponse;
import com.zhengshen.location.ReverseGeocoderService;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.media.MediaMagicValidator;
import com.zhengshen.media.VideoMetadataExtractor;
import com.zhengshen.orchestrator.AiServiceClient;
import com.zhengshen.orchestrator.ImageDownsampler;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiMediaAnnotationGroup;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionAnnotation;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectRequest;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionSubScores;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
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
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenEnhancementIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private ZhengshenProperties properties;
    @Autowired
    private AdminRegionCatalogService regionCatalogService;
    @Autowired
    private ReverseGeocoderService reverseGeocoderService;
    @Autowired
    private EvidencePackageMapper packageMapper;
    @Autowired
    private EvidenceMediaMapper mediaMapper;

    private WireMockServer wireMockServer;
    private String originalAiUrl;

    @AfterEach
    void tearDown() {
        properties.getGeocoder().setMode("mock");
        properties.getGeocoder().setAmapApiKey("");
        properties.getGeocoder().setAmapBaseUrl("https://restapi.amap.com");
        properties.getGeocoder().setTimeoutSeconds(3);
        if (originalAiUrl != null) {
            properties.getAiService().setUrl(originalAiUrl);
            originalAiUrl = null;
        }
        properties.getAiService().setMaxRetries(1);
        properties.getAiService().setVisionTimeoutMs(0);
        if (wireMockServer != null) {
            wireMockServer.stop();
            wireMockServer = null;
        }
    }

    @Test
    void coordinateConverterRoundTripStaysWithinHalfMeterAcrossChina() {
        double[][] samples = {
                {116.304228, 39.954805},
                {121.485836, 31.224750},
                {113.924569, 22.534263},
                {104.065735, 30.659462},
                {87.617733, 43.792818},
                {126.642464, 45.756967}
        };
        for (double[] pt : samples) {
            CoordinateConverter.Gcj02Point gcj = CoordinateConverter.wgs84ToGcj02(pt[0], pt[1]);
            CoordinateConverter.Wgs84Point back = CoordinateConverter.gcj02ToWgs84(gcj.lng(), gcj.lat());
            double errorMeters = HaversineCalculator.distanceMeters(pt[1], pt[0], back.lat(), back.lng());
            assertThat(errorMeters).isLessThan(0.5);
        }

        CoordinateConverter.Wgs84Point outside = CoordinateConverter.gcj02ToWgs84(-74.006, 40.7128);
        assertThat(outside.lng()).isEqualTo(-74.006);
        assertThat(outside.lat()).isEqualTo(40.7128);
    }

    @Test
    void adminRegionCatalogAndEndpointsServeFullNationalHierarchy() throws Exception {
        assertThat(regionCatalogService.getTree()).hasSize(34);
        assertThat(regionCatalogService.totalCount()).isGreaterThanOrEqualTo(3200);
        assertThat(regionCatalogService.leafCount()).isGreaterThanOrEqualTo(2800);

        mockMvc.perform(get("/api/v1/location/regions/tree"))
                .andExpect(status().isUnauthorized());

        String citizenToken = login("citizen01", "Citizen@2026");
        String officerToken = login("officer01", "Officer@2026");

        mockMvc.perform(get("/api/v1/location/regions/tree")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("max-age=86400")))
                .andExpect(jsonPath("$.data.length()").value(34));

        mockMvc.perform(get("/api/v1/location/regions/lookup")
                        .param("code", "110108")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("北京市海淀区"))
                .andExpect(jsonPath("$.data.pathCodes[0]").value("110000"))
                .andExpect(jsonPath("$.data.pathCodes[1]").value("110108"));

        mockMvc.perform(get("/api/v1/location/regions/lookup")
                        .param("code", "441900")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("东莞市"))
                .andExpect(jsonPath("$.data.province").value("广东省"));

        mockMvc.perform(get("/api/v1/location/regions/lookup")
                        .param("code", "419001")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("济源市"));

        mockMvc.perform(get("/api/v1/location/regions/lookup")
                        .param("code", "440305")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pathCodes.length()").value(3));

        mockMvc.perform(get("/api/v1/location/regions/lookup")
                        .param("code", "abc")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(get("/api/v1/location/regions/lookup")
                        .param("code", "999999")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void locationSearchSupportsOfflineMockAmapGcj02ConversionKeyMaskingAndFallback() throws Exception {
        String citizenToken = login("citizen01", "Citizen@2026");
        String officerToken = login("officer01", "Officer@2026");

        mockMvc.perform(get("/api/v1/citizen/location/search")
                        .param("keyword", "南山")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/citizen/location/search")
                        .param("keyword", "   ")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/citizen/location/search")
                        .param("keyword", "海淀")
                        .param("limit", "25")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/citizen/location/search")
                        .param("keyword", "南山区")
                        .param("city", "深圳市")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("MOCK"))
                .andExpect(jsonPath("$.data.items[0].districtCode").value("440305"));

        wireMockServer = new WireMockServer(wireMockConfig().dynamicPort());
        wireMockServer.start();
        String secretKey = "amap-secret-search-key-8888";
        properties.getGeocoder().setMode("amap");
        properties.getGeocoder().setAmapApiKey(secretKey);
        properties.getGeocoder().setAmapBaseUrl(wireMockServer.baseUrl());
        properties.getGeocoder().setTimeoutSeconds(1);

        CoordinateConverter.Gcj02Point targetGcj = CoordinateConverter.wgs84ToGcj02(113.9438, 22.5405);
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v3/place/text"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(String.format(
                                """
                                {
                                  "status": "1",
                                  "pois": [
                                    {
                                      "name": "南山科技园",
                                      "address": "深南大道9999号",
                                      "location": "%.6f,%.6f",
                                      "pname": "广东省",
                                      "cityname": "深圳市",
                                      "adname": "南山区",
                                      "adcode": "440305"
                                    }
                                  ]
                                }
                                """,
                                targetGcj.lng(),
                                targetGcj.lat()
                        ))));

        LocationSearchResponse amapRes = reverseGeocoderService.searchLocations("南山科技园{测试}", "深圳", 5);
        assertThat(amapRes.source()).isEqualTo("AMAP");
        assertThat(amapRes.items()).hasSize(1);
        assertThat(amapRes.items().get(0).districtCode()).isEqualTo("440305");
        assertThat(HaversineCalculator.distanceMeters(
                22.5405, 113.9438,
                amapRes.items().get(0).lat(), amapRes.items().get(0).lng()
        )).isLessThan(1.0);

        Logger geocoderLogger = (Logger) LoggerFactory.getLogger(ReverseGeocoderService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        geocoderLogger.addAppender(appender);
        try {
            wireMockServer.resetAll();
            wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v3/place/text"))
                    .willReturn(aResponse().withStatus(500).withBody("fail key=" + secretKey)));

            LocationSearchResponse fallbackRes = reverseGeocoderService.searchLocations("海淀", null, 5);
            assertThat(fallbackRes.source()).isEqualTo("FALLBACK");
            assertThat(fallbackRes.items()).isNotEmpty();
            assertThat(appender.list)
                    .allSatisfy(ev -> assertThat(ev.getFormattedMessage()).doesNotContain(secretKey));
        } finally {
            geocoderLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void recognizePlateEndpointIsStatelessDeduplicatesAndDegradesSafely() throws Exception {
        String citizenToken = login("citizen01", "Citizen@2026");
        String officerToken = login("officer01", "Officer@2026");
        byte[] jpeg = createTinyJpeg();

        mockMvc.perform(multipart("/api/v1/citizen/packages/recognize-plate")
                        .file(new MockMultipartFile("files", "p1.jpg", "image/jpeg", jpeg))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(multipart("/api/v1/citizen/packages/recognize-plate")
                        .file(new MockMultipartFile("files", "fake.jpg", "image/jpeg", "not-a-real-jpeg-payload".getBytes(StandardCharsets.UTF_8)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILE_TYPE_INVALID"));

        mockMvc.perform(multipart("/api/v1/citizen/packages/recognize-plate")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        wireMockServer = new WireMockServer(wireMockConfig().dynamicPort());
        wireMockServer.start();
        originalAiUrl = properties.getAiService().getUrl();
        properties.getAiService().setUrl(wireMockServer.baseUrl());
        properties.getAiService().setMaxRetries(0);
        properties.getAiService().setVisionTimeoutMs(2000);

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "vision_confidence": 88.5,
                                  "sub_scores": {"blur": 90, "exposure": 95, "detection": 85, "plate_ocr": 96, "authenticity": 100},
                                  "detected_plate": "京AT0001",
                                  "plate_confidence": 0.9612,
                                  "plate_matched": false,
                                  "vehicle_detected": true,
                                  "vehicle_count": 2,
                                  "vehicle_consistency_score": 0.9,
                                  "reference_visible": true,
                                  "suspected_reshoot": false,
                                  "detector_engine_used": "yolox",
                                  "ocr_engine_used": "rapidocr",
                                  "media_annotations": [
                                    {
                                      "media_id": "f0",
                                      "keyframe_index": null,
                                      "annotations": [
                                        {"x": 0.2, "y": 0.5, "w": 0.25, "h": 0.1, "label": "plate:京A·T0001", "category": "PLATE", "confidence": 0.91},
                                        {"x": 0.1, "y": 0.2, "w": 0.2, "h": 0.1, "label": "plate:license_plate", "category": "PLATE", "confidence": 0.99}
                                      ]
                                    },
                                    {
                                      "media_id": "f1",
                                      "keyframe_index": null,
                                      "annotations": [
                                        {"x": 0.3, "y": 0.55, "w": 0.22, "h": 0.09, "label": "plate:京AT0001", "category": "PLATE", "confidence": 0.9612},
                                        {"x": 0.6, "y": 0.5, "w": 0.2, "h": 0.08, "label": "plate:沪B88888", "category": "PLATE", "confidence": 0.78}
                                      ]
                                    }
                                  ],
                                  "defects": []
                                }
                                """)));

        long beforePkg = packageMapper.selectCount(null);
        long beforeMedia = mediaMapper.selectCount(null);
        long beforeFiles = countFiles(Path.of(properties.getStorage().getLocalRoot()));

        mockMvc.perform(multipart("/api/v1/citizen/packages/recognize-plate")
                        .file(new MockMultipartFile("files", "a.jpg", "image/jpeg", jpeg))
                        .file(new MockMultipartFile("files", "b.jpg", "image/jpeg", jpeg))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recognized").value(true))
                .andExpect(jsonPath("$.data.degraded").value(false))
                .andExpect(jsonPath("$.data.bestPlate").value("京AT0001"))
                .andExpect(jsonPath("$.data.bestConfidence").value(0.9612))
                .andExpect(jsonPath("$.data.candidates.length()").value(2))
                .andExpect(jsonPath("$.data.candidates[0].sourceFileIndex").value(1))
                .andExpect(jsonPath("$.data.candidates[0].sourceFileName").value("b.jpg"))
                .andExpect(jsonPath("$.data.candidates[0].framePreviewBase64").isEmpty())
                .andExpect(jsonPath("$.data.candidates[1].plate").value("沪B88888"))
                .andExpect(jsonPath("$.data.sampledFrameCount").value(2))
                .andExpect(jsonPath("$.data.truncated").value(false));

        assertThat(packageMapper.selectCount(null)).isEqualTo(beforePkg);
        assertThat(mediaMapper.selectCount(null)).isEqualTo(beforeMedia);
        assertThat(countFiles(Path.of(properties.getStorage().getLocalRoot()))).isEqualTo(beforeFiles);
        wireMockServer.verify(1, postRequestedFor(urlPathEqualTo("/internal/v1/vision/inspect")));

        wireMockServer.resetAll();
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathEqualTo("/internal/v1/vision/inspect"))
                .willReturn(aResponse().withStatus(503).withBody("unavailable")));

        mockMvc.perform(multipart("/api/v1/citizen/packages/recognize-plate")
                        .file(new MockMultipartFile("files", "a.jpg", "image/jpeg", jpeg))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recognized").value(false))
                .andExpect(jsonPath("$.data.degraded").value(true))
                .andExpect(jsonPath("$.data.candidates.length()").value(0));
    }

    @Test
    void videoPreviewRecognitionFairlySamplesUpTo15FramesAndGeneratesThumbnail() throws Exception {
        VideoMetadataExtractor mockVideoExtractor = mock(VideoMetadataExtractor.class);
        AiServiceClient mockAiClient = mock(AiServiceClient.class);
        byte[] frameJpeg = createTinyJpeg();
        when(mockVideoExtractor.extractKeyframesInMemory(any(), any())).thenReturn(List.of(
                new VideoMetadataExtractor.InMemoryKeyframe(0, new BigDecimal("0.50"), frameJpeg),
                new VideoMetadataExtractor.InMemoryKeyframe(1, new BigDecimal("7.50"), frameJpeg),
                new VideoMetadataExtractor.InMemoryKeyframe(2, new BigDecimal("14.50"), frameJpeg)
        ));
        when(mockAiClient.inspectVisionPreview(any())).thenReturn(new AiVisionInspectResponse(
                85.0,
                new AiVisionSubScores(90, 90, 80, 92, 100),
                "粤B12345",
                0.92,
                false,
                true,
                1,
                1.0,
                true,
                false,
                "yolox",
                "rapidocr",
                List.of(new AiMediaAnnotationGroup(
                        "f2",
                        1,
                        List.of(new AiVisionAnnotation(0.25, 0.4, 0.2, 0.08, "plate:粤B12345", "PLATE", 0.92))
                )),
                List.of()
        ));

        PlatePreviewRecognitionService service = new PlatePreviewRecognitionService(
                new MediaMagicValidator(),
                mockVideoExtractor,
                new ImageDownsampler(),
                mockAiClient
        );

        byte[] fakeMp4Header = createMinimalMp4Header();
        List<EvidenceIngestionService.RawMediaUpload> uploads = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            uploads.add(new EvidenceIngestionService.RawMediaUpload("clip_" + i + ".mp4", fakeMp4Header, null));
        }

        PlateRecognizeResponse resp = service.recognizePlates(uploads);
        assertThat(resp.recognized()).isTrue();
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.sampledFrameCount()).isEqualTo(15);
        assertThat(resp.bestPlate()).isEqualTo("粤B12345");
        assertThat(resp.candidates()).hasSize(1);
        assertThat(resp.candidates().get(0).mediaType()).isEqualTo(MediaType.VIDEO);
        assertThat(resp.candidates().get(0).keyframeIndex()).isEqualTo(1);
        assertThat(resp.candidates().get(0).timestampSec()).isEqualByComparingTo("7.50");
        assertThat(resp.candidates().get(0).framePreviewBase64()).startsWith("data:image/jpeg;base64,");

        ArgumentCaptor<AiVisionInspectRequest> captor = ArgumentCaptor.forClass(AiVisionInspectRequest.class);
        verify(mockAiClient).inspectVisionPreview(captor.capture());
        Set<String> coveredMediaIds = new HashSet<>();
        captor.getValue().images().forEach(img -> coveredMediaIds.add(img.mediaId()));
        assertThat(coveredMediaIds).containsExactlyInAnyOrder("f0", "f1", "f2", "f3", "f4", "f5");
    }

    private String login(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = jsonMapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return root.path("data").path("accessToken").asString();
    }

    private byte[] createTinyJpeg() throws Exception {
        BufferedImage img = new BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.LIGHT_GRAY);
        g.fillRect(0, 0, 120, 80);
        g.setColor(Color.BLUE);
        g.fillRect(30, 35, 60, 20);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private byte[] createMinimalMp4Header() {
        byte[] header = new byte[24];
        header[3] = 20;
        header[4] = 'f';
        header[5] = 't';
        header[6] = 'y';
        header[7] = 'p';
        header[8] = 'i';
        header[9] = 's';
        header[10] = 'o';
        header[11] = 'm';
        return header;
    }

    private long countFiles(Path root) throws Exception {
        if (!Files.exists(root)) {
            return 0L;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).count();
        }
    }
}
