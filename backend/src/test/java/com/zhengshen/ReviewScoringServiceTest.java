package com.zhengshen;

import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.QueueTier;
import com.zhengshen.common.enums.SystemSuggestion;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.NormKnowledgeClause;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.orchestrator.BackendFallbackOpinionBuilder;
import com.zhengshen.orchestrator.BackendFallbackOpinionBuilder.BuiltOpinion;
import com.zhengshen.orchestrator.ImageDownsampler;
import com.zhengshen.scoring.ReviewScoringService;
import com.zhengshen.scoring.ReviewScoringService.ScoringOutcome;
import com.zhengshen.scoring.ScoringWeightCacheService.ScoringWeightsSnapshot;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewScoringServiceTest {

    private final ReviewScoringService scoringService = new ReviewScoringService(null, null, null, null);
    private final ImageDownsampler imageDownsampler = new ImageDownsampler();
    private final ComplianceOutputGuard complianceOutputGuard = new ComplianceOutputGuard();
    private final BackendFallbackOpinionBuilder fallbackOpinionBuilder = new BackendFallbackOpinionBuilder(complianceOutputGuard);
    private final ScoringWeightsSnapshot defaultWeights = ScoringWeightsSnapshot.defaults();

    @Test
    void compliantZeroDefectPackageScoresExactlyAndEntersHighPriority() {
        EvidencePackage pkg = baseCompliantPackage();
        pkg.setVisionConfidence(new BigDecimal("90.00"));

        ScoringOutcome out = scoringService.calculateScore(pkg, List.of(), List.of(), 5L, defaultWeights);

        assertThat(out.completenessScore()).isEqualByComparingTo("100.00");
        assertThat(out.defectPenalty()).isEqualByComparingTo("0.00");
        assertThat(out.visionConfidence()).isEqualByComparingTo("90.00");
        assertThat(out.hotspotScore()).isEqualByComparingTo("40.00");
        assertThat(out.reviewValueScore()).isEqualByComparingTo("89.00");
        assertThat(out.queueTier()).isEqualTo(QueueTier.HIGH_PRIORITY);
        assertThat(out.systemSuggestion()).isEqualTo(SystemSuggestion.SUGGEST_PRIORITY_REVIEW);
    }

    @Test
    void softDefectStrictlyBlocksHighPriorityEvenWhenTotalScoreExceedsThreshold() {
        EvidencePackage pkg = baseCompliantPackage();
        pkg.setVisionConfidence(new BigDecimal("95.00"));

        PreauditDefect softDefect = defect(DefectCode.R04_REPORT_DELAY_EXCEEDED, DefectSeverity.SOFT);
        ScoringOutcome out = scoringService.calculateScore(pkg, List.of(), List.of(softDefect), 20L, defaultWeights);

        assertThat(out.completenessScore()).isEqualByComparingTo("100.00");
        assertThat(out.defectPenalty()).isEqualByComparingTo("12.00");
        assertThat(out.hotspotScore()).isEqualByComparingTo("100.00");
        assertThat(out.reviewValueScore()).isEqualByComparingTo("94.80");
        assertThat(out.softCount()).isEqualTo(1);
        assertThat(out.queueTier()).isEqualTo(QueueTier.MINOR_DEFECT_CHECK);
        assertThat(out.systemSuggestion()).isEqualTo(SystemSuggestion.SUGGEST_FOCUSED_CHECK);
    }

    @Test
    void completenessFiveSubItemsFollowExactDefectCodeMappings() {
        EvidencePackage pkg = baseCompliantPackage();
        pkg.setVisionConfidence(new BigDecimal("80.00"));

        ScoringOutcome withNonDeductingDefects = scoringService.calculateScore(
                pkg,
                List.of(),
                List.of(
                        defect(DefectCode.R04_REPORT_DELAY_EXCEEDED, DefectSeverity.SOFT),
                        defect(DefectCode.R05_SOFTWARE_EDITED, DefectSeverity.RISK),
                        defect(DefectCode.VISION_PLATE_MISMATCH, DefectSeverity.SOFT)
                ),
                0L,
                defaultWeights
        );
        assertThat(withNonDeductingDefects.completenessScore()).isEqualByComparingTo("100.00");
        assertThat(withNonDeductingDefects.defectPenalty()).isEqualByComparingTo("49.00");
        assertThat(withNonDeductingDefects.queueTier()).isEqualTo(QueueTier.MINOR_DEFECT_CHECK);

        ScoringOutcome mediaDeducted = scoringService.calculateScore(
                pkg,
                List.of(),
                List.of(defect(DefectCode.R02_PHOTO_MIN_INTERVAL_SEC, DefectSeverity.HARD)),
                0L,
                defaultWeights
        );
        assertThat(mediaDeducted.completenessScore()).isEqualByComparingTo("60.00");
        assertThat(mediaDeducted.queueTier()).isEqualTo(QueueTier.PROPOSED_REJECT);
        assertThat(mediaDeducted.systemSuggestion()).isEqualTo(SystemSuggestion.SUGGEST_RETURN);

        ScoringOutcome timeAndGpsAndRefDeducted = scoringService.calculateScore(
                pkg,
                List.of(),
                List.of(
                        defect(DefectCode.R05_EXIF_TIME_MISSING, DefectSeverity.SOFT),
                        defect(DefectCode.R06_GPS_MISSING, DefectSeverity.SOFT),
                        defect(DefectCode.VISION_PLATE_UNCLEAR, DefectSeverity.SOFT),
                        defect(DefectCode.VISION_REFERENCE_MISSING, DefectSeverity.SOFT)
                ),
                0L,
                defaultWeights
        );
        assertThat(timeAndGpsAndRefDeducted.completenessScore()).isEqualByComparingTo("40.00");
    }

    @Test
    void aiDegradedUsesCombinedNeutralTenPointsForVisionElementsAndFiftyForVisionConfidence() {
        EvidencePackage pkg = baseCompliantPackage();
        pkg.setAiDegraded(true);
        pkg.setDetectedPlate(null);
        pkg.setVisionConfidence(new BigDecimal("99.00"));
        pkg.setDistrictCode(null);

        PreauditDefect degradedDefect = defect(DefectCode.AI_SERVICE_DEGRADED, DefectSeverity.RISK);
        ScoringOutcome out = scoringService.calculateScore(pkg, List.of(), List.of(degradedDefect), 10L, defaultWeights);

        assertThat(out.completenessScore()).isEqualByComparingTo("90.00");
        assertThat(out.defectPenalty()).isEqualByComparingTo("25.00");
        assertThat(out.visionConfidence()).isEqualByComparingTo("50.00");
        assertThat(out.hotspotScore()).isEqualByComparingTo("20.00");
        assertThat(out.reviewValueScore()).isEqualByComparingTo("66.25");
        assertThat(out.queueTier()).isEqualTo(QueueTier.MINOR_DEFECT_CHECK);
        assertThat(out.systemSuggestion()).isEqualTo(SystemSuggestion.SUGGEST_FOCUSED_CHECK);
    }

    @Test
    void penaltyCapsAtHundredAndLowScoreZeroDefectRoutesToProposedReject() {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setId(99L);
        pkg.setReportedPlate("京AT0099");
        pkg.setDetectedPlate(null);
        pkg.setAiDegraded(false);
        pkg.setVisionConfidence(new BigDecimal("10.00"));
        pkg.setDistrictCode("");

        EvidenceMedia m = new EvidenceMedia();
        m.setMediaType(MediaType.PHOTO.name());

        ScoringWeightsSnapshot highMinorThreshold = new ScoringWeightsSnapshot(
                new BigDecimal("0.3000"),
                new BigDecimal("0.3500"),
                new BigDecimal("0.2000"),
                new BigDecimal("0.1500"),
                new BigDecimal("85.0000"),
                new BigDecimal("60.0000"),
                List.of()
        );

        ScoringOutcome lowScoreZeroDefect = scoringService.calculateScore(
                pkg,
                List.of(m),
                List.of(),
                0L,
                highMinorThreshold
        );
        assertThat(lowScoreZeroDefect.completenessScore()).isEqualByComparingTo("50.00");
        assertThat(lowScoreZeroDefect.reviewValueScore()).isEqualByComparingTo("55.00");
        assertThat(lowScoreZeroDefect.queueTier()).isEqualTo(QueueTier.PROPOSED_REJECT);

        ScoringOutcome cappedPenalty = scoringService.calculateScore(
                pkg,
                List.of(m),
                List.of(
                        defect(DefectCode.R01_PHOTO_MIN_COUNT, DefectSeverity.HARD),
                        defect(DefectCode.R02_PHOTO_MIN_INTERVAL_SEC, DefectSeverity.HARD),
                        defect(DefectCode.R06_GPS_DRIFT_EXCEEDED, DefectSeverity.HARD)
                ),
                0L,
                defaultWeights
        );
        assertThat(cappedPenalty.defectPenalty()).isEqualByComparingTo("100.00");
    }

    @Test
    void imageDownsamplerResizesOversizedJpegInMemoryAndPassesThroughSmallOrWebp() throws Exception {
        byte[] largeJpeg = makeJpeg(2400, 1800);
        byte[] downsampled = imageDownsampler.downsampleIfNeeded(largeJpeg, "image/jpeg");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(downsampled));
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isEqualTo(1600);
        assertThat(decoded.getHeight()).isEqualTo(1200);

        byte[] smallJpeg = makeJpeg(800, 600);
        byte[] untouchedSmall = imageDownsampler.downsampleIfNeeded(smallJpeg, "image/jpeg");
        assertThat(untouchedSmall).isSameAs(smallJpeg);

        byte[] fakeWebp = "RIFFxxxxWEBPVP8 ".getBytes(StandardCharsets.US_ASCII);
        byte[] untouchedWebp = imageDownsampler.downsampleIfNeeded(fakeWebp, "image/webp");
        assertThat(untouchedWebp).isSameAs(fakeWebp);
    }

    @Test
    void imageDownsamplerAppliesExifOrientation6SwapAndRejectsPixelBombBeforeDecode() throws Exception {
        BufferedImage raw = new BufferedImage(2400, 1200, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = raw.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 2400, 1200);
        g.setColor(Color.RED);
        g.fillRect(0, 0, 450, 450);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(raw, "jpg", baos);
        byte[] jpegWithOrientation6 = injectExifOrientation(baos.toByteArray(), 6);

        byte[] downsampled = imageDownsampler.downsampleIfNeeded(jpegWithOrientation6, "image/jpeg");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(downsampled));
        assertThat(decoded).isNotNull();
        assertThat(decoded.getWidth()).isEqualTo(800);
        assertThat(decoded.getHeight()).isEqualTo(1600);

        Color topRight = new Color(decoded.getRGB(700, 100));
        Color topLeft = new Color(decoded.getRGB(100, 100));
        assertThat(topRight.getRed()).isGreaterThan(180);
        assertThat(topRight.getBlue()).isLessThan(80);
        assertThat(topLeft.getBlue()).isGreaterThan(180);
        assertThat(topLeft.getRed()).isLessThan(80);

        byte[] bombPngHeader = makeMinimalPngHeader(7000, 6000);
        assertThatThrownBy(() -> imageDownsampler.downsampleIfNeeded(bombPngHeader, "image/png"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("7000x6000");
    }

    @Test
    void fallbackOpinionOmitsPositiveGenericClausesWhenDegradedOrDefectLacksDedicatedClauseAndFiltersForbiddenRefs() {
        NormKnowledgeClause genericClause = new NormKnowledgeClause();
        genericClause.setClauseCode("CLAUSE_GEN_GAT832_41");
        genericClause.setRegulationName("GA/T 832-2014");
        genericClause.setArticleNo("第4.1条");
        genericClause.setDefectCodeRef(null);
        genericClause.setTemplatePhrase("该证据包原始媒体文件哈希完整、关键视觉要素清晰可辨，满足规范要求。");

        EvidencePackage degradedPkg = baseCompliantPackage();
        degradedPkg.setAiDegraded(true);
        BuiltOpinion degradedOpinion = fallbackOpinionBuilder.buildFallbackOpinion(
                degradedPkg,
                List.of(defect(DefectCode.AI_SERVICE_DEGRADED, DefectSeverity.RISK)),
                List.of(genericClause)
        );
        assertThat(degradedOpinion.citedClauses()).isEmpty();
        assertThat(degradedOpinion.summaryText()).doesNotContain("关键视觉要素清晰可辨");
        assertThat(degradedOpinion.reasoningMarkdown()).doesNotContain("关键视觉要素清晰可辨");

        EvidencePackage unmatchedDefectPkg = baseCompliantPackage();
        unmatchedDefectPkg.setAiDegraded(false);
        BuiltOpinion unmatchedOpinion = fallbackOpinionBuilder.buildFallbackOpinion(
                unmatchedDefectPkg,
                List.of(defect(DefectCode.VISION_OVEREXPOSED, DefectSeverity.SOFT)),
                List.of(genericClause)
        );
        assertThat(unmatchedOpinion.citedClauses()).isEmpty();
        assertThat(unmatchedOpinion.summaryText()).doesNotContain("关键视觉要素清晰可辨");

        EvidencePackage cleanPkg = baseCompliantPackage();
        cleanPkg.setAiDegraded(false);
        BuiltOpinion cleanOpinion = fallbackOpinionBuilder.buildFallbackOpinion(
                cleanPkg,
                List.of(),
                List.of(genericClause)
        );
        assertThat(cleanOpinion.citedClauses()).hasSize(1);
        assertThat(cleanOpinion.summaryText()).contains("关键视觉要素清晰可辨");

        NormKnowledgeClause forbiddenRefClause = new NormKnowledgeClause();
        forbiddenRefClause.setClauseCode("CLAUSE_BAD_REF");
        forbiddenRefClause.setRegulationName("确认违章处罚规范");
        forbiddenRefClause.setArticleNo("第一条");
        forbiddenRefClause.setDefectCodeRef(DefectCode.VISION_OVEREXPOSED.name());
        forbiddenRefClause.setTemplatePhrase("建议人工核查原图曝光情况。");

        BuiltOpinion guardedOpinion = fallbackOpinionBuilder.buildFallbackOpinion(
                unmatchedDefectPkg,
                List.of(defect(DefectCode.VISION_OVEREXPOSED, DefectSeverity.SOFT)),
                List.of(forbiddenRefClause)
        );
        assertThat(guardedOpinion.guardTriggered()).isTrue();
        assertThat(guardedOpinion.citedClauses()).isEmpty();
        assertThat(guardedOpinion.summaryText()).isEqualTo(guardedOpinion.reasoningMarkdown());
        assertThat(guardedOpinion.summaryText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);
    }

    private EvidencePackage baseCompliantPackage() {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setId(1001L);
        pkg.setReportedPlate("京AT0001");
        pkg.setDetectedPlate("京AT0001");
        pkg.setDistrictCode("110105");
        pkg.setGpsLng(new BigDecimal("116.450000"));
        pkg.setGpsLat(new BigDecimal("39.920000"));
        pkg.setCaptureStartTime(LocalDateTime.of(2026, 12, 1, 10, 0, 0));
        pkg.setCaptureEndTime(LocalDateTime.of(2026, 12, 1, 10, 0, 25));
        pkg.setAiDegraded(false);
        return pkg;
    }

    private PreauditDefect defect(DefectCode code, DefectSeverity severity) {
        PreauditDefect d = new PreauditDefect();
        d.setDefectCode(code.name());
        d.setDefectName(code.getDefaultName());
        d.setSeverity(severity.name());
        d.setSource(code.getSource().name());
        d.setDetailMessage(code.getDefaultName());
        return d;
    }

    private byte[] makeJpeg(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(60, 110, 170));
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    private byte[] injectExifOrientation(byte[] jpeg, int orientation) {
        ByteBuffer tiff = ByteBuffer.allocate(26).order(ByteOrder.BIG_ENDIAN);
        tiff.put((byte) 'M').put((byte) 'M');
        tiff.putShort((short) 0x002A);
        tiff.putInt(8);
        tiff.putShort((short) 1);
        tiff.putShort((short) 0x0112);
        tiff.putShort((short) 3);
        tiff.putInt(1);
        tiff.putShort((short) orientation);
        tiff.putShort((short) 0);
        tiff.putInt(0);

        byte[] exifHeader = new byte[]{'E', 'x', 'i', 'f', 0, 0};
        int app1BodyLen = 2 + exifHeader.length + tiff.capacity();
        ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + app1BodyLen + 4);
        out.write(0xFF);
        out.write(0xD8);
        out.write(0xFF);
        out.write(0xE1);
        out.write((app1BodyLen >> 8) & 0xFF);
        out.write(app1BodyLen & 0xFF);
        out.writeBytes(exifHeader);
        out.writeBytes(tiff.array());
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private byte[] makeMinimalPngHeader(int width, int height) {
        ByteBuffer ihdrData = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN);
        ihdrData.putInt(width);
        ihdrData.putInt(height);
        ihdrData.put((byte) 8);
        ihdrData.put((byte) 2);
        ihdrData.put((byte) 0);
        ihdrData.put((byte) 0);
        ihdrData.put((byte) 0);

        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        out.writeBytes(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        writePngChunk(out, "IHDR", ihdrData.array());
        writePngChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private void writePngChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.length);
        out.writeBytes(lenBuf.array());
        out.writeBytes(typeBytes);
        out.writeBytes(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        ByteBuffer crcBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt((int) crc.getValue());
        out.writeBytes(crcBuf.array());
    }
}
