package com.zhengshen;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.RuleConfigMapper;
import com.zhengshen.rule.ComplianceRuleEngine;
import com.zhengshen.rule.RuleConfigCacheService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class ComplianceRuleEngineTest {

    @Autowired
    private ComplianceRuleEngine complianceRuleEngine;
    @Autowired
    private EvidencePackageMapper evidencePackageMapper;
    @Autowired
    private EvidenceMediaMapper evidenceMediaMapper;
    @Autowired
    private PreauditDefectMapper preauditDefectMapper;
    @Autowired
    private RuleConfigMapper ruleConfigMapper;
    @Autowired
    private RuleConfigCacheService ruleConfigCacheService;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JsonMapper jsonMapper;

    private final LocalDateTime baseNow = LocalDateTime.of(2026, 6, 1, 12, 0, 0);

    @AfterEach
    void restoreRules() {
        RuleConfig r02 = ruleConfigMapper.selectOne(
                new LambdaQueryWrapper<RuleConfig>().eq(RuleConfig::getRuleCode, ComplianceRuleEngine.RULE_R02)
        );
        if (r02 != null && !"10".equals(r02.getRuleValue())) {
            r02.setRuleValue("10");
            ruleConfigMapper.updateById(r02);
            ruleConfigCacheService.evictCache();
        }
    }

    @Test
    void purePhotoBoundary10Point0FailsAnd10Point1Passes() {
        LocalDateTime t0 = baseNow.minusMinutes(5);
        EvidencePackage pkg10s = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0.plusSeconds(10));
        addPhoto(pkg10s.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(pkg10s.getId(), t0.plusSeconds(10), new BigDecimal("116.400020"), new BigDecimal("39.900010"), "{}");

        List<PreauditDefect> defects10s = complianceRuleEngine.evaluatePackage(pkg10s.getId(), baseNow);
        assertThat(codesOf(defects10s)).containsExactly(DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name());
        assertThat(evidencePackageMapper.selectById(pkg10s.getId()).getStatus())
                .isEqualTo(PackageStatus.RULE_CHECKED.name());

        EvidencePackage pkg10_1s = createPackage(
                new BigDecimal("116.400000"),
                new BigDecimal("39.900000"),
                t0,
                t0.plusSeconds(10).plusNanos(100_000_000L)
        );
        addPhoto(pkg10_1s.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(pkg10_1s.getId(), t0.plusSeconds(10).plusNanos(100_000_000L), new BigDecimal("116.400020"), new BigDecimal("39.900010"), "{}");

        List<PreauditDefect> defects10_1s = complianceRuleEngine.evaluatePackage(pkg10_1s.getId(), baseNow);
        assertThat(defects10_1s).isEmpty();
    }

    @Test
    void pureVideoBoundary12Point0FailsAnd12Point1PassesWithoutR01R02R05() {
        LocalDateTime t0 = baseNow.minusMinutes(5);
        EvidencePackage pkg12s = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0);
        addVideo(pkg12s.getId(), new BigDecimal("12.00"), null);

        List<PreauditDefect> defects12s = complianceRuleEngine.evaluatePackage(pkg12s.getId(), baseNow);
        assertThat(codesOf(defects12s)).containsExactly(DefectCode.R03_VIDEO_MIN_DURATION_SEC.name());
        assertThat(codesOf(defects12s)).doesNotContain(
                DefectCode.R01_PHOTO_MIN_COUNT.name(),
                DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name(),
                DefectCode.R05_EXIF_TIME_MISSING.name(),
                DefectCode.MEDIA_MODE_INVALID.name()
        );

        EvidencePackage pkg12_1s = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0);
        addVideo(pkg12_1s.getId(), new BigDecimal("12.10"), t0);

        List<PreauditDefect> defects12_1s = complianceRuleEngine.evaluatePackage(pkg12_1s.getId(), baseNow);
        assertThat(defects12_1s).isEmpty();
    }

    @Test
    void singlePhotoWithValidExifDoesNotTriggerR05() {
        LocalDateTime t0 = baseNow.minusMinutes(3);
        EvidencePackage pkg = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0);
        addPhoto(pkg.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");

        List<PreauditDefect> defects = complianceRuleEngine.evaluatePackage(pkg.getId(), baseNow);
        assertThat(codesOf(defects)).containsExactlyInAnyOrder(
                DefectCode.R01_PHOTO_MIN_COUNT.name(),
                DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name()
        );
        assertThat(codesOf(defects)).doesNotContain(DefectCode.R05_EXIF_TIME_MISSING.name());
    }

    @Test
    void photosWithoutExifCannotBypassR02AndTriggerR05() {
        EvidencePackage pkg = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), null, null);
        addPhoto(pkg.getId(), null, null, null, "{}");
        addPhoto(pkg.getId(), null, null, null, "{}");

        List<PreauditDefect> defects = complianceRuleEngine.evaluatePackage(pkg.getId(), baseNow);
        assertThat(codesOf(defects)).containsExactlyInAnyOrder(
                DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name(),
                DefectCode.R05_EXIF_TIME_MISSING.name()
        );
    }

    @Test
    void mixedPackageModesEvaluateCorrectly() {
        LocalDateTime t0 = baseNow.minusMinutes(5);

        EvidencePackage validVideoMixed = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0);
        addPhoto(validVideoMixed.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addVideo(validVideoMixed.getId(), new BigDecimal("15.00"), t0);
        assertThat(complianceRuleEngine.evaluatePackage(validVideoMixed.getId(), baseNow)).isEmpty();

        EvidencePackage validPhotoMixed = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0.plusSeconds(20));
        addPhoto(validPhotoMixed.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(validPhotoMixed.getId(), t0.plusSeconds(20), new BigDecimal("116.400010"), new BigDecimal("39.900010"), "{}");
        addVideo(validPhotoMixed.getId(), new BigDecimal("8.00"), t0);
        assertThat(complianceRuleEngine.evaluatePackage(validPhotoMixed.getId(), baseNow)).isEmpty();

        EvidencePackage bothInvalidMixed = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0);
        addPhoto(bothInvalidMixed.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addVideo(bothInvalidMixed.getId(), new BigDecimal("8.00"), t0);
        List<PreauditDefect> bothDefects = complianceRuleEngine.evaluatePackage(bothInvalidMixed.getId(), baseNow);
        assertThat(codesOf(bothDefects)).containsExactlyInAnyOrder(
                DefectCode.R01_PHOTO_MIN_COUNT.name(),
                DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name(),
                DefectCode.R03_VIDEO_MIN_DURATION_SEC.name(),
                DefectCode.MEDIA_MODE_INVALID.name()
        );
    }

    @Test
    void timeDelayFutureSoftwareEditedAndGpsDriftRulesTriggerAccurately() {
        LocalDateTime oldStart = baseNow.minusHours(80);
        EvidencePackage pkg = createPackage(null, null, oldStart, oldStart.plusSeconds(30));
        addPhoto(pkg.getId(), oldStart, null, null, "{\"software\":\"Adobe Photoshop 2026\",\"softwareEdited\":true}");
        addPhoto(pkg.getId(), baseNow.plusSeconds(90), null, null, "{}");

        List<PreauditDefect> defects = complianceRuleEngine.evaluatePackage(pkg.getId(), baseNow);
        assertThat(codesOf(defects)).contains(
                DefectCode.R04_REPORT_DELAY_EXCEEDED.name(),
                DefectCode.R04_FUTURE_CAPTURE_TIME.name(),
                DefectCode.R05_SOFTWARE_EDITED.name(),
                DefectCode.R06_GPS_MISSING.name()
        );

        LocalDateTime recent = baseNow.minusMinutes(10);
        EvidencePackage driftPkg = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), recent, recent.plusSeconds(20));
        addPhoto(driftPkg.getId(), recent, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(driftPkg.getId(), recent.plusSeconds(20), new BigDecimal("116.402500"), new BigDecimal("39.900000"), "{}");

        List<PreauditDefect> driftDefects = complianceRuleEngine.evaluatePackage(driftPkg.getId(), baseNow);
        assertThat(codesOf(driftDefects)).containsExactly(DefectCode.R06_GPS_DRIFT_EXCEEDED.name());
    }

    @Test
    void dynamicRuleUpdateTakesEffectAndReEvaluationIsIdempotent() {
        LocalDateTime t0 = baseNow.minusMinutes(4);
        EvidencePackage pkg = createPackage(new BigDecimal("116.400000"), new BigDecimal("39.900000"), t0, t0.plusSeconds(8));
        addPhoto(pkg.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(pkg.getId(), t0.plusSeconds(8), new BigDecimal("116.400010"), new BigDecimal("39.900010"), "{}");

        List<PreauditDefect> before = complianceRuleEngine.evaluatePackage(pkg.getId(), baseNow);
        assertThat(codesOf(before)).containsExactly(DefectCode.R02_PHOTO_MIN_INTERVAL_SEC.name());

        RuleConfig r02 = ruleConfigMapper.selectOne(
                new LambdaQueryWrapper<RuleConfig>().eq(RuleConfig::getRuleCode, ComplianceRuleEngine.RULE_R02)
        );
        r02.setRuleValue("5");
        ruleConfigMapper.updateById(r02);
        ruleConfigCacheService.evictCache();

        List<PreauditDefect> after = complianceRuleEngine.evaluatePackage(pkg.getId(), baseNow);
        assertThat(after).isEmpty();

        Long remainingCount = preauditDefectMapper.selectCount(
                new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, pkg.getId())
        );
        assertThat(remainingCount).isZero();
    }

    @Test
    void evaluatePackageUsesCreatedAtForR04RejectsNonActiveAndRollsBackDefectsOnOptimisticLockConflict() throws Exception {
        LocalDateTime tenDaysAgo = LocalDateTime.now().minusDays(10);
        LocalDateTime captureStart = tenDaysAgo.minusMinutes(5);
        LocalDateTime captureEnd = captureStart.plusSeconds(20);
        EvidencePackage oldPkg = createPackage(
                new BigDecimal("116.400000"),
                new BigDecimal("39.900000"),
                captureStart,
                captureEnd
        );
        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, oldPkg.getId())
                        .set(EvidencePackage::getCreatedAt, tenDaysAgo)
        );
        addPhoto(oldPkg.getId(), captureStart, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(oldPkg.getId(), captureEnd, new BigDecimal("116.400010"), new BigDecimal("39.900010"), "{}");

        List<PreauditDefect> oldDefects = complianceRuleEngine.evaluatePackage(oldPkg.getId());
        assertThat(oldDefects).isEmpty();

        evidencePackageMapper.update(
                null,
                new LambdaUpdateWrapper<EvidencePackage>()
                        .eq(EvidencePackage::getId, oldPkg.getId())
                        .set(EvidencePackage::getStatus, PackageStatus.QUEUED.name())
        );
        assertThatThrownBy(() -> complianceRuleEngine.evaluatePackage(oldPkg.getId(), baseNow))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.STATE_CONFLICT);

        assertThat(ComplianceRuleEngine.class
                .getMethod("evaluatePackage", Long.class, LocalDateTime.class)
                .isAnnotationPresent(Transactional.class)).isTrue();

        LocalDateTime t0 = baseNow.minusMinutes(5);
        EvidencePackage conflictPkg = createPackage(
                new BigDecimal("116.400000"),
                new BigDecimal("39.900000"),
                t0,
                t0.plusSeconds(20)
        );
        addPhoto(conflictPkg.getId(), t0, new BigDecimal("116.400000"), new BigDecimal("39.900000"), "{}");
        addPhoto(conflictPkg.getId(), t0.plusSeconds(20), new BigDecimal("116.400010"), new BigDecimal("39.900010"), "{}");

        PreauditDefect priorDefect = new PreauditDefect();
        priorDefect.setPackageId(conflictPkg.getId());
        priorDefect.setDefectCode(DefectCode.R01_PHOTO_MIN_COUNT.name());
        priorDefect.setDefectName(DefectCode.R01_PHOTO_MIN_COUNT.getDefaultName());
        priorDefect.setSeverity(DefectSeverity.HARD.name());
        priorDefect.setSource(DefectSource.RULE_ENGINE.name());
        priorDefect.setDetailMessage("历史规则瑕疵");
        preauditDefectMapper.insert(priorDefect);

        EvidencePackageMapper conflictMapper = (EvidencePackageMapper) Proxy.newProxyInstance(
                EvidencePackageMapper.class.getClassLoader(),
                new Class<?>[]{EvidencePackageMapper.class},
                (proxy, method, args) -> {
                    if ("updateById".equals(method.getName())) {
                        return 0;
                    }
                    try {
                        return method.invoke(evidencePackageMapper, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getTargetException();
                    }
                }
        );
        ComplianceRuleEngine conflictEngine = new ComplianceRuleEngine(
                conflictMapper,
                evidenceMediaMapper,
                preauditDefectMapper,
                ruleConfigCacheService,
                jsonMapper
        );
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> txTemplate.executeWithoutResult(
                status -> conflictEngine.evaluatePackage(conflictPkg.getId(), baseNow)
        ))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.OPTIMISTIC_LOCK_FAILED);

        List<PreauditDefect> afterRollback = preauditDefectMapper.selectList(
                new LambdaQueryWrapper<PreauditDefect>().eq(PreauditDefect::getPackageId, conflictPkg.getId())
        );
        assertThat(afterRollback).hasSize(1);
        assertThat(afterRollback.getFirst().getDefectCode()).isEqualTo(DefectCode.R01_PHOTO_MIN_COUNT.name());
        assertThat(evidencePackageMapper.selectById(conflictPkg.getId()).getStatus())
                .isEqualTo(PackageStatus.METADATA_PARSED.name());
    }

    private EvidencePackage createPackage(BigDecimal lng, BigDecimal lat, LocalDateTime start, LocalDateTime end) {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setPackageNo("ZS20260601" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        pkg.setReporterId(1L);
        pkg.setReportedPlate("京AT0001");
        pkg.setLocationText("北京市朝阳区测试路");
        pkg.setDistrictCode("110105");
        pkg.setGpsLng(lng);
        pkg.setGpsLat(lat);
        pkg.setCaptureStartTime(start);
        pkg.setCaptureEndTime(end);
        pkg.setStatus(PackageStatus.METADATA_PARSED.name());
        pkg.setIsDuplicate(false);
        pkg.setAiDegraded(false);
        pkg.setVersion(0);
        evidencePackageMapper.insert(pkg);
        return pkg;
    }

    private void addPhoto(Long packageId, LocalDateTime captureTime, BigDecimal lng, BigDecimal lat, String rawJson) {
        EvidenceMedia media = new EvidenceMedia();
        media.setPackageId(packageId);
        media.setMediaType(MediaType.PHOTO.name());
        media.setOriginalFilename("photo.jpg");
        media.setStorageKey("media/test/" + UUID.randomUUID() + ".jpg");
        media.setMimeType("image/jpeg");
        media.setFileSize(2048L);
        media.setSha256Hash(UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""));
        media.setWidth(1280);
        media.setHeight(720);
        media.setExifCaptureTime(captureTime);
        media.setExifGpsLng(lng);
        media.setExifGpsLat(lat);
        media.setExifRawJson(rawJson);
        evidenceMediaMapper.insert(media);
    }

    private void addVideo(Long packageId, BigDecimal durationSec, LocalDateTime captureTime) {
        EvidenceMedia media = new EvidenceMedia();
        media.setPackageId(packageId);
        media.setMediaType(MediaType.VIDEO.name());
        media.setOriginalFilename("clip.mp4");
        media.setStorageKey("media/test/" + UUID.randomUUID() + ".mp4");
        media.setMimeType("video/mp4");
        media.setFileSize(65536L);
        media.setSha256Hash(UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""));
        media.setWidth(1280);
        media.setHeight(720);
        media.setDurationSec(durationSec);
        media.setExifCaptureTime(captureTime);
        media.setExifRawJson("{}");
        evidenceMediaMapper.insert(media);
    }

    private Set<String> codesOf(List<PreauditDefect> defects) {
        return defects.stream().map(PreauditDefect::getDefectCode).collect(Collectors.toSet());
    }
}
