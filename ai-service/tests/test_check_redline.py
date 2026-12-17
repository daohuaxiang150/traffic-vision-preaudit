from __future__ import annotations

import importlib.util
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parents[2] / "scripts" / "check_redline.py"
_SPEC = importlib.util.spec_from_file_location("check_redline_mod", SCRIPT_PATH)
assert _SPEC is not None and _SPEC.loader is not None
check_redline = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(check_redline)


def test_guard_files_require_exact_repo_relative_path(tmp_path: Path) -> None:
    fake_guard = tmp_path / "other" / "compliance_guard.py"
    fake_guard.parent.mkdir(parents=True)
    fake_guard.write_text('MSG = "违法成立"\n', encoding="utf-8")
    violations: list[str] = []
    notes: list[str] = []
    check_redline.scan_file(fake_guard, tmp_path, violations, notes)
    assert len(violations) == 1
    assert len(notes) == 0

    real_guard = tmp_path / "ai-service" / "app" / "compliance_guard.py"
    real_guard.parent.mkdir(parents=True)
    real_guard.write_text('PATTERN = r"违法成立"\n', encoding="utf-8")
    violations.clear()
    notes.clear()
    check_redline.scan_file(real_guard, tmp_path, violations, notes)
    assert len(violations) == 0
    assert len(notes) == 1


def test_disclaimer_exemption_requires_comment_and_strips_only_standard_negation(
    tmp_path: Path,
) -> None:
    sample = tmp_path / "sample.ts"
    sample.write_text(
        'const spoof = "compliance-disclaimer 罚款200元";\n'
        'const mixed = "本案违法成立，不构成违法行为认定或行政处罚决定"; // compliance-disclaimer\n'
        'const valid = "以上预审意见不构成违法行为认定或行政处罚决定"; // compliance-disclaimer\n',
        encoding="utf-8",
    )
    violations: list[str] = []
    notes: list[str] = []
    check_redline.scan_file(sample, tmp_path, violations, notes)
    assert len(violations) == 2
    assert any(":1:" in v for v in violations)
    assert any(":2:" in v for v in violations)


def test_multiline_strings_are_not_stripped_as_comments(tmp_path: Path) -> None:
    java_file = tmp_path / "Block.java"
    java_file.write_text(
        'class Block {\n  String s = """\n    // 违法成立\n    /* 罚款200元 */\n  """;\n}\n',
        encoding="utf-8",
    )
    ts_file = tmp_path / "Tmpl.ts"
    ts_file.write_text("const t = `line1\n// 行政处罚决定\n/* 生成罚单 */\n`;\n", encoding="utf-8")
    sql_file = tmp_path / "seed.sql"
    sql_file.write_text("INSERT INTO t VALUES ('line1\n-- 确认违法\nline3');\n", encoding="utf-8")
    yaml_file = tmp_path / "api.yaml"
    yaml_file.write_text("desc: |\n  # 违法成立\nother: ok # 违法成立\n", encoding="utf-8")

    for fp, expected in [(java_file, 2), (ts_file, 2), (sql_file, 1), (yaml_file, 1)]:
        violations: list[str] = []
        check_redline.scan_file(fp, tmp_path, violations, [])
        assert len(violations) == expected, f"{fp.name}: {violations}"


def test_skip_dirs_and_experiments_scope(tmp_path: Path) -> None:
    assert "experiments" in check_redline.SCOPE_TARGETS["all"]
    assert ".cache" in check_redline.SKIP_DIRS
    assert "output" in check_redline.SKIP_DIRS

    (tmp_path / ".cache").mkdir()
    (tmp_path / ".cache" / "cached.json").write_text('{"x": "违法成立"}', encoding="utf-8")
    (tmp_path / "output").mkdir()
    (tmp_path / "output" / "report.json").write_text('{"y": "违法成立"}', encoding="utf-8")
    kept = tmp_path / "src.py"
    kept.write_text("OK = 1\n", encoding="utf-8")

    collected = check_redline.collect_files(tmp_path, ["."])
    assert collected == [kept]
