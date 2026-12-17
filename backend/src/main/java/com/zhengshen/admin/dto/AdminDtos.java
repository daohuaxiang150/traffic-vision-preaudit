package com.zhengshen.admin.dto;

import com.zhengshen.common.enums.DefectCode;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.DefectSource;
import com.zhengshen.common.enums.UserRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class AdminDtos {

    private AdminDtos() {
    }

    public record AdminUserItem(
            Long id,
            String username,
            String realName,
            String badgeNo,
            String phone,
            UserRole role,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {
    }

    public record AdminCreateUserRequest(
            @NotBlank(message = "用户名不能为空")
            @Size(min = 3, max = 64, message = "用户名长度须在 3 至 64 位之间")
            String username,
            @NotBlank(message = "密码不能为空")
            @Size(min = 8, max = 128, message = "密码长度须在 8 至 128 位之间")
            String password,
            @NotBlank(message = "真实姓名不能为空")
            @Size(min = 1, max = 64, message = "真实姓名长度不能超过 64 位")
            String realName,
            @Size(max = 32, message = "警号长度不能超过 32 位")
            String badgeNo,
            @Size(max = 32, message = "手机号长度不能超过 32 位")
            String phone,
            @NotNull(message = "用户角色不能为空")
            UserRole role
    ) {
    }

    public record AdminUpdateUserRequest(
            @NotBlank(message = "真实姓名不能为空")
            @Size(min = 1, max = 64, message = "真实姓名长度不能超过 64 位")
            String realName,
            @Size(max = 32, message = "警号长度不能超过 32 位")
            String badgeNo,
            @Size(max = 32, message = "手机号长度不能超过 32 位")
            String phone,
            @NotNull(message = "用户角色不能为空")
            UserRole role,
            String password
    ) {
    }

    public record AdminUpdateUserStatusRequest(
            @NotBlank(message = "账号状态不能为空")
            String status
    ) {
    }

    public record RuleConfigItem(
            Long id,
            String ruleCode,
            String ruleName,
            String ruleValue,
            String valueType,
            DefectSeverity severity,
            String legalBasis,
            boolean enabled,
            String description,
            LocalDateTime updatedAt
    ) {
    }

    public record AdminUpdateRuleRequest(
            @NotBlank(message = "规则阈值不能为空")
            @Size(max = 128, message = "规则阈值长度不能超过 128 位")
            String ruleValue,
            DefectSeverity severity,
            @Size(max = 255, message = "法规依据长度不能超过 255 位")
            String legalBasis,
            @NotNull(message = "规则启用状态不能为空")
            Boolean enabled,
            @Size(max = 500, message = "规则说明长度不能超过 500 位")
            String description
    ) {
    }

    public record ScoringWeightEntry(
            Long id,
            String weightKey,
            BigDecimal weightValue,
            String description
    ) {
    }

    public record ScoringWeightsPayload(
            BigDecimal wCompleteness,
            BigDecimal wDefect,
            BigDecimal wVision,
            BigDecimal wHotspot,
            BigDecimal tierHighMin,
            BigDecimal tierMinorMin,
            List<ScoringWeightEntry> items
    ) {
    }

    public record ScoringWeightsUpdateRequest(
            @NotNull(message = "完整性权重不能为空")
            BigDecimal wCompleteness,
            @NotNull(message = "瑕疵扣分权重不能为空")
            BigDecimal wDefect,
            @NotNull(message = "视觉可信度权重不能为空")
            BigDecimal wVision,
            @NotNull(message = "区域热点权重不能为空")
            BigDecimal wHotspot,
            @NotNull(message = "高优队列最低分阈值不能为空")
            BigDecimal tierHighMin,
            @NotNull(message = "轻微瑕疵队列最低分阈值不能为空")
            BigDecimal tierMinorMin
    ) {
    }

    public record NormKnowledgeClauseItem(
            Long id,
            String clauseCode,
            String regulationName,
            String articleNo,
            String clauseText,
            String defectCodeRef,
            String templatePhrase,
            boolean enabled,
            LocalDateTime updatedAt
    ) {
    }

    public record NormClauseUpsertRequest(
            @NotBlank(message = "条文编码不能为空")
            @Size(max = 64, message = "条文编码长度不能超过 64 位")
            String clauseCode,
            @NotBlank(message = "法规规范名称不能为空")
            @Size(max = 200, message = "法规规范名称长度不能超过 200 位")
            String regulationName,
            @NotBlank(message = "条文号不能为空")
            @Size(max = 64, message = "条文号长度不能超过 64 位")
            String articleNo,
            @NotBlank(message = "条文原文不能为空")
            String clauseText,
            @Size(max = 64, message = "关联瑕疵编码长度不能超过 64 位")
            String defectCodeRef,
            @NotBlank(message = "摘要引用模板短语不能为空")
            @Size(max = 500, message = "摘要引用模板短语长度不能超过 500 位")
            String templatePhrase,
            @NotNull(message = "启用状态不能为空")
            Boolean enabled
    ) {
    }

    public record ActionResult(
            boolean success
    ) {
    }

    public record AnalyticsOverview(
            int totalPackages,
            int queuedCount,
            int reviewingCount,
            int signedCount,
            int adoptedCount,
            int returnedCount,
            int rejectedCount,
            int duplicateCount,
            int failedCount,
            int aiDegradedCount,
            BigDecimal avgReviewValueScore,
            BigDecimal adoptRate,
            int highPriorityCount,
            int minorDefectCount,
            int proposedRejectCount
    ) {
    }

    public record DefectDistributionItem(
            DefectCode defectCode,
            String defectName,
            DefectSeverity severity,
            DefectSource source,
            int count,
            BigDecimal ratio
    ) {
    }

    public record DistrictHeatmapItem(
            String districtCode,
            int packageCount,
            int validCount,
            int highPriorityCount,
            BigDecimal avgScore
    ) {
    }

    public record DailyTrendItem(
            String date,
            int uploadedCount,
            int queuedCount,
            int signedCount,
            int adoptedCount,
            int returnedCount,
            int rejectedCount
    ) {
    }
}
