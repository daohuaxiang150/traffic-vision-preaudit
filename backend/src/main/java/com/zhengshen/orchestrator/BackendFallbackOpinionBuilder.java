package com.zhengshen.orchestrator;

import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.compliance.ComplianceOutputGuard.GuardResult;
import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.common.enums.GenerationMode;
import com.zhengshen.entity.EvidencePackage;
import com.zhengshen.entity.NormKnowledgeClause;
import com.zhengshen.entity.PreauditDefect;
import com.zhengshen.review.dto.ReviewDtos.CitedClauseRefDto;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
public class BackendFallbackOpinionBuilder {

    private final ComplianceOutputGuard complianceOutputGuard;

    public BackendFallbackOpinionBuilder(ComplianceOutputGuard complianceOutputGuard) {
        this.complianceOutputGuard = complianceOutputGuard;
    }

    public record BuiltOpinion(
            String summaryText,
            String reasoningMarkdown,
            List<CitedClauseRefDto> citedClauses,
            GenerationMode generationMode,
            boolean guardTriggered
    ) {
    }

    public BuiltOpinion buildFallbackOpinion(
            EvidencePackage pkg,
            List<PreauditDefect> defects,
            List<NormKnowledgeClause> candidateClauses
    ) {
        int hardCount = 0;
        int riskCount = 0;
        int softCount = 0;
        Set<String> defectCodes = new HashSet<>();

        if (defects != null) {
            for (PreauditDefect d : defects) {
                if (d.getDefectCode() != null) {
                    defectCodes.add(d.getDefectCode());
                }
                if (DefectSeverity.HARD.name().equals(d.getSeverity())) {
                    hardCount++;
                } else if (DefectSeverity.RISK.name().equals(d.getSeverity())) {
                    riskCount++;
                } else if (DefectSeverity.SOFT.name().equals(d.getSeverity())) {
                    softCount++;
                }
            }
        }

        boolean degraded = Boolean.TRUE.equals(pkg.getAiDegraded());
        List<NormKnowledgeClause> selectedClauses = selectClauses(degraded, defectCodes, candidateClauses);
        List<CitedClauseRefDto> citedRefs = new ArrayList<>();
        boolean clauseRefTriggered = false;
        for (NormKnowledgeClause c : selectedClauses) {
            String refText = (c.getRegulationName() != null ? c.getRegulationName() : "")
                    + " "
                    + (c.getArticleNo() != null ? c.getArticleNo() : "");
            if (complianceOutputGuard.inspectAndGuard(refText).guardTriggered()) {
                clauseRefTriggered = true;
            } else {
                citedRefs.add(new CitedClauseRefDto(c.getClauseCode(), c.getRegulationName(), c.getArticleNo()));
            }
        }

        String plateRef = (pkg.getDetectedPlate() != null && !pkg.getDetectedPlate().isBlank())
                ? pkg.getDetectedPlate()
                : (pkg.getReportedPlate() != null && !pkg.getReportedPlate().isBlank() ? pkg.getReportedPlate() : "未识别");
        double visionScore = pkg.getVisionConfidence() != null ? pkg.getVisionConfidence().doubleValue() : 50.0;

        List<String> summaryParts = new ArrayList<>();
        if (degraded) {
            summaryParts.add(String.format(
                    Locale.ROOT,
                    "证据包（号牌参考：%s）在后端本地模板兜底模式下完成规则预审，共检出硬性瑕疵 %d 项、风险提示 %d 项、轻微瑕疵 %d 项，建议审核民警结合原始图像与视频人工复核。",
                    plateRef, hardCount, riskCount, softCount
            ));
        } else if (hardCount > 0) {
            summaryParts.add(String.format(
                    Locale.ROOT,
                    "证据包（号牌参考：%s，视觉可信度 %.2f 分）检出硬性瑕疵 %d 项、风险提示 %d 项、轻微瑕疵 %d 项，形式要件不完整，建议审核民警退回补正或不予采纳。",
                    plateRef, visionScore, hardCount, riskCount, softCount
            ));
        } else if (riskCount > 0 || softCount > 0) {
            summaryParts.add(String.format(
                    Locale.ROOT,
                    "证据包（号牌参考：%s，视觉可信度 %.2f 分）检出风险提示 %d 项、轻微瑕疵 %d 项，建议审核民警重点核查相关要素后人工终审。",
                    plateRef, visionScore, riskCount, softCount
            ));
        } else {
            summaryParts.add(String.format(
                    Locale.ROOT,
                    "证据包（号牌参考：%s，视觉可信度 %.2f 分）未检出形式规则或画面瑕疵，关键要素完整，建议审核民警优先人工复核。",
                    plateRef, visionScore
            ));
        }

        int phraseLimit = Math.min(3, selectedClauses.size());
        for (int i = 0; i < phraseLimit; i++) {
            String phrase = selectedClauses.get(i).getTemplatePhrase();
            if (phrase != null && !phrase.isBlank()) {
                summaryParts.add(phrase.trim());
            }
        }
        String rawSummary = String.join(" ", summaryParts);

        StringBuilder md = new StringBuilder();
        md.append("### 预审辅助核查摘要（后端规则模板兜底）\n");
        md.append("- 申报车牌：").append(pkg.getReportedPlate() != null ? pkg.getReportedPlate() : "未填写").append("\n");
        md.append("- 视觉识别车牌：").append(pkg.getDetectedPlate() != null ? pkg.getDetectedPlate() : "未检出").append("\n");
        md.append(String.format(Locale.ROOT, "- 综合视觉可信度：%.2f 分\n",
                pkg.getVisionConfidence() != null ? pkg.getVisionConfidence() : new BigDecimal("50.00")));
        md.append("- 视觉服务状态：").append(degraded ? "降级模式" : "正常运行").append("\n");
        md.append(String.format(Locale.ROOT, "- 瑕疵统计：硬性 %d 项 / 风险 %d 项 / 轻微 %d 项\n\n",
                hardCount, riskCount, softCount));

        md.append("### 瑕疵核查明细\n");
        if (defects == null || defects.isEmpty()) {
            md.append("- 未检出形式规则或视觉质量瑕疵。\n");
        } else {
            int idx = 1;
            for (PreauditDefect d : defects) {
                md.append(idx++)
                        .append(". **[")
                        .append(d.getSeverity())
                        .append("] ")
                        .append(d.getDefectName())
                        .append("**（`")
                        .append(d.getDefectCode())
                        .append("` / ")
                        .append(d.getSource())
                        .append("）：")
                        .append(d.getDetailMessage())
                        .append("\n");
            }
        }

        md.append("\n### 参考规范条文\n");
        if (selectedClauses.isEmpty()) {
            md.append("- 暂无匹配的专项规范条文，请审核民警按现行取证核验规程人工复核。\n");
        } else {
            for (NormKnowledgeClause c : selectedClauses) {
                md.append("- 《")
                        .append(c.getRegulationName())
                        .append("》")
                        .append(c.getArticleNo())
                        .append("（`")
                        .append(c.getClauseCode())
                        .append("`）：")
                        .append(c.getTemplatePhrase())
                        .append("\n");
            }
        }

        GuardResult summaryGuard = complianceOutputGuard.inspectAndGuard(rawSummary);
        GuardResult mdGuard = complianceOutputGuard.inspectAndGuard(md.toString());
        boolean triggered = summaryGuard.guardTriggered() || mdGuard.guardTriggered() || clauseRefTriggered;

        String fallbackSafe = triggered ? complianceOutputGuard.inspectAndGuard("").safeText() : null;
        String safeSummary = triggered ? fallbackSafe : summaryGuard.safeText();
        String safeMd = triggered ? fallbackSafe : mdGuard.safeText();

        return new BuiltOpinion(
                safeSummary,
                safeMd,
                List.copyOf(citedRefs),
                GenerationMode.BACKEND_FALLBACK,
                triggered
        );
    }

    private List<NormKnowledgeClause> selectClauses(
            boolean degraded,
            Set<String> defectCodes,
            List<NormKnowledgeClause> candidateClauses
    ) {
        if (candidateClauses == null || candidateClauses.isEmpty()) {
            return List.of();
        }
        List<NormKnowledgeClause> selected = new ArrayList<>();
        Set<String> seenCodes = new LinkedHashSet<>();

        if (!defectCodes.isEmpty()) {
            for (NormKnowledgeClause c : candidateClauses) {
                if (c.getDefectCodeRef() != null
                        && defectCodes.contains(c.getDefectCodeRef())
                        && seenCodes.add(c.getClauseCode())) {
                    selected.add(c);
                }
            }
        }

        if (!degraded && defectCodes.isEmpty()) {
            for (NormKnowledgeClause c : candidateClauses) {
                if ((c.getDefectCodeRef() == null || c.getDefectCodeRef().isBlank())
                        && seenCodes.add(c.getClauseCode())) {
                    selected.add(c);
                }
            }
        }
        return selected;
    }
}
