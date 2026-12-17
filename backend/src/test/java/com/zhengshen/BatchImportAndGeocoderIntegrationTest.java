package com.zhengshen;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.location.CoordinateConverter;
import com.zhengshen.location.ReverseGeocodeResponse;
import com.zhengshen.location.ReverseGeocoderService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BatchImportAndGeocoderIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private ZhengshenProperties properties;
    @Autowired
    private ReverseGeocoderService reverseGeocoderService;

    private WireMockServer wireMockServer;

    @AfterEach
    void tearDown() {
        properties.getGeocoder().setMode("mock");
        properties.getGeocoder().setAmapApiKey("");
        properties.getGeocoder().setAmapBaseUrl("https://restapi.amap.com");
        properties.getGeocoder().setTimeoutSeconds(3);
        if (wireMockServer != null) {
            wireMockServer.stop();
            wireMockServer = null;
        }
    }

    @Test
    void batchImportIsolatesPerPackageTransactionsAndBlocksSecurityViolations() throws Exception {
        String citizenToken = login("citizen01", "Citizen@2026");
        String officerToken = login("officer01", "Officer@2026");

        byte[] validImg = createJpeg(Color.BLUE);
        String manifest = """
                {
                  "packages": [
                    {
                      "reportedPlate": "京AT7101",
                      "locationText": "批量导入位置1",
                      "districtCode": "110105",
                      "gpsLng": 116.410100,
                      "gpsLat": 39.910100,
                      "media": [{"fileName": "ok1.jpg", "mediaType": "PHOTO"}]
                    },
                    {
                      "reportedPlate": "京AT7102",
                      "locationText": "批量导入位置2",
                      "districtCode": "110105",
                      "media": [{"fileName": "bad2.jpg", "mediaType": "PHOTO"}]
                    }
                  ]
                }
                """;
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
        entries.put("ok1.jpg", validImg);
        entries.put("bad2.jpg", "corrupted-not-jpeg".getBytes(StandardCharsets.UTF_8));
        byte[] zipBytes = createZip(entries);

        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "batch.zip", "application/zip", zipBytes))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isForbidden());

        MvcResult res = mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "batch.zip", "application/zip", zipBytes))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.imported").value(1))
                .andExpect(jsonPath("$.data.results.length()").value(2))
                .andExpect(jsonPath("$.data.results[0].status").value("METADATA_PARSED"))
                .andExpect(jsonPath("$.data.results[1].status").value("FAILED"))
                .andReturn();

        JsonNode data = jsonMapper.readTree(res.getResponse().getContentAsString()).get("data");
        assertThat(data.get("results").get(0).get("packageId").asString()).isNotBlank();

        Map<String, byte[]> zipSlipEntries = new LinkedHashMap<>();
        zipSlipEntries.put("../escape.jpg", validImg);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "slip.zip", "application/zip", createZip(zipSlipEntries)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        Map<String, byte[]> nestedZipEntries = new LinkedHashMap<>();
        nestedZipEntries.put("inner.zip", zipBytes);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "nested.zip", "application/zip", createZip(nestedZipEntries)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        Map<String, byte[]> tooManyEntries = new LinkedHashMap<>();
        for (int i = 0; i < 51; i++) {
            tooManyEntries.put("f" + i + ".txt", "x".getBytes(StandardCharsets.UTF_8));
        }
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "many.zip", "application/zip", createZip(tooManyEntries)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        byte[] bombZip = createZeroBombZip(152 * 1024 * 1024);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "bomb.zip", "application/zip", bombZip))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));

        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        Map<String, byte[]> renamedNestedZip = new LinkedHashMap<>();
        renamedNestedZip.put("manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
        renamedNestedZip.put("disguised.jpg", zipBytes);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "renamed_nested.zip", "application/zip", createZip(renamedNestedZip)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        StringBuilder tooManyPackages = new StringBuilder("{\"packages\":[");
        for (int i = 0; i < 51; i++) {
            if (i > 0) {
                tooManyPackages.append(',');
            }
            tooManyPackages.append("{\"reportedPlate\":\"京AT72")
                    .append(String.format("%02d", i))
                    .append("\",\"locationText\":\"批量位置\",\"media\":[{\"fileName\":\"ok1.jpg\",\"mediaType\":\"PHOTO\"}]}");
        }
        tooManyPackages.append("]}");
        Map<String, byte[]> overPackageLimit = new LinkedHashMap<>();
        overPackageLimit.put("manifest.json", tooManyPackages.toString().getBytes(StandardCharsets.UTF_8));
        overPackageLimit.put("ok1.jpg", validImg);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "over50pkg.zip", "application/zip", createZip(overPackageLimit)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        StringBuilder repeatedMedia = new StringBuilder("{\"packages\":[{\"reportedPlate\":\"京AT7399\",\"locationText\":\"重复引用位置\",\"media\":[");
        for (int i = 0; i < 11; i++) {
            if (i > 0) {
                repeatedMedia.append(',');
            }
            repeatedMedia.append("{\"fileName\":\"ok1.jpg\",\"mediaType\":\"PHOTO\"}");
        }
        repeatedMedia.append("]}]}");
        Map<String, byte[]> overMediaLimit = new LinkedHashMap<>();
        overMediaLimit.put("manifest.json", repeatedMedia.toString().getBytes(StandardCharsets.UTF_8));
        overMediaLimit.put("ok1.jpg", validImg);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "over10media.zip", "application/zip", createZip(overMediaLimit)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imported").value(0))
                .andExpect(jsonPath("$.data.results[0].status").value("FAILED"));

        String duplicateWithinPackageManifest = """
                {
                  "packages": [
                    {
                      "reportedPlate": "京AT7388",
                      "locationText": "单包重复引用位置",
                      "media": [
                        {"fileName": "ok1.jpg", "mediaType": "PHOTO"},
                        {"fileName": "ok1.jpg", "mediaType": "PHOTO"}
                      ]
                    }
                  ]
                }
                """;
        Map<String, byte[]> duplicateWithinPackageEntries = new LinkedHashMap<>();
        duplicateWithinPackageEntries.put("manifest.json", duplicateWithinPackageManifest.getBytes(StandardCharsets.UTF_8));
        duplicateWithinPackageEntries.put("ok1.jpg", validImg);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "dup_ref.zip", "application/zip", createZip(duplicateWithinPackageEntries)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imported").value(0))
                .andExpect(jsonPath("$.data.results[0].status").value("FAILED"))
                .andExpect(jsonPath("$.data.results[0].statusRemark").value(org.hamcrest.Matchers.containsString("重复引用")));

        byte[] oversizedManifest = ("{\"packages\":[]" + " ".repeat(2 * 1024 * 1024 + 64) + "}")
                .getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> bigManifestEntries = new LinkedHashMap<>();
        bigManifestEntries.put("manifest.json", oversizedManifest);
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "bigmanifest.zip", "application/zip", createZip(bigManifestEntries)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));

        Map<String, byte[]> dotEntry = new LinkedHashMap<>();
        dotEntry.put(".", "x".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "dot.zip", "application/zip", createZip(dotEntry)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        Map<String, byte[]> gbkPlaceholder = new LinkedHashMap<>();
        gbkPlaceholder.put("____.jpg", validImg);
        byte[] gbkZip = replaceAsciiBytes(createZip(gbkPlaceholder), "____", new byte[]{(byte) 0xB2, (byte) 0xE2, (byte) 0xCA, (byte) 0xD4});
        mockMvc.perform(multipart("/api/v1/officer/packages/batch-import")
                        .file(new MockMultipartFile("file", "gbk.zip", "application/zip", gbkZip))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    @Test
    void reverseGeocoderValidatesBoundsConvertsGcj02AndFallsBackOnAmapTimeout() throws Exception {
        String citizenToken = login("citizen01", "Citizen@2026");

        mockMvc.perform(get("/api/v1/citizen/location/reverse")
                        .param("lng", "181.0")
                        .param("lat", "39.9")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        mockMvc.perform(get("/api/v1/citizen/location/reverse")
                        .param("lng", "116.404")
                        .param("lat", "39.915")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("MOCK"))
                .andExpect(jsonPath("$.data.districtCode").value("110101"));

        mockMvc.perform(get("/api/v1/citizen/location/reverse")
                        .param("lng", "113.925")
                        .param("lat", "22.534")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + citizenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("MOCK"))
                .andExpect(jsonPath("$.data.districtCode").value("440305"));

        CoordinateConverter.Gcj02Point gcj = CoordinateConverter.wgs84ToGcj02(116.397428, 39.90923);
        assertThat(gcj.lng()).isGreaterThan(116.40);
        assertThat(gcj.lat()).isGreaterThan(39.909);

        CoordinateConverter.Gcj02Point outside = CoordinateConverter.wgs84ToGcj02(-74.006, 40.7128);
        assertThat(outside.lng()).isEqualTo(-74.006);
        assertThat(outside.lat()).isEqualTo(40.7128);

        wireMockServer = new WireMockServer(wireMockConfig().dynamicPort());
        wireMockServer.start();
        properties.getGeocoder().setMode("amap");
        properties.getGeocoder().setAmapApiKey("test-amap-key-only");
        properties.getGeocoder().setAmapBaseUrl(wireMockServer.baseUrl());
        properties.getGeocoder().setTimeoutSeconds(1);

        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v3/geocode/regeo"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("""
                                {
                                  "status": "1",
                                  "regeocode": {
                                    "formatted_address": "北京市朝阳区建国门外大街1号",
                                    "addressComponent": {
                                      "adcode": "110105",
                                      "district": "朝阳区",
                                      "city": [],
                                      "province": "北京市"
                                    }
                                  }
                                }
                                """)));

        ReverseGeocodeResponse amapResp = reverseGeocoderService.reverseGeocode(116.397428, 39.90923);
        assertThat(amapResp.source()).isEqualTo("AMAP");
        assertThat(amapResp.districtCode()).isEqualTo("110105");
        assertThat(amapResp.city()).isEqualTo("北京市");
        wireMockServer.verify(1, getRequestedFor(urlPathEqualTo("/v3/geocode/regeo")));

        wireMockServer.resetAll();
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v3/geocode/regeo"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withFixedDelay(2500)
                        .withBody("{\"status\":\"1\"}")));

        ReverseGeocodeResponse timeoutResp = reverseGeocoderService.reverseGeocode(116.397428, 39.90923);
        assertThat(timeoutResp.source()).isEqualTo("FALLBACK");
        assertThat(timeoutResp.districtCode()).isEqualTo("110101");

        ReverseGeocodeResponse outsideTimeoutResp = reverseGeocoderService.reverseGeocode(-74.006, 40.7128);
        assertThat(outsideTimeoutResp.source()).isEqualTo("FALLBACK");
        assertThat(outsideTimeoutResp.districtCode()).isEqualTo("000000");

        Logger geocoderLogger = (Logger) LoggerFactory.getLogger(ReverseGeocoderService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        geocoderLogger.addAppender(appender);
        try {
            String secretKey = "super-secret-amap-key-9999";
            properties.getGeocoder().setAmapApiKey(secretKey);
            wireMockServer.resetAll();
            wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v3/geocode/regeo"))
                    .willReturn(aResponse().withStatus(500).withBody("error key=" + secretKey)));

            ReverseGeocodeResponse errorResp = reverseGeocoderService.reverseGeocode(116.397428, 39.90923);
            assertThat(errorResp.source()).isEqualTo("FALLBACK");
            assertThat(appender.list).isNotEmpty();
            assertThat(appender.list)
                    .allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(secretKey));
        } finally {
            geocoderLogger.detachAppender(appender);
            appender.stop();
        }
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

    private byte[] createJpeg(Color color) throws Exception {
        BufferedImage img = new BufferedImage(160, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, 160, 120);
        g.setColor(Color.WHITE);
        g.drawString(UUID.randomUUID().toString(), 10, 40);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }

    private byte[] createZip(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue());
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private byte[] createZeroBombZip(int uncompressedBytes) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] chunk = new byte[65536];
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            zos.putNextEntry(new ZipEntry("bomb.bin"));
            int remaining = uncompressedBytes;
            while (remaining > 0) {
                int toWrite = Math.min(chunk.length, remaining);
                zos.write(chunk, 0, toWrite);
                remaining -= toWrite;
            }
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private byte[] replaceAsciiBytes(byte[] source, String targetAscii, byte[] replacement) {
        byte[] needle = targetAscii.getBytes(StandardCharsets.US_ASCII);
        byte[] copy = source.clone();
        for (int i = 0; i <= copy.length - needle.length; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (copy[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                System.arraycopy(replacement, 0, copy, i, replacement.length);
            }
        }
        return copy;
    }
}
