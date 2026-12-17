from __future__ import annotations

from app.compliance_guard import (
    SAFE_FALLBACK_BODY,
    STANDARD_DISCLAIMER,
    contains_forbidden_expression,
    inspect_and_guard,
)
from app.schemas import (
    CitedClause,
    OpinionClauseInput,
    OpinionGenerateRequest,
    OpinionGenerateResponse,
)


def _select_clauses(request: OpinionGenerateRequest) -> list[OpinionClauseInput]:
    defect_codes = {d.defect_code for d in request.defects}
    selected: list[OpinionClauseInput] = []
    seen_codes: set[str] = set()

    if defect_codes:
        for clause in request.clauses:
            if clause.defect_code_ref in defect_codes and clause.clause_code not in seen_codes:
                selected.append(clause)
                seen_codes.add(clause.clause_code)

    if not selected and not request.ai_degraded and not defect_codes:
        for clause in request.clauses:
            if clause.defect_code_ref is None and clause.clause_code not in seen_codes:
                selected.append(clause)
                seen_codes.add(clause.clause_code)

    return selected


def generate_rule_template_opinion(request: OpinionGenerateRequest) -> OpinionGenerateResponse:
    hard_count = sum(1 for d in request.defects if d.severity == "HARD")
    risk_count = sum(1 for d in request.defects if d.severity == "RISK")
    soft_count = sum(1 for d in request.defects if d.severity == "SOFT")

    selected_clauses = _select_clauses(request)
    cited = [
        CitedClause(
            clause_code=c.clause_code,
            regulation_name=c.regulation_name,
            article_no=c.article_no,
        )
        for c in selected_clauses
    ]

    plate_part = request.detected_plate or request.reported_plate or "未识别"
    summary_parts: list[str] = []
    if request.ai_degraded:
        summary_parts.append(
            f"证据包（号牌参考：{plate_part}）在视觉服务降级状态下完成基础规则预审，"
            f"共检出硬性瑕疵 {hard_count} 项、风险提示 {risk_count} 项、轻微瑕疵 {soft_count} 项，"
            "建议审核民警结合原始证据材料人工复核。"
        )
    elif hard_count > 0:
        summary_parts.append(
            f"证据包（号牌参考：{plate_part}，视觉可信度 {request.vision_confidence:.2f} 分）"
            f"检出硬性瑕疵 {hard_count} 项、风险提示 {risk_count} 项、轻微瑕疵 {soft_count} 项，"
            "证据形式要件存在缺口，建议审核民警退回补正或不予采纳。"
        )
    elif risk_count > 0 or soft_count > 0:
        summary_parts.append(
            f"证据包（号牌参考：{plate_part}，视觉可信度 {request.vision_confidence:.2f} 分）"
            f"检出风险提示 {risk_count} 项、轻微瑕疵 {soft_count} 项，"
            "建议审核民警重点核查对应画面细节与元信息后决定是否采信。"
        )
    else:
        summary_parts.append(
            f"证据包（号牌参考：{plate_part}，视觉可信度 {request.vision_confidence:.2f} 分）"
            "未检出明显形式或画质瑕疵，要素基本完整，建议审核民警优先人工复核确认。"
        )

    for clause in selected_clauses[:3]:
        phrase = clause.template_phrase.strip()
        if phrase:
            summary_parts.append(phrase)

    raw_summary = " ".join(summary_parts)

    md_lines: list[str] = [
        "### 预审辅助核查摘要",
        f"- 申报车牌：{request.reported_plate or '未填写'}",
        f"- 视觉识别车牌：{request.detected_plate or '未检出'}",
        f"- 综合视觉可信度：{request.vision_confidence:.2f} 分",
        f"- 视觉服务状态：{'降级模式' if request.ai_degraded else '正常运行'}",
        f"- 瑕疵统计：硬性 {hard_count} 项 / 风险 {risk_count} 项 / 轻微 {soft_count} 项",
        "",
        "### 瑕疵核查明细",
    ]
    if not request.defects:
        md_lines.append("- 未检出形式规则或视觉质量瑕疵。")
    else:
        for idx, defect in enumerate(request.defects, start=1):
            md_lines.append(
                f"{idx}. **[{defect.severity}] {defect.defect_name}**"
                f"（`{defect.defect_code}` / {defect.source}）：{defect.detail_message}"
            )

    md_lines.append("")
    md_lines.append("### 参考规范条文")
    if not selected_clauses:
        md_lines.append("- 暂无匹配的专项规范条文，请审核民警按现行取证核验规程人工复核。")
    else:
        for clause in selected_clauses:
            md_lines.append(
                f"- 《{clause.regulation_name}》{clause.article_no}（`{clause.clause_code}`）："
                f"{clause.template_phrase}"
            )

    raw_markdown = "\n".join(md_lines)

    guarded_summary, summary_blocked = inspect_and_guard(raw_summary)
    guarded_markdown, markdown_blocked = inspect_and_guard(raw_markdown)

    cited_blocked = False
    safe_cited: list[CitedClause] = []
    for item in cited:
        if (
            contains_forbidden_expression(item.regulation_name)
            or contains_forbidden_expression(item.article_no)
            or contains_forbidden_expression(item.clause_code)
        ):
            cited_blocked = True
            continue
        safe_cited.append(item)

    guard_triggered = summary_blocked or markdown_blocked or cited_blocked

    if guard_triggered:
        guarded_summary = f"{SAFE_FALLBACK_BODY}\n{STANDARD_DISCLAIMER}"
        guarded_markdown = (
            "### 预审辅助核查摘要\n"
            f"{SAFE_FALLBACK_BODY}\n\n"
            f"{STANDARD_DISCLAIMER}"
        )
        tainted_codes = {
            c.clause_code
            for c in selected_clauses
            if contains_forbidden_expression(c.regulation_name)
            or contains_forbidden_expression(c.article_no)
            or contains_forbidden_expression(c.clause_code)
            or contains_forbidden_expression(c.template_phrase)
            or contains_forbidden_expression(c.clause_text)
        }
        safe_cited = [item for item in safe_cited if item.clause_code not in tainted_codes]

    return OpinionGenerateResponse(
        summary_text=guarded_summary,
        reasoning_markdown=guarded_markdown,
        cited_clauses=safe_cited,
        generation_mode="RULE_TEMPLATE",
        guard_triggered=guard_triggered,
    )
