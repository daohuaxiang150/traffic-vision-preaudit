package com.zhengshen;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.event.EvidencePackageUploadedEvent;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditOpinion;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditOpinionMapper;
import com.zhengshen.media.ExifMetadataExtractor;
import com.zhengshen.media.VideoMetadataExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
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
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EvidenceIngestionAndMediaIntegrationTest {

    @TestConfiguration
    static class EventCaptureConfig {
        @Bean
        CapturedUploadEvents capturedUploadEvents() {
            return new CapturedUploadEvents();
        }
    }

    static class CapturedUploadEvents {
        final List<EvidencePackageUploadedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        void onUpload(EvidencePackageUploadedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
        }
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private EvidencePackageMapper evidencePackageMapper;
    @Autowired
    private EvidenceMediaMapper evidenceMediaMapper;
    @Autowired
    private PreauditOpinionMapper preauditOpinionMapper;
    @Autowired
    private CapturedUploadEvents capturedUploadEvents;

    private String citizen1Token;
    private String citizen2Token;

    @BeforeEach
    void setUp() throws Exception {
        capturedUploadEvents.clear();
        citizen1Token = loginAndGetAccessToken("citizen01", "Citizen@2026");
        citizen2Token = registerOrLoginCitizen2();
    }

    @Test
    void uploadDeduplicateIdorRange206AndReturnReasonFlow() throws Exception {
        byte[] jpeg1 = createUniqueJpeg(320, 240, new Color(40, 120, 200));
        byte[] jpeg2 = createUniqueJpeg(320, 240, new Color(180, 90, 50));

        MvcResult uploadResult = mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "p1.jpg", "image/jpeg", jpeg1))
                        .file(new MockMultipartFile("files", "p2.jpg", "image/jpeg", jpeg2))
                        .param("reportedPlate", "京A·T9001")
                        .param("locationText", "北京市朝阳区光华路")
                        .param("districtCode", "110105")
                        .param("gpsLng", "116.456789")
                        .param("gpsLat", "39.912345")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.status").value("METADATA_PARSED"))
                .andExpect(jsonPath("$.data.isDuplicate").value(false))
                .andReturn();

        JsonNode uploadBody = jsonMapper.readTree(uploadResult.getResponse().getContentAsString());
        String pkgIdStr = uploadBody.get("data").get("packageId").asString();
        Long pkgId = Long.parseLong(pkgIdStr);

        assertThat(capturedUploadEvents.events)
                .extracting(EvidencePackageUploadedEvent::packageId)
                .contains(pkgId);

        capturedUploadEvents.clear();
        mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "dup.jpg", "image/jpeg", jpeg1))
                        .param("reportedPlate", "京AT9001")
                        .param("locationText", "北京市朝阳区光华路")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.status").value("DUPLICATE_BLOCKED"))
                .andExpect(jsonPath("$.data.isDuplicate").value(true))
                .andExpect(jsonPath("$.data.duplicateOfId").value(pkgIdStr));

        assertThat(capturedUploadEvents.events).isEmpty();

        byte[] jpeg3 = createUniqueJpeg(320, 240, new Color(75, 190, 95));
        mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "same_plate_spot.jpg", "image/jpeg", jpeg3))
                        .param("reportedPlate", "京AT9001")
                        .param("locationText", "北京市朝阳区光华路附近")
                        .param("gpsLng", "116.456800")
                        .param("gpsLat", "39.912350")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DUPLICATE_BLOCKED"))
                .andExpect(jsonPath("$.data.duplicateOfId").value(pkgIdStr));

        mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "fake.jpg", "image/jpeg", "not-an-image".getBytes(StandardCharsets.UTF_8)))
                        .param("reportedPlate", "京AT9002")
                        .param("locationText", "测试地址")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILE_TYPE_INVALID"));

        mockMvc.perform(get("/api/v1/citizen/packages/{id}", pkgIdStr)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen2Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        MvcResult detailResult = mockMvc.perform(get("/api/v1/citizen/packages/{id}", pkgIdStr)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.packageId").value(pkgIdStr))
                .andExpect(jsonPath("$.data.returnReason").isEmpty())
                .andExpect(jsonPath("$.data.mediaList.length()").value(2))
                .andReturn();

        JsonNode detailData = jsonMapper.readTree(detailResult.getResponse().getContentAsString()).get("data");
        assertThat(detailData.has("reviewValueScore")).isFalse();
        assertThat(detailData.has("finalOfficerId")).isFalse();

        String accessUrl = detailData.get("mediaList").get(0).get("accessUrl").asString();
        String mediaIdStr = detailData.get("mediaList").get(0).get("id").asString();

        mockMvc.perform(get("/api/v1/media/{id}", mediaIdStr)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen2Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        MvcResult rangeResult = mockMvc.perform(get(accessUrl)
                        .header(HttpHeaders.RANGE, "bytes=0-63"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 0-63/" + jpeg1.length))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 64L))
                .andReturn();

        byte[] expectedSlice = new byte[64];
        System.arraycopy(jpeg1, 0, expectedSlice, 0, 64);
        assertThat(rangeResult.getResponse().getContentAsByteArray()).isEqualTo(expectedSlice);

        mockMvc.perform(get(accessUrl))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"));

        mockMvc.perform(get("/api/v1/media/{id}/keyframes/0", mediaIdStr)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        long deadline = System.currentTimeMillis() + 5000L;
        EvidencePackage pkg = evidencePackageMapper.selectById(pkgId);
        while (pkg != null
                && !PackageStatus.QUEUED.name().equals(pkg.getStatus())
                && !PackageStatus.PREAUDIT_FAILED.name().equals(pkg.getStatus())
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L);
            pkg = evidencePackageMapper.selectById(pkgId);
        }
        assertThat(pkg).isNotNull();
        pkg.setStatus(PackageStatus.RETURNED_FOR_CORRECTION.name());
        evidencePackageMapper.updateById(pkg);

        PreauditOpinion existingOpinion = preauditOpinionMapper.selectOne(
                new LambdaQueryWrapper<PreauditOpinion>().eq(PreauditOpinion::getPackageId, pkgId)
        );
        if (existingOpinion != null) {
            existingOpinion.setSummaryText("预审摘要回退文本");
            existingOpinion.setOfficerRevisedText("请补充间隔大于10秒的两张全景照片");
            preauditOpinionMapper.updateById(existingOpinion);
        } else {
            PreauditOpinion opinion = new PreauditOpinion();
            opinion.setPackageId(pkgId);
            opinion.setSummaryText("预审摘要回退文本");
            opinion.setReasoningMarkdown("markdown");
            opinion.setGenerationMode("RULE_TEMPLATE");
            opinion.setGuardTriggered(false);
            opinion.setOfficerRevisedText("请补充间隔大于10秒的两张全景照片");
            preauditOpinionMapper.insert(opinion);
        }

        mockMvc.perform(get("/api/v1/citizen/packages/{id}", pkgIdStr)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.returnReason").value("请补充间隔大于10秒的两张全景照片"));
    }

    @Test
    void videoUploadExtractsUtcCreationTimeToShanghaiAndStreams3KeyframesWithRange206() throws Exception {
        byte[] mp4Bytes = generateSyntheticMp4WithCreationTime("2026-06-01T02:00:00.000000Z", 4);

        MvcResult uploadResult = mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "sample.mp4", "video/mp4", mp4Bytes))
                        .param("reportedPlate", "京AT8801")
                        .param("locationText", "北京市海淀区中关村大街")
                        .param("gpsLng", "116.310000")
                        .param("gpsLat", "39.980000")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("METADATA_PARSED"))
                .andReturn();

        String pkgIdStr = jsonMapper.readTree(uploadResult.getResponse().getContentAsString())
                .get("data").get("packageId").asString();
        Long pkgId = Long.parseLong(pkgIdStr);

        EvidenceMedia videoMedia = evidenceMediaMapper.selectOne(
                new LambdaQueryWrapper<EvidenceMedia>().eq(EvidenceMedia::getPackageId, pkgId)
        );
        assertThat(videoMedia).isNotNull();
        assertThat(videoMedia.getDurationSec().doubleValue()).isGreaterThanOrEqualTo(3.5);
        assertThat(videoMedia.getExifCaptureTime()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0, 0));

        MvcResult detailResult = mockMvc.perform(get("/api/v1/citizen/packages/{id}", pkgIdStr)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mediaList[0].keyframes.length()").value(3))
                .andReturn();

        JsonNode keyframes = jsonMapper.readTree(detailResult.getResponse().getContentAsString())
                .get("data").get("mediaList").get(0).get("keyframes");
        assertThat(keyframes.get(0).get("timestampSec").asDouble())
                .isLessThanOrEqualTo(keyframes.get(1).get("timestampSec").asDouble());
        assertThat(keyframes.get(1).get("timestampSec").asDouble())
                .isLessThanOrEqualTo(keyframes.get(2).get("timestampSec").asDouble());

        String kf0Url = keyframes.get(0).get("url").asString();
        mockMvc.perform(get(kf0Url).header(HttpHeaders.RANGE, "bytes=0-31"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 32L));

        mockMvc.perform(get("/api/v1/media/{id}/keyframes/3", videoMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isNotFound());
    }

    @Test
    void citizenPrecheckValidatesPhotoIntervalAndVideoDuration() throws Exception {
        String validPayload = """
                {
                  "mediaItems": [
                    {"mediaType": "PHOTO", "fileSizeBytes": 204800, "mimeType": "image/jpeg", "captureTime": "2026-06-01T10:00:00+08:00"},
                    {"mediaType": "PHOTO", "fileSizeBytes": 204800, "mimeType": "image/jpeg", "captureTime": "2026-06-01T10:00:25+08:00"}
                  ]
                }
                """;
        mockMvc.perform(post("/api/v1/citizen/packages/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").value(true))
                .andExpect(jsonPath("$.data.warnings.length()").value(0));

        String shortIntervalPayload = """
                {
                  "mediaItems": [
                    {"mediaType": "PHOTO", "fileSizeBytes": 204800, "mimeType": "image/jpeg", "captureTime": "2026-06-01T10:00:00+08:00"},
                    {"mediaType": "PHOTO", "fileSizeBytes": 204800, "mimeType": "image/jpeg", "captureTime": "2026-06-01T10:00:08+08:00"}
                  ]
                }
                """;
        mockMvc.perform(post("/api/v1/citizen/packages/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(shortIntervalPayload)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").value(false))
                .andExpect(jsonPath("$.data.warnings[0].code").value("R02_PHOTO_MIN_INTERVAL_SEC"));
    }

    @Test
    void uploadBackfillsFormGpsFromExifAndListsOnlyOwnPackages() throws Exception {
        byte[] jpegWithExif = injectMinimalExifApp1(
                createUniqueJpeg(320, 240, new Color(110, 140, 170)),
                "2026:06:01 11:22:33",
                "25",
                39, 54, 33.228,
                116, 23, 50.7408
        );

        MvcResult res = mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "exif.jpg", "image/jpeg", jpegWithExif))
                        .param("reportedPlate", "京AT6601")
                        .param("locationText", "北京市东城区长安街")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("METADATA_PARSED"))
                .andReturn();

        Long pkgId = Long.parseLong(jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("packageId").asString());
        EvidencePackage saved = evidencePackageMapper.selectById(pkgId);
        assertThat(saved.getGpsLng()).isNotNull();
        assertThat(saved.getGpsLat()).isNotNull();
        assertThat(saved.getGpsLng().doubleValue()).isBetween(116.39, 116.40);
        assertThat(saved.getGpsLat().doubleValue()).isBetween(39.90, 39.92);
        assertThat(saved.getCaptureStartTime()).isEqualTo(LocalDateTime.of(2026, 6, 1, 11, 22, 33, 250_000_000));

        mockMvc.perform(get("/api/v1/citizen/packages")
                        .param("reportedPlate", "京A·T6601")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].packageId").value(String.valueOf(pkgId)));

        mockMvc.perform(get("/api/v1/citizen/packages")
                        .param("reportedPlate", "京AT6601")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(0));
    }

    @Test
    void bidirectionalPlateSearchEscapesWildcardsAndValidatesMagicAndPathVariables() throws Exception {
        byte[] uniqueJpeg = createUniqueJpeg(240, 180, new Color(30, 150, 160));
        MvcResult dottedUpload = mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "dotted.jpg", "image/jpeg", uniqueJpeg))
                        .param("reportedPlate", "京A·T6699")
                        .param("locationText", "北京市西城区金融大街")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andReturn();
        String dottedPkgId = jsonMapper.readTree(dottedUpload.getResponse().getContentAsString())
                .get("data").get("packageId").asString();

        mockMvc.perform(get("/api/v1/citizen/packages")
                        .param("reportedPlate", "京AT6699")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].packageId").value(dottedPkgId));

        mockMvc.perform(get("/api/v1/citizen/packages")
                        .param("reportedPlate", "%")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(0));

        mockMvc.perform(get("/api/v1/citizen/packages")
                        .param("reportedPlate", "_")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(0));

        MvcResult detailRes = mockMvc.perform(get("/api/v1/citizen/packages/{id}", dottedPkgId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andReturn();
        String accessUrl = jsonMapper.readTree(detailRes.getResponse().getContentAsString())
                .get("data").get("mediaList").get(0).get("accessUrl").asString();

        MvcResult headRes = mockMvc.perform(head(accessUrl))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, uniqueJpeg.length))
                .andReturn();
        assertThat(headRes.getResponse().getContentAsByteArray()).isEmpty();

        mockMvc.perform(get(accessUrl).header(HttpHeaders.RANGE, "bytes=9999999-"))
                .andExpect(status().isRequestedRangeNotSatisfiable());

        byte[][] forgedVideos = {
                buildFtypHeader(24, "heic"),
                buildFtypHeader(24, "avif"),
                buildFtypHeader(24, "M4A "),
                buildFtypHeader(16, "\0\0\0\0"),
                buildFtypHeader(12, "isom")
        };
        for (byte[] forged : forgedVideos) {
            mockMvc.perform(multipart("/api/v1/citizen/packages")
                            .file(new MockMultipartFile("files", "forged.mp4", "video/mp4", forged))
                            .param("reportedPlate", "京AT6688")
                            .param("locationText", "测试地址")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("FILE_TYPE_INVALID"));
        }

        mockMvc.perform(get("/api/v1/citizen/packages/abc")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(multipart("/api/v1/citizen/packages")
                        .file(new MockMultipartFile("files", "halfgps.jpg", "image/jpeg", createUniqueJpeg(160, 120, Color.GRAY)))
                        .param("reportedPlate", "京AT6677")
                        .param("locationText", "测试地址")
                        .param("gpsLng", "116.400000")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        String mismatchPrecheck = """
                {
                  "mediaItems": [
                    {"mediaType": "PHOTO", "fileSizeBytes": 204800, "mimeType": "video/mp4", "captureTime": "2026-06-01T10:00:00+08:00"},
                    {"mediaType": "VIDEO", "fileSizeBytes": 204800, "mimeType": "image/jpeg", "durationSec": 15}
                  ]
                }
                """;
        mockMvc.perform(post("/api/v1/citizen/packages/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mismatchPrecheck)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.passed").value(false))
                .andExpect(jsonPath("$.data.warnings[0].code").value("FILE_TYPE_INVALID"));

        String negativeDurationPrecheck = """
                {
                  "mediaItems": [
                    {"mediaType": "VIDEO", "fileSizeBytes": 204800, "mimeType": "video/mp4", "durationSec": -1}
                  ]
                }
                """;
        mockMvc.perform(post("/api/v1/citizen/packages/precheck")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(negativeDurationPrecheck)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizen1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        assertThat(ExifMetadataExtractor.parseExifDateTime("2026-06-01T02:00:00.456Z", null, "+02:00"))
                .isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0, 0, 456_000_000));
        assertThat(VideoMetadataExtractor.parseCreationTimeToShanghai("2026-06-01T10:00:00+0800"))
                .isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0, 0));
        assertThat(VideoMetadataExtractor.parseCreationTimeToShanghai("2026-06-01T00:00:00-0500"))
                .isEqualTo(LocalDateTime.of(2026, 6, 1, 13, 0, 0));
    }

    private byte[] buildFtypHeader(int boxSize, String brand) {
        int len = Math.max(24, boxSize);
        byte[] data = new byte[len];
        data[0] = (byte) ((boxSize >> 24) & 0xFF);
        data[1] = (byte) ((boxSize >> 16) & 0xFF);
        data[2] = (byte) ((boxSize >> 8) & 0xFF);
        data[3] = (byte) (boxSize & 0xFF);
        data[4] = 'f';
        data[5] = 't';
        data[6] = 'y';
        data[7] = 'p';
        byte[] brandBytes = brand.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(brandBytes, 0, data, 8, Math.min(4, brandBytes.length));
        return data;
    }

    private String loginAndGetAccessToken(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("accessToken").asString();
    }

    private String registerOrLoginCitizen2() throws Exception {
        String uname = "citizen_idor_" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult res = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + uname + "\",\"password\":\"Citizen@2026\",\"realName\":\"测试市民二\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString())
                .get("data").get("accessToken").asString();
    }

    private byte[] createUniqueJpeg(int w, int h, Color color) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.setColor(Color.WHITE);
        g.drawString(UUID.randomUUID().toString(), 20, 40);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }

    private byte[] generateSyntheticMp4WithCreationTime(String creationTimeIso, int durationSec) throws Exception {
        Path tempOut = Files.createTempFile("zhengshen-test-vid-", ".mp4");
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "ffmpeg", "-y",
                    "-f", "lavfi", "-i", "testsrc=duration=" + durationSec + ":size=320x240:rate=10",
                    "-metadata", "creation_time=" + creationTimeIso,
                    "-c:v", "libx264", "-pix_fmt", "yuv420p",
                    tempOut.toAbsolutePath().toString()
            );
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = pb.start();
            int exit = process.waitFor();
            assertThat(exit).isZero();
            return Files.readAllBytes(tempOut);
        } finally {
            Files.deleteIfExists(tempOut);
        }
    }

    private byte[] injectMinimalExifApp1(
            byte[] baseJpeg,
            String dateTimeOriginal,
            String subSecOriginal,
            int latDeg,
            int latMin,
            double latSec,
            int lngDeg,
            int lngMin,
            double lngSec
    ) throws Exception {
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        tiff.write(new byte[]{'M', 'M', 0x00, 0x2A, 0x00, 0x00, 0x00, 0x08});

        int ifd0Offset = 8;
        int ifd0Entries = 2;
        int exifIfdOffset = ifd0Offset + 2 + ifd0Entries * 12 + 4;
        int exifEntries = 2;
        int gpsIfdOffset = exifIfdOffset + 2 + exifEntries * 12 + 4;
        int gpsEntries = 4;
        int dataStart = gpsIfdOffset + 2 + gpsEntries * 12 + 4;

        byte[] dtBytes = (dateTimeOriginal + "\0").getBytes(StandardCharsets.US_ASCII);
        byte[] subSecBytes = (subSecOriginal + "\0").getBytes(StandardCharsets.US_ASCII);
        int dtOffset = dataStart;
        int latOffset = dtOffset + dtBytes.length;
        int lngOffset = latOffset + 24;

        writeShortBE(tiff, ifd0Entries);
        writeIfdEntryBE(tiff, 0x8769, 4, 1, exifIfdOffset);
        writeIfdEntryBE(tiff, 0x8825, 4, 1, gpsIfdOffset);
        writeIntBE(tiff, 0);

        writeShortBE(tiff, exifEntries);
        writeIfdEntryBE(tiff, 0x9003, 2, dtBytes.length, dtOffset);
        int subSecInline = ((subSecBytes[0] & 0xFF) << 24)
                | ((subSecBytes.length > 1 ? (subSecBytes[1] & 0xFF) : 0) << 16)
                | ((subSecBytes.length > 2 ? (subSecBytes[2] & 0xFF) : 0) << 8);
        writeIfdEntryBE(tiff, 0x9291, 2, subSecBytes.length, subSecInline);
        writeIntBE(tiff, 0);

        writeShortBE(tiff, gpsEntries);
        writeIfdEntryBE(tiff, 0x0001, 2, 2, ('N' << 24));
        writeIfdEntryBE(tiff, 0x0002, 5, 3, latOffset);
        writeIfdEntryBE(tiff, 0x0003, 2, 2, ('E' << 24));
        writeIfdEntryBE(tiff, 0x0004, 5, 3, lngOffset);
        writeIntBE(tiff, 0);

        tiff.write(dtBytes);
        writeRationalBE(tiff, latDeg, 1);
        writeRationalBE(tiff, latMin, 1);
        writeRationalBE(tiff, (int) Math.round(latSec * 10000), 10000);
        writeRationalBE(tiff, lngDeg, 1);
        writeRationalBE(tiff, lngMin, 1);
        writeRationalBE(tiff, (int) Math.round(lngSec * 10000), 10000);

        byte[] exifHeader = "Exif\0\0".getBytes(StandardCharsets.US_ASCII);
        byte[] tiffBytes = tiff.toByteArray();
        int app1Len = 2 + exifHeader.length + tiffBytes.length;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(baseJpeg, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        writeShortBE(out, app1Len);
        out.write(exifHeader);
        out.write(tiffBytes);
        out.write(baseJpeg, 2, baseJpeg.length - 2);
        return out.toByteArray();
    }

    private void writeShortBE(ByteArrayOutputStream out, int val) {
        out.write((val >> 8) & 0xFF);
        out.write(val & 0xFF);
    }

    private void writeIntBE(ByteArrayOutputStream out, int val) {
        out.write((val >> 24) & 0xFF);
        out.write((val >> 16) & 0xFF);
        out.write((val >> 8) & 0xFF);
        out.write(val & 0xFF);
    }

    private void writeIfdEntryBE(ByteArrayOutputStream out, int tag, int type, int count, int valueOrOffset) {
        writeShortBE(out, tag);
        writeShortBE(out, type);
        writeIntBE(out, count);
        writeIntBE(out, valueOrOffset);
    }

    private void writeRationalBE(ByteArrayOutputStream out, int num, int den) {
        writeIntBE(out, num);
        writeIntBE(out, den);
    }
}
