#!/usr/bin/env python3
"""违法停车证据智能预审系统 — 法律红线违禁词跨平台扫描脚本（v1.2.1，零第三方依赖，UTF-8）。"""

from __future__ import annotations

import argparse
import ast
import io
import re
import subprocess
import sys
import tokenize
from pathlib import Path

# 权威红线正则（与 AGENTS.md、SPEC-CONTRACTS.md 及 ComplianceOutputGuard 100% 一致；严禁匹配裸词"扣分"防误伤"瑕疵扣分"）
REDLINE_PATTERN = re.compile(
    r"违法成立|构成违法|确认违法|确认违章|确认为?违停|违章成立|存在违法事实|"
    r"行政处罚决定|处罚决定书|依法予以处罚|处以?罚款|拟罚款|罚款金额|罚款\d+|"
    r"生成罚单|驾驶证记\d+分|驾驶证扣分|驾照扣分|扣\d+分|记\d+分|记分建议|扣分处罚|予以扣分"
)

GUARD_FILES = {
    "backend/src/main/java/com/zhengshen/common/compliance/ComplianceOutputGuard.java",
    "ai-service/app/compliance_guard.py",
}
DISCLAIMER_MARKER_RE = re.compile(r"(?:^|[\s*<!/-])compliance-disclaimer(?:\b|$)", re.IGNORECASE)
DISCLAIMER_NEGATION_RE = re.compile(r"不构成违法行为认定或行政处罚决定")
YAML_BLOCK_SCALAR_RE = re.compile(r":\s*[|>][+-]?\d*\s*(?:#.*)?$")
TEXT_SUFFIXES = {
    ".java", ".py", ".ts", ".tsx", ".vue", ".js", ".jsx",
    ".yml", ".yaml", ".sql", ".json", ".html", ".properties",
}
SKIP_DIRS = {
    ".git", "target", "node_modules", "dist", ".venv", "__pycache__",
    ".pytest_cache", "uploads", ".model_cache", "playwright-report", "test-results",
    ".cache", "output",
}

SCOPE_TARGETS: dict[str, list[str]] = {
    "backend": ["backend/src/main"],
    "ai": ["ai-service/app"],
    "frontend": ["frontend/src", "frontend/index.html"],
    "all": [
        "backend/src/main",
        "ai-service/app",
        "frontend/src",
        "frontend/index.html",
        "contracts",
        "scripts/demo",
        "experiments",
    ],
}


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def resolve_repo_root() -> Path:
    proc = subprocess.run(
        ["git", "rev-parse", "--show-toplevel"],
        capture_output=True, text=True, encoding="utf-8", check=False,
    )
    if proc.returncode == 0 and proc.stdout.strip():
        return Path(proc.stdout.strip()).resolve()
    return Path(__file__).resolve().parents[1]


def collect_files(root: Path, targets: list[str]) -> list[Path]:
    found: set[Path] = set()
    for rel in targets:
        target = root / rel
        if not target.exists():
            continue
        if target.is_file():
            if target.suffix.lower() in TEXT_SUFFIXES:
                found.add(target)
        else:
            for fp in target.rglob("*"):
                if not fp.is_file():
                    continue
                if any(part in SKIP_DIRS for part in fp.relative_to(root).parts):
                    continue
                if fp.suffix.lower() in TEXT_SUFFIXES:
                    found.add(fp)
    return sorted(found)


def python_docstring_lines(content: str) -> set[int]:
    """用标准库 AST 精准识别 Python 模块/类/函数级 Docstring 行号，绝不豁免变量赋值模板字符串。"""
    doc_lines: set[int] = set()
    try:
        tree = ast.parse(content)
    except SyntaxError:
        return doc_lines
    for node in ast.walk(tree):
        if isinstance(node, (ast.Module, ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
            if not node.body:
                continue
            first = node.body[0]
            if (
                isinstance(first, ast.Expr)
                and isinstance(first.value, ast.Constant)
                and isinstance(first.value.value, str)
                and first.lineno is not None
                and first.end_lineno is not None
            ):
                doc_lines.update(range(first.lineno, first.end_lineno + 1))
    return doc_lines


def python_comment_starts(content: str) -> dict[int, int]:
    """用标准库 tokenize 精准定位真正的 Python # 注释起始列，绝不误豁免多行字符串模板中的 # 标题。"""
    starts: dict[int, int] = {}
    try:
        for tok in tokenize.generate_tokens(io.StringIO(content).readline):
            if tok.type == tokenize.COMMENT:
                lineno, col = tok.start
                if lineno not in starts or col < starts[lineno]:
                    starts[lineno] = col
    except (tokenize.TokenError, IndentationError):
        pass
    return starts


def strip_non_python_comments(
    line: str,
    suffix: str,
    in_c_block: bool,
    in_html_block: bool,
    multiline_quote: str | None = None,
) -> tuple[str, str, bool, bool, str | None]:
    """引号感知地剥离单行/跨行注释（保留字符串字面量内的 //、--、#），返回有效代码片段与更新后的块注释状态。"""
    if suffix == ".json":
        return line, "", in_c_block, in_html_block, None

    supports_c_block = suffix in {".java", ".ts", ".tsx", ".js", ".jsx", ".sql", ".vue"}
    supports_slash_line = suffix in {".java", ".ts", ".tsx", ".js", ".jsx", ".vue"}
    supports_dash_line = suffix == ".sql"
    supports_hash_line = suffix in {".yml", ".yaml", ".properties"}
    supports_html_block = suffix in {".html", ".vue"}
    supports_java_text_block = suffix == ".java"
    supports_template_literal = suffix in {".ts", ".tsx", ".js", ".jsx", ".vue"}
    supports_sql_multiline_quote = suffix == ".sql"

    if suffix == ".html":
        quote_chars: set[str] = set()
    elif suffix in {".ts", ".tsx", ".js", ".jsx", ".vue"}:
        quote_chars = {"'", '"', "`"}
    else:
        quote_chars = {"'", '"'}

    out: list[str] = []
    comment_out: list[str] = []
    quote: str | None = multiline_quote
    i = 0
    n = len(line)

    while i < n:
        if in_c_block:
            end = line.find("*/", i)
            if end == -1:
                comment_out.append(line[i:])
                return "".join(out), "".join(comment_out), True, in_html_block, None
            comment_out.append(line[i:end + 2])
            in_c_block = False
            i = end + 2
            continue

        if in_html_block:
            end = line.find("-->", i)
            if end == -1:
                comment_out.append(line[i:])
                return "".join(out), "".join(comment_out), in_c_block, True, None
            comment_out.append(line[i:end + 3])
            in_html_block = False
            i = end + 3
            continue

        ch = line[i]
        if quote == '"""':
            if ch == "\\" and i + 1 < n:
                out.append(line[i:i + 2])
                i += 2
                continue
            if line.startswith('"""', i):
                out.append('"""')
                quote = None
                i += 3
                continue
            out.append(ch)
            i += 1
            continue

        if quote is not None:
            out.append(ch)
            if ch == "\\" and suffix != ".sql" and i + 1 < n:
                out.append(line[i + 1])
                i += 2
                continue
            if ch == quote:
                if suffix == ".sql" and quote == "'" and i + 1 < n and line[i + 1] == "'":
                    out.append(line[i + 1])
                    i += 2
                    continue
                quote = None
            i += 1
            continue

        if supports_c_block and line.startswith("/*", i):
            in_c_block = True
            comment_out.append("/*")
            i += 2
            continue
        if supports_html_block and line.startswith("<!--", i):
            in_html_block = True
            comment_out.append("<!--")
            i += 4
            continue
        if supports_slash_line and line.startswith("//", i):
            comment_out.append(line[i:])
            break
        if supports_dash_line and line.startswith("--", i):
            comment_out.append(line[i:])
            break
        if supports_hash_line and ch == "#" and (i == 0 or line[i - 1].isspace()):
            comment_out.append(line[i:])
            break
        if supports_java_text_block and line.startswith('"""', i):
            quote = '"""'
            out.append('"""')
            i += 3
            continue
        if ch in quote_chars:
            quote = ch
            out.append(ch)
            i += 1
            continue

        out.append(ch)
        i += 1

    next_multiline: str | None = None
    if quote == '"""' and supports_java_text_block:
        next_multiline = '"""'
    elif quote == "`" and supports_template_literal:
        next_multiline = "`"
    elif quote == "'" and supports_sql_multiline_quote:
        next_multiline = "'"

    return "".join(out), "".join(comment_out), in_c_block, in_html_block, next_multiline


def scan_file(path: Path, root: Path, violations: list[str], guard_notes: list[str]) -> None:
    try:
        content = path.read_text(encoding="utf-8-sig")
    except (UnicodeDecodeError, OSError):
        return
    rel = path.relative_to(root).as_posix()
    suffix = path.suffix.lower()
    is_python = suffix == ".py"
    is_yaml = suffix in {".yml", ".yaml"}
    py_doc_lines = python_docstring_lines(content) if is_python else set()
    py_comment_cols = python_comment_starts(content) if is_python else {}

    in_c_block = False
    in_html_block = False
    multiline_quote: str | None = None
    yaml_block_indent: int | None = None

    for lineno, line in enumerate(content.splitlines(), start=1):
        if is_python:
            if lineno in py_doc_lines:
                continue
            col = py_comment_cols.get(lineno)
            code_part = line[:col] if col is not None else line
            comment_part = line[col:] if col is not None else ""
        elif is_yaml and yaml_block_indent is not None:
            stripped = line.lstrip(" ")
            indent = len(line) - len(stripped)
            if not stripped or indent > yaml_block_indent:
                code_part = line
                comment_part = ""
            else:
                yaml_block_indent = None
                code_part, comment_part, in_c_block, in_html_block, multiline_quote = strip_non_python_comments(
                    line, suffix, in_c_block, in_html_block, multiline_quote
                )
        else:
            code_part, comment_part, in_c_block, in_html_block, multiline_quote = strip_non_python_comments(
                line, suffix, in_c_block, in_html_block, multiline_quote
            )

        if is_yaml and yaml_block_indent is None and YAML_BLOCK_SCALAR_RE.search(code_part):
            yaml_block_indent = len(line) - len(line.lstrip(" "))

        effective = code_part.strip()
        if comment_part and DISCLAIMER_MARKER_RE.search(comment_part):
            effective = DISCLAIMER_NEGATION_RE.sub("", effective).strip()
        if not effective or not REDLINE_PATTERN.search(effective):
            continue

        if rel in GUARD_FILES:
            guard_notes.append(f"  [EXEMPT-GUARD] {rel}:{lineno}: {effective}")
            continue
        violations.append(f"  [REDLINE] {rel}:{lineno}: {effective}")


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="违法停车证据智能预审系统 — 法律红线违禁词扫描")
    parser.add_argument("--scope", default="all", choices=sorted(SCOPE_TARGETS.keys()))
    parser.add_argument("--allow-empty", action="store_true", help="仅用于空仓库自检演练")
    args = parser.parse_args()

    root = resolve_repo_root()
    files = collect_files(root, SCOPE_TARGETS[args.scope])
    violations: list[str] = []
    guard_notes: list[str] = []
    for fp in files:
        scan_file(fp, root, violations, guard_notes)

    print(f"=== Compliance Redline Scan (scope={args.scope}, scanned {len(files)} files) ===")
    print(f"Repo Root: {root}")
    if len(files) == 0 and not args.allow_empty:
        print("\n--- FAILED: 未扫描到任何源码文件（防止路径错位静默假通过）---")
        return 1
    if guard_notes:
        print("以下命中位于合规守卫定义文件（自动豁免，目视确认为拦截规则即可）：")
        for n in guard_notes:
            print(n)
    if violations:
        print("\n--- FAILED: 检测到疑似越权违法认定或行政处罚文案 ---")
        for v in violations:
            print(v)
        return 1
    print("\n--- PASS: 0 业务红线越权命中 ---")
    return 0


if __name__ == "__main__":
    sys.exit(main())
