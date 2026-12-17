package com.zhengshen.common.compliance;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class ComplianceOutputGuard {

    public static final String STANDARD_DISCLAIMER =
            "以上预审意见仅作为证据形式与质量辅助参考，不构成违法行为认定或行政处罚决定，最终是否采信由审核民警人工终审签发确定。"; // compliance-disclaimer

    private static final String SAFE_FALLBACK_BODY =
            "系统已完成证据形式要件与画面质量自动预审，具体采信与处置意见请由审核民警结合原始图像与规范条文人工核查确认。";

    private static final Pattern FORBIDDEN_PATTERN = Pattern.compile(
            "违法成立|构成违法|确认违法|确认违章|确认为?违停|违章成立|存在违法事实|"
                    + "行政处罚决定|处罚决定书|依法予以处罚|处以?罚款|拟罚款|罚款金额|罚款\\d+|"
                    + "生成罚单|驾驶证记\\d+分|驾驶证扣分|驾照扣分|扣\\d+分|记\\d+分|记分建议|扣分处罚|予以扣分"
    );

    public record GuardResult(String safeText, boolean guardTriggered) {
    }

    public GuardResult inspectAndGuard(String rawText) {
        String normalized = rawText == null ? "" : rawText.trim();
        String body = stripTrailingDisclaimers(normalized);
        String inspectionText = body.replace(STANDARD_DISCLAIMER, "").trim();
        if (FORBIDDEN_PATTERN.matcher(inspectionText).find()) {
            return new GuardResult(SAFE_FALLBACK_BODY + "\n" + STANDARD_DISCLAIMER, true);
        }
        if (inspectionText.isEmpty()) {
            return new GuardResult(SAFE_FALLBACK_BODY + "\n" + STANDARD_DISCLAIMER, false);
        }
        if (normalized.equals(body + "\n" + STANDARD_DISCLAIMER) || normalized.equals(body + STANDARD_DISCLAIMER)) {
            return new GuardResult(normalized, false);
        }
        return new GuardResult(body + "\n" + STANDARD_DISCLAIMER, false);
    }

    public boolean containsForbiddenExpression(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return false;
        }
        String body = stripTrailingDisclaimers(rawText.trim()).replace(STANDARD_DISCLAIMER, "");
        return FORBIDDEN_PATTERN.matcher(body).find();
    }

    private String stripTrailingDisclaimers(String text) {
        String current = text;
        while (current.endsWith(STANDARD_DISCLAIMER)) {
            current = current.substring(0, current.length() - STANDARD_DISCLAIMER.length()).trim();
        }
        return current;
    }
}
