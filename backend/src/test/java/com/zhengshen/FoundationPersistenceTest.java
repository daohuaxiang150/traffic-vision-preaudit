package com.zhengshen;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.MediaType;
import com.zhengshen.common.enums.PackageStatus;
import com.zhengshen.entity.EvidenceMedia;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.NormKnowledgeClause;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.entity.ScoringWeightConfig;
import com.zhengshen.entity.SysUser;
import com.zhengshen.mapper.EvidenceMediaMapper;
import com.zhengshen.mapper.EvidencePackageMapper;
import com.zhengshen.mapper.NormKnowledgeClauseMapper;
import com.zhengshen.mapper.PreauditDefectMapper;
import com.zhengshen.mapper.RuleConfigMapper;
import com.zhengshen.mapper.ScoringWeightConfigMapper;
import com.zhengshen.mapper.SysUserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class FoundationPersistenceTest {

    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private RuleConfigMapper ruleConfigMapper;
    @Autowired
    private ScoringWeightConfigMapper scoringWeightConfigMapper;
    @Autowired
    private NormKnowledgeClauseMapper normKnowledgeClauseMapper;
    @Autowired
    private EvidencePackageMapper evidencePackageMapper;
    @Autowired
    private EvidenceMediaMapper evidenceMediaMapper;
    @Autowired
    private PreauditDefectMapper preauditDefectMapper;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private DataSource dataSource;

    @Test
    void flywayV1AndV2SeedsAreLoadedCorrectly() {
        List<SysUser> users = sysUserMapper.selectList(null);
        assertThat(users).extracting(SysUser::getUsername)
                .contains("citizen01", "officer01", "admin01");
        SysUser officer = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, "officer01"));
        assertThat(officer.getBadgeNo()).isEqualTo("JC10001");
        SysUser admin = sysUserMapper.selectOne(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, "admin01"));
        assertThat(admin.getBadgeNo()).isNull();

        List<RuleConfig> rules = ruleConfigMapper.selectList(null);
        assertThat(rules).hasSize(7);

        List<ScoringWeightConfig> weights = scoringWeightConfigMapper.selectList(null);
        assertThat(weights).hasSize(6);

        List<NormKnowledgeClause> clauses = normKnowledgeClauseMapper.selectList(null);
        assertThat(clauses.size()).isGreaterThanOrEqualTo(8);
        long generalClauseCount = clauses.stream().filter(c -> c.getDefectCodeRef() == null).count();
        assertThat(generalClauseCount).isGreaterThanOrEqualTo(2);

        Page<NormKnowledgeClause> page = normKnowledgeClauseMapper.selectPage(new Page<>(1, 5), null);
        assertThat(page.getRecords()).hasSize(5);
        assertThat(page.getTotal()).isEqualTo(clauses.size());
    }

    @Test
    void jsonColumnsPersistAndRoundTripWithJackson3() {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setPackageNo("ZS20261201TESTJSON001");
        pkg.setReporterId(1L);
        pkg.setReportedPlate("京AT0001");
        pkg.setLocationText("测试路段");
        pkg.setStatus(PackageStatus.METADATA_PARSED.name());
        pkg.setIsDuplicate(false);
        pkg.setAiDegraded(false);
        pkg.setVersion(0);
        evidencePackageMapper.insert(pkg);
        assertThat(pkg.getId()).isNotNull();
        assertThat(pkg.getCreatedAt()).isNotNull();
        assertThat(pkg.getUpdatedAt()).isNotNull();

        String annotationsJson = jsonMapper.writeValueAsString(List.of(
                Map.of(
                        "x", 0.14,
                        "y", 0.22,
                        "w", 0.52,
                        "h", 0.44,
                        "label", "vehicle:car",
                        "category", "VEHICLE",
                        "confidence", 0.892
                )
        ));
        String keyframesJson = jsonMapper.writeValueAsString(List.of(
                Map.of("index", 0, "timestampSec", 0.50, "storageKey", "kf/0.jpg")
        ));

        EvidenceMedia media = new EvidenceMedia();
        media.setPackageId(pkg.getId());
        media.setMediaType(MediaType.PHOTO.name());
        media.setOriginalFilename("sample.jpg");
        media.setStorageKey("2026/12/sample.jpg");
        media.setMimeType("image/jpeg");
        media.setFileSize(204800L);
        media.setSha256Hash("a".repeat(64));
        media.setVisionAnnotationsJson(annotationsJson);
        media.setKeyframesJson(keyframesJson);
        evidenceMediaMapper.insert(media);

        EvidenceMedia loadedMedia = evidenceMediaMapper.selectById(media.getId());
        assertThat(loadedMedia).isNotNull();
        JsonNode parsedAnnotations = jsonMapper.readTree(loadedMedia.getVisionAnnotationsJson());
        assertThat(parsedAnnotations.isArray()).isTrue();
        assertThat(parsedAnnotations.get(0).get("label").asString()).isEqualTo("vehicle:car");
        assertThat(parsedAnnotations.get(0).get("category").asString()).isEqualTo("VEHICLE");

        PreauditDefect defect = new PreauditDefect();
        defect.setPackageId(pkg.getId());
        defect.setMediaId(media.getId());
        defect.setDefectCode(DefectCode.VISION_IMAGE_BLUR.name());
        defect.setDefectName(DefectCode.VISION_IMAGE_BLUR.getDefaultName());
        defect.setSeverity(DefectCode.VISION_IMAGE_BLUR.getDefaultSeverity().name());
        defect.setSource(DefectCode.VISION_IMAGE_BLUR.getSource().name());
        defect.setDetailMessage("图像清晰度不足");
        defect.setBboxJson("{\"x\":0.1,\"y\":0.2,\"w\":0.3,\"h\":0.4,\"label\":\"blur\"}");
        defect.setConfidence(new BigDecimal("0.8123"));
        preauditDefectMapper.insert(defect);

        PreauditDefect loadedDefect = preauditDefectMapper.selectById(defect.getId());
        JsonNode bbox = jsonMapper.readTree(loadedDefect.getBboxJson());
        assertThat(bbox.get("label").asString()).isEqualTo("blur");
    }

    @Test
    void optimisticLockPreventsConcurrentStaleUpdate() {
        EvidencePackage pkg = new EvidencePackage();
        pkg.setPackageNo("ZS20261201TESTOPTLOCK001");
        pkg.setReporterId(1L);
        pkg.setReportedPlate("京AT0002");
        pkg.setLocationText("乐观锁测试路段");
        pkg.setStatus(PackageStatus.QUEUED.name());
        pkg.setIsDuplicate(false);
        pkg.setAiDegraded(false);
        pkg.setVersion(0);
        evidencePackageMapper.insert(pkg);

        EvidencePackage copyA = evidencePackageMapper.selectById(pkg.getId());
        EvidencePackage copyB = evidencePackageMapper.selectById(pkg.getId());
        assertThat(copyA.getVersion()).isEqualTo(0);
        assertThat(copyB.getVersion()).isEqualTo(0);

        copyA.setStatus(PackageStatus.REVIEWING.name());
        copyA.setAssignedOfficerId(2L);
        int updatedA = evidencePackageMapper.updateById(copyA);
        assertThat(updatedA).isEqualTo(1);
        assertThat(copyA.getVersion()).isEqualTo(1);

        copyB.setStatus(PackageStatus.REVIEWING.name());
        copyB.setAssignedOfficerId(99L);
        int updatedB = evidencePackageMapper.updateById(copyB);
        assertThat(updatedB).isEqualTo(0);

        EvidencePackage finalRow = evidencePackageMapper.selectById(pkg.getId());
        assertThat(finalRow.getVersion()).isEqualTo(1);
        assertThat(finalRow.getAssignedOfficerId()).isEqualTo(2L);
    }

    @Test
    void flywayV3PerformanceIndexesAreCreated() throws Exception {
        Set<String> indexNames = new HashSet<>();
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            for (String table : List.of("evidence_package", "preaudit_defect", "review_signoff_log")) {
                String lookupName = meta.storesUpperCaseIdentifiers() ? table.toUpperCase(Locale.ROOT) : table;
                try (ResultSet rs = meta.getIndexInfo(conn.getCatalog(), null, lookupName, false, false)) {
                    while (rs.next()) {
                        String idxName = rs.getString("INDEX_NAME");
                        if (idxName != null) {
                            indexNames.add(idxName.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }
        assertThat(indexNames).contains(
                "idx_pkg_status_claimed",
                "idx_pkg_status_updated",
                "idx_pkg_final_officer_signed",
                "idx_pkg_created_at",
                "idx_pkg_signed_at",
                "idx_pkg_district_dup_created",
                "idx_defect_created_at",
                "idx_signoff_operated_at"
        );
    }

    @Test
    void flywayV4UniqueIndexesAndFullDefectClauseCoverageAreApplied() throws Exception {
        Set<String> uniqueIndexNames = new HashSet<>();
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            for (String table : List.of("sys_user", "evidence_media")) {
                String lookupName = meta.storesUpperCaseIdentifiers() ? table.toUpperCase(Locale.ROOT) : table;
                try (ResultSet rs = meta.getIndexInfo(conn.getCatalog(), null, lookupName, true, false)) {
                    while (rs.next()) {
                        String idxName = rs.getString("INDEX_NAME");
                        if (idxName != null) {
                            uniqueIndexNames.add(idxName.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        }
        assertThat(uniqueIndexNames).contains(
                "uk_sys_user_badge_no",
                "uk_evidence_media_storage_key"
        );

        EvidenceMedia first = new EvidenceMedia();
        first.setPackageId(990001L);
        first.setMediaType(MediaType.PHOTO.name());
        first.setOriginalFilename("u1.jpg");
        first.setStorageKey("media/20261206/v4-unique-test-key.jpg");
        first.setMimeType("image/jpeg");
        first.setFileSize(128L);
        first.setSha256Hash("a".repeat(64));
        evidenceMediaMapper.insert(first);

        EvidenceMedia duplicateKeyMedia = new EvidenceMedia();
        duplicateKeyMedia.setPackageId(990002L);
        duplicateKeyMedia.setMediaType(MediaType.PHOTO.name());
        duplicateKeyMedia.setOriginalFilename("u2.jpg");
        duplicateKeyMedia.setStorageKey("media/20261206/v4-unique-test-key.jpg");
        duplicateKeyMedia.setMimeType("image/jpeg");
        duplicateKeyMedia.setFileSize(128L);
        duplicateKeyMedia.setSha256Hash("b".repeat(64));
        assertThatThrownBy(() -> evidenceMediaMapper.insert(duplicateKeyMedia))
                .isInstanceOf(DataIntegrityViolationException.class);

        List<NormKnowledgeClause> clauses = normKnowledgeClauseMapper.selectList(
                new LambdaQueryWrapper<NormKnowledgeClause>().eq(NormKnowledgeClause::getEnabled, true)
        );
        Set<String> coveredDefectCodes = new HashSet<>();
        for (NormKnowledgeClause clause : clauses) {
            if (clause.getDefectCodeRef() != null && !clause.getDefectCodeRef().isBlank()) {
                coveredDefectCodes.add(clause.getDefectCodeRef());
            }
        }
        for (DefectCode code : DefectCode.values()) {
            assertThat(coveredDefectCodes).contains(code.name());
        }
    }

    @Test
    void flywayV5NormalizedPlateColumnsAndIndexesArePersisted() throws Exception {
        Set<String> indexNames = new HashSet<>();
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String table = meta.storesUpperCaseIdentifiers() ? "EVIDENCE_PACKAGE" : "evidence_package";
            try (ResultSet rs = meta.getIndexInfo(conn.getCatalog(), null, table, false, false)) {
                while (rs.next()) {
                    String idxName = rs.getString("INDEX_NAME");
                    if (idxName != null) {
                        indexNames.add(idxName.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        assertThat(indexNames).contains(
                "idx_pkg_normalized_plate",
                "idx_pkg_normalized_detected_plate"
        );

        EvidencePackage pkg = new EvidencePackage();
        pkg.setPackageNo("ZS20261206NORMPLATE01");
        pkg.setReporterId(1L);
        pkg.setReportedPlate("京a·t 8899");
        pkg.setDetectedPlate("沪b－54321");
        pkg.setLocationText("归一化车牌测试路段");
        pkg.setStatus(PackageStatus.QUEUED.name());
        pkg.setIsDuplicate(false);
        pkg.setAiDegraded(false);
        pkg.setVersion(0);
        evidencePackageMapper.insert(pkg);

        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT normalized_plate, normalized_detected_plate FROM evidence_package WHERE id = ?")) {
            ps.setLong(1, pkg.getId());
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("京AT8899");
                assertThat(rs.getString(2)).isEqualTo("沪B54321");
            }
        }
    }
}
