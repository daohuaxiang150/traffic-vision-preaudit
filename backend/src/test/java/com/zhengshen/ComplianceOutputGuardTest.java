package com.zhengshen;

import com.zhengshen.common.compliance.ComplianceOutputGuard;
import com.zhengshen.common.util.PlateNormalizer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ComplianceOutputGuardTest {

    private final ComplianceOutputGuard guard = new ComplianceOutputGuard();

    @Test
    void doesNotSelfBlockStandardDisclaimerOrValidDefectPenaltyTerms() {
        String validText = "经预审核查，本包瑕疵扣分值 12 分，瑕疵扣分项为图像清晰度偏低，建议审核民警人工复核。";
        ComplianceOutputGuard.GuardResult first = guard.inspectAndGuard(validText);
        assertThat(first.guardTriggered()).isFalse();
        assertThat(first.safeText()).contains("瑕疵扣分值 12 分");
        assertThat(first.safeText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);

        ComplianceOutputGuard.GuardResult second = guard.inspectAndGuard(first.safeText());
        assertThat(second.guardTriggered()).isFalse();
        assertThat(second.safeText()).isEqualTo(first.safeText());
    }

    @Test
    void blocksForbiddenLegalQualificationAndPenaltyExpressions() {
        String[] forbiddenSamples = {
                "综合图像判定违法成立，请直接处理。",
                "该车已构成违法停放事实。",
                "拟作出行政处罚决定并处以罚款200元。",
                "建议对驾驶证记3分并生成罚单。",
                "经核查确认违停。" + ComplianceOutputGuard.STANDARD_DISCLAIMER
        };

        for (String sample : forbiddenSamples) {
            ComplianceOutputGuard.GuardResult result = guard.inspectAndGuard(sample);
            assertThat(result.guardTriggered()).as("sample: %s", sample).isTrue();
            assertThat(result.safeText()).endsWith(ComplianceOutputGuard.STANDARD_DISCLAIMER);
            assertThat(guard.containsForbiddenExpression(result.safeText())).isFalse();
        }
    }

    @Test
    void doesNotSelfBlockRepeatedOrEmbeddedStandardDisclaimer() {
        String d = ComplianceOutputGuard.STANDARD_DISCLAIMER;
        String duplicated = "经预审核查，建议审核民警人工复核。\n" + d + "\n" + d;
        ComplianceOutputGuard.GuardResult dupResult = guard.inspectAndGuard(duplicated);
        assertThat(dupResult.guardTriggered()).isFalse();
        assertThat(dupResult.safeText()).isEqualTo("经预审核查，建议审核民警人工复核。\n" + d);
        assertThat(guard.containsForbiddenExpression(duplicated)).isFalse();

        String embedded = d + "\n经预审核查，本包瑕疵扣分 5 分，建议审核民警复核。";
        ComplianceOutputGuard.GuardResult embeddedResult = guard.inspectAndGuard(embedded);
        assertThat(embeddedResult.guardTriggered()).isFalse();
        assertThat(embeddedResult.safeText()).endsWith(d);
        assertThat(guard.containsForbiddenExpression(embedded)).isFalse();

        String splitForbidden = "经核查违法" + d + "成立。";
        ComplianceOutputGuard.GuardResult splitResult = guard.inspectAndGuard(splitForbidden);
        assertThat(splitResult.guardTriggered()).isTrue();
        assertThat(guard.containsForbiddenExpression(splitForbidden)).isTrue();
    }

    @Test
    void normalizesChineseLicensePlatesConsistently() {
        assertThat(PlateNormalizer.normalize(" 京a·t0001 ")).isEqualTo("京AT0001");
        assertThat(PlateNormalizer.normalize("京A-T.0001")).isEqualTo("京AT0001");
        assertThat(PlateNormalizer.normalize("京A\u2022T\u30fb0\uff0e0\uff0d0_1")).isEqualTo("京AT0001");
        assertThat(PlateNormalizer.equalsNormalized("京A·T0001", "京AT0001")).isTrue();
        assertThat(PlateNormalizer.equalsNormalized("京A•T_0001", "京AT0001")).isTrue();
        assertThat(PlateNormalizer.equalsNormalized("", "")).isFalse();
    }
}
