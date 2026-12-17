package com.zhengshen.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.zhengshen.admin.dto.AdminDtos.ActionResult;
import com.zhengshen.admin.dto.AdminDtos.AdminCreateUserRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateRuleRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateUserRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUpdateUserStatusRequest;
import com.zhengshen.admin.dto.AdminDtos.AdminUserItem;
import com.zhengshen.admin.dto.AdminDtos.NormClauseUpsertRequest;
import com.zhengshen.admin.dto.AdminDtos.NormKnowledgeClauseItem;
import com.zhengshen.admin.dto.AdminDtos.RuleConfigItem;
import com.zhengshen.admin.dto.AdminDtos.ScoringWeightEntry;
import com.zhengshen.admin.dto.AdminDtos.ScoringWeightsPayload;
import com.zhengshen.admin.dto.AdminDtos.ScoringWeightsUpdateRequest;
import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.api.PageResult;
import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.UserRole;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.entity.NormKnowledgeClause;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.entity.ScoringWeightConfig;
import com.zhengshen.entity.SysUser;
import com.zhengshen.mapper.NormKnowledgeClauseMapper;
import com.zhengshen.mapper.RuleConfigMapper;
import com.zhengshen.mapper.ScoringWeightConfigMapper;
import com.zhengshen.mapper.SysUserMapper;
import com.zhengshen.rule.ComplianceRuleEngine;
import com.zhengshen.rule.RuleConfigCacheService;
import com.zhengshen.scoring.ScoringWeightCacheService;
import com.zhengshen.scoring.ScoringWeightCacheService.ScoringWeightsSnapshot;
import com.zhengshen.security.AuthenticatedUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class AdminGovernanceService {

    private static final BigDecimal ONE = new BigDecimal("1.0000");
    private static final BigDecimal WEIGHT_TOLERANCE = new BigDecimal("0.0001");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final SysUserMapper sysUserMapper;
    private final RuleConfigMapper ruleConfigMapper;
    private final ScoringWeightConfigMapper scoringWeightConfigMapper;
    private final NormKnowledgeClauseMapper normKnowledgeClauseMapper;
    private final RuleConfigCacheService ruleConfigCacheService;
    private final ScoringWeightCacheService scoringWeightCacheService;
    private final PasswordEncoder passwordEncoder;

    public AdminGovernanceService(
            SysUserMapper sysUserMapper,
            RuleConfigMapper ruleConfigMapper,
            ScoringWeightConfigMapper scoringWeightConfigMapper,
            NormKnowledgeClauseMapper normKnowledgeClauseMapper,
            RuleConfigCacheService ruleConfigCacheService,
            ScoringWeightCacheService scoringWeightCacheService,
            PasswordEncoder passwordEncoder
    ) {
        this.sysUserMapper = sysUserMapper;
        this.ruleConfigMapper = ruleConfigMapper;
        this.scoringWeightConfigMapper = scoringWeightConfigMapper;
        this.normKnowledgeClauseMapper = normKnowledgeClauseMapper;
        this.ruleConfigCacheService = ruleConfigCacheService;
        this.scoringWeightCacheService = scoringWeightCacheService;
        this.passwordEncoder = passwordEncoder;
    }

    public PageResult<AdminUserItem> listUsers(
            int page,
            int size,
            UserRole role,
            String status,
            String keyword
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));

        LambdaQueryWrapper<SysUser> wrapper = new LambdaQueryWrapper<>();
        if (role != null) {
            wrapper.eq(SysUser::getRole, role.name());
        }
        if (status != null && !status.isBlank()) {
            String trimmedStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!"ACTIVE".equals(trimmedStatus) && !"DISABLED".equals(trimmedStatus)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "用户状态仅支持 ACTIVE 或 DISABLED");
            }
            wrapper.eq(SysUser::getStatus, trimmedStatus);
        }
        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + escapeLike(keyword.trim()) + "%";
            wrapper.and(w -> w
                    .apply("username LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("real_name LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("badge_no LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("phone LIKE {0} ESCAPE '!'", pattern)
            );
        }
        wrapper.orderByAsc(SysUser::getId);

        Page<SysUser> mpPage = sysUserMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<AdminUserItem> items = mpPage.getRecords().stream().map(this::toAdminUserItem).toList();
        return new PageResult<>(items, mpPage.getTotal(), safePage, safeSize);
    }

    @Transactional
    public AdminUserItem createUser(AdminCreateUserRequest request) {
        String username = request.username().trim();
        Long existingCount = sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)
        );
        if (existingCount != null && existingCount > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户名已存在");
        }
        String badgeNo = trimToNull(request.badgeNo());
        if (badgeNo != null) {
            Long existingBadgeCount = sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>().eq(SysUser::getBadgeNo, badgeNo)
            );
            if (existingBadgeCount != null && existingBadgeCount > 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "警号已存在");
            }
        }

        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRealName(request.realName().trim());
        user.setBadgeNo(badgeNo);
        user.setPhone(trimToNull(request.phone()));
        user.setRole(request.role().name());
        user.setStatus("ACTIVE");
        try {
            sysUserMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            String message = ex.getMessage() != null && ex.getMessage().toLowerCase(Locale.ROOT).contains("badge_no")
                    ? "警号已存在"
                    : "用户名已存在";
            throw new BusinessException(ErrorCode.BAD_REQUEST, message);
        }

        return toAdminUserItem(sysUserMapper.selectById(user.getId()));
    }

    @Transactional
    public AdminUserItem updateUser(Long id, AdminUpdateUserRequest request) {
        SysUser existing = sysUserMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户不存在");
        }

        if (UserRole.ROLE_ADMIN.name().equals(existing.getRole()) && request.role() != UserRole.ROLE_ADMIN) {
            Long currentUserId = resolveCurrentUserId();
            if (currentUserId != null && currentUserId.equals(existing.getId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "不允许降权当前登录的管理员账号");
            }
            ensureNotLastActiveAdmin(existing);
        }

        String newPasswordHash = null;
        if (request.password() != null && !request.password().isEmpty()) {
            if (request.password().isBlank()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "密码不能仅包含空白字符");
            }
            if (request.password().length() < 8 || request.password().length() > 128) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "密码长度须在 8 至 128 位之间");
            }
            newPasswordHash = passwordEncoder.encode(request.password());
        }

        String badgeNo = trimToNull(request.badgeNo());
        if (badgeNo != null) {
            Long existingBadgeCount = sysUserMapper.selectCount(
                    new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getBadgeNo, badgeNo)
                            .ne(SysUser::getId, existing.getId())
            );
            if (existingBadgeCount != null && existingBadgeCount > 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "警号已存在");
            }
        }

        SysUser updateEntity = new SysUser();
        updateEntity.setId(existing.getId());
        updateEntity.setRealName(request.realName().trim());
        updateEntity.setRole(request.role().name());
        if (newPasswordHash != null) {
            updateEntity.setPasswordHash(newPasswordHash);
        }

        LambdaUpdateWrapper<SysUser> wrapper = new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getId, existing.getId())
                .set(SysUser::getBadgeNo, badgeNo)
                .set(SysUser::getPhone, trimToNull(request.phone()));

        try {
            sysUserMapper.update(updateEntity, wrapper);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "警号已存在");
        }
        return toAdminUserItem(sysUserMapper.selectById(existing.getId()));
    }

    @Transactional
    public AdminUserItem updateUserStatus(Long id, AdminUpdateUserStatusRequest request) {
        SysUser existing = sysUserMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        String normalizedStatus = request.status().trim().toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(normalizedStatus) && !"DISABLED".equals(normalizedStatus)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户状态仅支持 ACTIVE 或 DISABLED");
        }
        if ("DISABLED".equals(normalizedStatus)) {
            Long currentUserId = resolveCurrentUserId();
            if (currentUserId != null && currentUserId.equals(existing.getId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "不允许停用当前登录的管理员账号");
            }
            ensureNotLastActiveAdmin(existing);
        }

        SysUser updateEntity = new SysUser();
        updateEntity.setId(existing.getId());
        updateEntity.setStatus(normalizedStatus);
        sysUserMapper.updateById(updateEntity);

        return toAdminUserItem(sysUserMapper.selectById(existing.getId()));
    }

    public List<RuleConfigItem> listRules() {
        List<RuleConfig> list = ruleConfigMapper.selectList(
                new LambdaQueryWrapper<RuleConfig>().orderByAsc(RuleConfig::getId)
        );
        return list.stream().map(this::toRuleConfigItem).toList();
    }

    @Transactional
    public RuleConfigItem updateRule(String ruleCode, AdminUpdateRuleRequest request) {
        RuleConfig existing = ruleConfigMapper.selectOne(
                new LambdaQueryWrapper<RuleConfig>()
                        .eq(RuleConfig::getRuleCode, ruleCode)
                        .last("LIMIT 1")
        );
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "未找到指定的规则编码: " + ruleCode);
        }

        String trimmedVal = request.ruleValue().trim();
        validateRuleValue(existing.getRuleCode(), existing.getValueType(), trimmedVal);

        RuleConfig updateEntity = new RuleConfig();
        updateEntity.setId(existing.getId());
        updateEntity.setRuleValue(trimmedVal);
        updateEntity.setEnabled(request.enabled());
        if (request.severity() != null) {
            updateEntity.setSeverity(request.severity().name());
        }

        LambdaUpdateWrapper<RuleConfig> wrapper = new LambdaUpdateWrapper<RuleConfig>()
                .eq(RuleConfig::getId, existing.getId());
        if (request.legalBasis() != null) {
            wrapper.set(RuleConfig::getLegalBasis, trimToNull(request.legalBasis()));
        }
        if (request.description() != null) {
            wrapper.set(RuleConfig::getDescription, trimToNull(request.description()));
        }

        ruleConfigMapper.update(updateEntity, wrapper);
        runAfterCommit(ruleConfigCacheService::evictCache);
        return toRuleConfigItem(ruleConfigMapper.selectById(existing.getId()));
    }

    public ScoringWeightsPayload getWeights() {
        ScoringWeightsSnapshot snap = scoringWeightCacheService.loadActiveWeights();
        List<ScoringWeightConfig> itemsFromDb = snap.items().isEmpty()
                ? scoringWeightConfigMapper.selectList(
                        new LambdaQueryWrapper<ScoringWeightConfig>().orderByAsc(ScoringWeightConfig::getId)
                )
                : snap.items();
        return toScoringWeightsPayload(snap, itemsFromDb);
    }

    @Transactional
    public ScoringWeightsPayload updateWeights(ScoringWeightsUpdateRequest request) {
        if (request.wCompleteness().compareTo(BigDecimal.ZERO) < 0
                || request.wDefect().compareTo(BigDecimal.ZERO) < 0
                || request.wVision().compareTo(BigDecimal.ZERO) < 0
                || request.wHotspot().compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "各维度评分权重不能为负数");
        }

        BigDecimal w1 = request.wCompleteness().setScale(4, RoundingMode.HALF_UP);
        BigDecimal w2 = request.wDefect().setScale(4, RoundingMode.HALF_UP);
        BigDecimal w3 = request.wVision().setScale(4, RoundingMode.HALF_UP);
        BigDecimal w4 = request.wHotspot().setScale(4, RoundingMode.HALF_UP);

        if (w1.compareTo(ONE) > 0 || w2.compareTo(ONE) > 0
                || w3.compareTo(ONE) > 0 || w4.compareTo(ONE) > 0) {
            throw new BusinessException(ErrorCode.WEIGHT_SUM_INVALID, "单项评分权重不能超过 1.0000");
        }

        BigDecimal sum = w1.add(w2).add(w3).add(w4);
        if (sum.subtract(ONE).abs().compareTo(WEIGHT_TOLERANCE) > 0) {
            throw new BusinessException(ErrorCode.WEIGHT_SUM_INVALID, "四维评分权重之和必须等于 1.0000（容差 ±0.0001）");
        }

        BigDecimal tierMinorMin = request.tierMinorMin().setScale(4, RoundingMode.HALF_UP);
        BigDecimal tierHighMin = request.tierHighMin().setScale(4, RoundingMode.HALF_UP);
        if (tierMinorMin.compareTo(BigDecimal.ZERO) <= 0
                || tierHighMin.compareTo(tierMinorMin) <= 0
                || tierHighMin.compareTo(HUNDRED) > 0) {
            throw new BusinessException(
                    ErrorCode.BAD_REQUEST,
                    "分级阈值必须满足 0 < TIER_MINOR_MIN < TIER_HIGH_MIN <= 100"
            );
        }

        Map<String, BigDecimal> updates = new LinkedHashMap<>();
        updates.put(ScoringWeightCacheService.KEY_W_COMPLETENESS, w1);
        updates.put(ScoringWeightCacheService.KEY_W_DEFECT, w2);
        updates.put(ScoringWeightCacheService.KEY_W_VISION, w3);
        updates.put(ScoringWeightCacheService.KEY_W_HOTSPOT, w4);
        updates.put(ScoringWeightCacheService.KEY_TIER_HIGH_MIN, tierHighMin);
        updates.put(ScoringWeightCacheService.KEY_TIER_MINOR_MIN, tierMinorMin);

        for (Map.Entry<String, BigDecimal> entry : updates.entrySet()) {
            ScoringWeightConfig existing = scoringWeightConfigMapper.selectOne(
                    new LambdaQueryWrapper<ScoringWeightConfig>()
                            .eq(ScoringWeightConfig::getWeightKey, entry.getKey())
                            .last("LIMIT 1")
            );
            if (existing != null) {
                ScoringWeightConfig entity = new ScoringWeightConfig();
                entity.setId(existing.getId());
                entity.setWeightValue(entry.getValue());
                scoringWeightConfigMapper.updateById(entity);
            } else {
                ScoringWeightConfig created = new ScoringWeightConfig();
                created.setWeightKey(entry.getKey());
                created.setWeightValue(entry.getValue());
                created.setDescription(entry.getKey());
                scoringWeightConfigMapper.insert(created);
            }
        }

        runAfterCommit(scoringWeightCacheService::evictCache);
        List<ScoringWeightConfig> itemsFromDb = scoringWeightConfigMapper.selectList(
                new LambdaQueryWrapper<ScoringWeightConfig>().orderByAsc(ScoringWeightConfig::getId)
        );
        ScoringWeightsSnapshot snap = new ScoringWeightsSnapshot(
                w1, w2, w3, w4, tierHighMin, tierMinorMin, itemsFromDb
        );
        return toScoringWeightsPayload(snap, itemsFromDb);
    }

    public PageResult<NormKnowledgeClauseItem> listClauses(
            int page,
            int size,
            String defectCodeRef,
            Boolean enabled,
            String keyword
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, size));

        LambdaQueryWrapper<NormKnowledgeClause> wrapper = new LambdaQueryWrapper<>();
        if (defectCodeRef != null && !defectCodeRef.isBlank()) {
            wrapper.eq(NormKnowledgeClause::getDefectCodeRef, defectCodeRef.trim());
        }
        if (enabled != null) {
            wrapper.eq(NormKnowledgeClause::getEnabled, enabled);
        }
        if (keyword != null && !keyword.isBlank()) {
            String pattern = "%" + escapeLike(keyword.trim()) + "%";
            wrapper.and(w -> w
                    .apply("clause_code LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("regulation_name LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("article_no LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("clause_text LIKE {0} ESCAPE '!'", pattern)
                    .or()
                    .apply("template_phrase LIKE {0} ESCAPE '!'", pattern)
            );
        }
        wrapper.orderByAsc(NormKnowledgeClause::getId);

        Page<NormKnowledgeClause> mpPage = normKnowledgeClauseMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<NormKnowledgeClauseItem> items = mpPage.getRecords().stream().map(this::toClauseItem).toList();
        return new PageResult<>(items, mpPage.getTotal(), safePage, safeSize);
    }

    @Transactional
    public NormKnowledgeClauseItem createClause(NormClauseUpsertRequest request) {
        String code = request.clauseCode().trim();
        Long dupCount = normKnowledgeClauseMapper.selectCount(
                new LambdaQueryWrapper<NormKnowledgeClause>().eq(NormKnowledgeClause::getClauseCode, code)
        );
        if (dupCount != null && dupCount > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "条文编码已存在: " + code);
        }

        String normalizedDefectRef = normalizeAndValidateDefectRef(request.defectCodeRef());

        NormKnowledgeClause entity = new NormKnowledgeClause();
        entity.setClauseCode(code);
        entity.setRegulationName(request.regulationName().trim());
        entity.setArticleNo(request.articleNo().trim());
        entity.setClauseText(request.clauseText().trim());
        entity.setDefectCodeRef(normalizedDefectRef);
        entity.setTemplatePhrase(request.templatePhrase().trim());
        entity.setEnabled(request.enabled());
        try {
            normKnowledgeClauseMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "条文编码已存在: " + code);
        }

        return toClauseItem(normKnowledgeClauseMapper.selectById(entity.getId()));
    }

    @Transactional
    public NormKnowledgeClauseItem updateClause(Long id, NormClauseUpsertRequest request) {
        NormKnowledgeClause existing = normKnowledgeClauseMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "规范条文不存在");
        }

        String code = request.clauseCode().trim();
        Long dupCount = normKnowledgeClauseMapper.selectCount(
                new LambdaQueryWrapper<NormKnowledgeClause>()
                        .eq(NormKnowledgeClause::getClauseCode, code)
                        .ne(NormKnowledgeClause::getId, id)
        );
        if (dupCount != null && dupCount > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "条文编码已存在: " + code);
        }

        String normalizedDefectRef = normalizeAndValidateDefectRef(request.defectCodeRef());

        NormKnowledgeClause updateEntity = new NormKnowledgeClause();
        updateEntity.setId(existing.getId());
        updateEntity.setClauseCode(code);
        updateEntity.setRegulationName(request.regulationName().trim());
        updateEntity.setArticleNo(request.articleNo().trim());
        updateEntity.setClauseText(request.clauseText().trim());
        updateEntity.setTemplatePhrase(request.templatePhrase().trim());
        updateEntity.setEnabled(request.enabled());

        LambdaUpdateWrapper<NormKnowledgeClause> wrapper = new LambdaUpdateWrapper<NormKnowledgeClause>()
                .eq(NormKnowledgeClause::getId, existing.getId())
                .set(NormKnowledgeClause::getDefectCodeRef, normalizedDefectRef);

        try {
            normKnowledgeClauseMapper.update(updateEntity, wrapper);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "条文编码已存在: " + code);
        }
        return toClauseItem(normKnowledgeClauseMapper.selectById(existing.getId()));
    }

    @Transactional
    public ActionResult deleteClause(Long id) {
        NormKnowledgeClause existing = normKnowledgeClauseMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "规范条文不存在");
        }
        normKnowledgeClauseMapper.deleteById(id);
        return new ActionResult(true);
    }

    private void validateRuleValue(String ruleCode, String valueType, String rawValue) {
        if (valueType == null) {
            return;
        }
        switch (valueType.toUpperCase(Locale.ROOT)) {
            case "INT" -> {
                try {
                    int val = Integer.parseInt(rawValue);
                    if (val < 0) {
                        throw new BusinessException(ErrorCode.BAD_REQUEST, "整型规则阈值不能为负数");
                    }
                    validateNumericRuleBounds(ruleCode, BigDecimal.valueOf(val));
                } catch (NumberFormatException ex) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "规则阈值必须为合法整数");
                }
            }
            case "DECIMAL" -> {
                try {
                    BigDecimal val = new BigDecimal(rawValue);
                    if (!Double.isFinite(val.doubleValue()) || val.compareTo(BigDecimal.ZERO) < 0) {
                        throw new BusinessException(ErrorCode.BAD_REQUEST, "数值型规则阈值必须为非负有限数值");
                    }
                    validateNumericRuleBounds(ruleCode, val);
                } catch (NumberFormatException ex) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "规则阈值必须为合法数值");
                }
            }
            case "BOOLEAN" -> {
                if (!"true".equalsIgnoreCase(rawValue) && !"false".equalsIgnoreCase(rawValue)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "布尔型规则值仅支持 true 或 false");
                }
            }
            default -> {
            }
        }
    }

    private void validateNumericRuleBounds(String ruleCode, BigDecimal value) {
        if (ruleCode == null) {
            return;
        }
        switch (ruleCode) {
            case ComplianceRuleEngine.RULE_R01 -> {
                if (value.compareTo(BigDecimal.ONE) < 0 || value.compareTo(BigDecimal.valueOf(50)) > 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "照片最少张数须在 1 至 50 之间");
                }
            }
            case ComplianceRuleEngine.RULE_R02 -> {
                if (value.compareTo(BigDecimal.valueOf(86_400)) > 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "照片最小拍摄间隔不能超过 86400 秒");
                }
            }
            case ComplianceRuleEngine.RULE_R03 -> {
                if (value.compareTo(BigDecimal.valueOf(3_600)) > 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "视频最小时长不能超过 3600 秒");
                }
            }
            case ComplianceRuleEngine.RULE_R04 -> {
                if (value.compareTo(BigDecimal.ONE) < 0 || value.compareTo(BigDecimal.valueOf(8_760)) > 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "举报最大延迟时长须在 1 至 8760 小时之间");
                }
            }
            case ComplianceRuleEngine.RULE_R06 -> {
                if (value.compareTo(BigDecimal.valueOf(100_000)) > 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "GPS 最大允许偏移不能超过 100000 米");
                }
            }
            case ComplianceRuleEngine.RULE_R07 -> {
                if (value.compareTo(BigDecimal.valueOf(43_200)) > 0) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "查重时间窗不能超过 43200 分钟");
                }
            }
            default -> {
            }
        }
    }

    private Long resolveCurrentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
            return user.id();
        }
        return null;
    }

    private void ensureNotLastActiveAdmin(SysUser target) {
        if (!UserRole.ROLE_ADMIN.name().equals(target.getRole()) || !"ACTIVE".equals(target.getStatus())) {
            return;
        }
        Long otherActiveAdmins = sysUserMapper.selectCount(
                new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getRole, UserRole.ROLE_ADMIN.name())
                        .eq(SysUser::getStatus, "ACTIVE")
                        .ne(SysUser::getId, target.getId())
        );
        if (otherActiveAdmins == null || otherActiveAdmins == 0L) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "系统至少须保留一名启用状态的管理员账号");
        }
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private static String escapeLike(String raw) {
        return raw.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    private String normalizeAndValidateDefectRef(String defectCodeRef) {
        String trimmed = trimToNull(defectCodeRef);
        if (trimmed == null) {
            return null;
        }
        try {
            return DefectCode.valueOf(trimmed).name();
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "未知的关联瑕疵编码: " + trimmed);
        }
    }

    private AdminUserItem toAdminUserItem(SysUser u) {
        return new AdminUserItem(
                u.getId(),
                u.getUsername(),
                u.getRealName(),
                u.getBadgeNo(),
                u.getPhone(),
                UserRole.valueOf(u.getRole()),
                u.getStatus(),
                u.getCreatedAt(),
                u.getUpdatedAt()
        );
    }

    private RuleConfigItem toRuleConfigItem(RuleConfig r) {
        return new RuleConfigItem(
                r.getId(),
                r.getRuleCode(),
                r.getRuleName(),
                r.getRuleValue(),
                r.getValueType(),
                DefectSeverity.valueOf(r.getSeverity()),
                r.getLegalBasis(),
                Boolean.TRUE.equals(r.getEnabled()),
                r.getDescription(),
                r.getUpdatedAt()
        );
    }

    private ScoringWeightsPayload toScoringWeightsPayload(
            ScoringWeightsSnapshot snap,
            List<ScoringWeightConfig> items
    ) {
        List<ScoringWeightEntry> entries = items.stream()
                .map(i -> new ScoringWeightEntry(
                        i.getId(),
                        i.getWeightKey(),
                        i.getWeightValue(),
                        i.getDescription()
                ))
                .toList();
        return new ScoringWeightsPayload(
                snap.wCompleteness(),
                snap.wDefect(),
                snap.wVision(),
                snap.wHotspot(),
                snap.tierHighMin(),
                snap.tierMinorMin(),
                entries
        );
    }

    private NormKnowledgeClauseItem toClauseItem(NormKnowledgeClause c) {
        return new NormKnowledgeClauseItem(
                c.getId(),
                c.getClauseCode(),
                c.getRegulationName(),
                c.getArticleNo(),
                c.getClauseText(),
                c.getDefectCodeRef(),
                c.getTemplatePhrase(),
                Boolean.TRUE.equals(c.getEnabled()),
                c.getUpdatedAt()
        );
    }

    private String trimToNull(String val) {
        if (val == null) {
            return null;
        }
        String t = val.trim();
        return t.isEmpty() ? null : t;
    }
}
