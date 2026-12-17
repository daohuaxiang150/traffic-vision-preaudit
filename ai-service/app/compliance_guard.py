from __future__ import annotations

import re

STANDARD_DISCLAIMER = (
    "以上预审意见仅作为证据形式与质量辅助参考，"
    "不构成违法行为认定或行政处罚决定，"  # compliance-disclaimer
    "最终是否采信由审核民警人工终审签发确定。"
)

SAFE_FALLBACK_BODY = (
    "系统已完成证据形式要件与画面质量自动预审，"
    "具体采信与处置意见请由审核民警结合原始图像与规范条文人工核查确认。"
)

FORBIDDEN_PATTERN = re.compile(
    r"违法成立|构成违法|确认违法|确认违章|确认为?违停|违章成立|存在违法事实|"
    r"行政处罚决定|处罚决定书|依法予以处罚|处以?罚款|拟罚款|罚款金额|罚款\d+|"
    r"生成罚单|驾驶证记\d+分|驾驶证扣分|驾照扣分|扣\d+分|记\d+分|记分建议|扣分处罚|予以扣分"
)


def _strip_trailing_disclaimer(text: str) -> str:
    result = text.strip()
    while result.endswith(STANDARD_DISCLAIMER):
        result = result[: -len(STANDARD_DISCLAIMER)].strip()
    return result


def _strip_disclaimers_for_check(text: str) -> str:
    return _strip_trailing_disclaimer(text).replace(STANDARD_DISCLAIMER, "").strip()


def contains_forbidden_expression(raw_text: str | None) -> bool:
    if not raw_text or not raw_text.strip():
        return False
    body = _strip_disclaimers_for_check(raw_text)
    return bool(FORBIDDEN_PATTERN.search(body))


def inspect_and_guard(raw_text: str | None) -> tuple[str, bool]:
    normalized = (raw_text or "").strip()
    body = _strip_trailing_disclaimer(normalized)
    check_text = body.replace(STANDARD_DISCLAIMER, "").strip()
    if FORBIDDEN_PATTERN.search(check_text):
        return f"{SAFE_FALLBACK_BODY}\n{STANDARD_DISCLAIMER}", True
    if not check_text:
        return f"{SAFE_FALLBACK_BODY}\n{STANDARD_DISCLAIMER}", False
    if normalized.endswith(STANDARD_DISCLAIMER) and not normalized[
        : -len(STANDARD_DISCLAIMER)
    ].strip().endswith(STANDARD_DISCLAIMER):
        return normalized, False
    return f"{body}\n{STANDARD_DISCLAIMER}", False
