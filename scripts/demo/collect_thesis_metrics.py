#!/usr/bin/env python3
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from collections import Counter
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DATASET_DIR = REPO_ROOT / "scripts" / "demo" / ".cache" / "dataset"
DEFAULT_OUTPUT_DIR = REPO_ROOT / "scripts" / "demo" / "output"
DEFAULT_THESIS_DOC = REPO_ROOT / "docs" / "delivery" / "THESIS-EXPERIMENT-METRICS.md"
SHANGHAI_TZ = timezone(timedelta(hours=8))

PIPELINE_RE = re.compile(
    r"PREAUDIT_PIPELINE_METRICS\s+"
    r"packageId=(\S+)\s+packageNo=(\S+)\s+status=(\S+)\s+queueTier=(\S+)\s+"
    r"aiDegraded=(\S+)\s+virtualThread=(\S+)\s+"
    r"ruleCheckMs=(\d+)\s+visionInspectMs=(\d+)\s+opinionGenMs=(\d+)\s+"
    r"scoreQueueMs=(\d+)\s+totalMs=(\d+)"
)


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def api_login(client: httpx.Client, backend_url: str, username: str, password: str) -> str:
    resp = client.post(
        f"{backend_url}/api/v1/auth/login",
        json={"username": username, "password": password},
        timeout=15.0,
    )
    resp.raise_for_status()
    return str(resp.json()["data"]["accessToken"])


MIME_BY_EXT: dict[str, str] = {
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
    ".webp": "image/webp",
    ".mp4": "video/mp4",
    ".mov": "video/quicktime",
}


def build_ai_headers() -> dict[str, str]:
    token = (os.environ.get("INTERNAL_TOKEN") or os.environ.get("AI_INTERNAL_TOKEN") or "").strip()
    return {"X-Internal-Token": token} if token else {}


def api_upload(
    client: httpx.Client,
    backend_url: str,
    citizen_token: str,
    files_paths: list[Path],
    reported_plate: str,
    location_text: str,
    district_code: str,
    gps_lng: float | None,
    gps_lat: float | None,
    description: str,
) -> dict:
    multipart = []
    opened = []
    try:
        for p in files_paths:
            mime = MIME_BY_EXT.get(p.suffix.lower(), "application/octet-stream")
            fh = p.open("rb")
            opened.append(fh)
            multipart.append(("files", (p.name, fh, mime)))
        data: dict[str, str] = {
            "reportedPlate": reported_plate,
            "locationText": location_text,
            "districtCode": district_code,
            "description": description,
        }
        if gps_lng is not None:
            data["gpsLng"] = str(gps_lng)
        if gps_lat is not None:
            data["gpsLat"] = str(gps_lat)
        resp = client.post(
            f"{backend_url}/api/v1/citizen/packages",
            headers={"Authorization": f"Bearer {citizen_token}"},
            data=data,
            files=multipart,
            timeout=30.0,
        )
        resp.raise_for_status()
        return resp.json()["data"]
    finally:
        for fh in opened:
            fh.close()


def poll_until_queued(
    client: httpx.Client,
    backend_url: str,
    officer_token: str,
    package_id: str,
    timeout_sec: float = 45.0,
) -> dict:
    deadline = time.monotonic() + timeout_sec
    while time.monotonic() < deadline:
        resp = client.get(
            f"{backend_url}/api/v1/officer/reviews/{package_id}",
            headers={"Authorization": f"Bearer {officer_token}"},
            timeout=15.0,
        )
        if resp.status_code == 200 and resp.json().get("code") == "OK":
            data = resp.json()["data"]
            if data.get("status") in ("QUEUED", "REVIEWING", "ADOPTED", "RETURNED_FOR_CORRECTION", "REJECTED", "PREAUDIT_FAILED"):
                return data
        time.sleep(0.4)
    raise TimeoutError(f"Package {package_id} did not finish preaudit within {timeout_sec}s")


def inspect_ai_subscores(
    client: httpx.Client,
    ai_url: str,
    backend_url: str,
    officer_token: str,
    detail: dict,
) -> dict[str, float] | None:
    images_payload: list[dict] = []
    media_list = detail.get("mediaList") or []
    headers = {"Authorization": f"Bearer {officer_token}"}
    for m in media_list:
        mid = str(m["id"])
        mtype = m["mediaType"]
        if mtype == "VIDEO":
            for kf in m.get("keyframes") or []:
                url = kf["url"]
                full_url = url if url.startswith("http") else f"{backend_url}{url}"
                r = client.get(full_url, headers=headers, timeout=15.0)
                if r.status_code == 200:
                    images_payload.append(
                        {
                            "media_id": mid,
                            "media_type": "VIDEO",
                            "keyframe_index": kf["index"],
                            "image_base64": base64.b64encode(r.content).decode("ascii"),
                        }
                    )
        else:
            url = m["accessUrl"]
            full_url = url if url.startswith("http") else f"{backend_url}{url}"
            r = client.get(full_url, headers=headers, timeout=15.0)
            if r.status_code == 200:
                images_payload.append(
                    {
                        "media_id": mid,
                        "media_type": "PHOTO",
                        "keyframe_index": None,
                        "image_base64": base64.b64encode(r.content).decode("ascii"),
                    }
                )
    if not images_payload:
        return None
    resp = client.post(
        f"{ai_url}/internal/v1/vision/inspect",
        headers=build_ai_headers(),
        json={
            "package_id": str(detail["packageId"]),
            "reported_plate": detail["reportedPlate"],
            "images": images_payload,
        },
        timeout=30.0,
    )
    resp.raise_for_status()
    data = resp.json()
    return data.get("sub_scores")


def collect_online_metrics(
    backend_url: str,
    ai_url: str,
    dataset_dir: Path,
    output_dir: Path,
) -> dict[str, object]:
    manifest = json.loads((dataset_dir / "manifest.json").read_text(encoding="utf-8"))
    cases_spec = manifest["cases"]

    with httpx.Client() as client:
        citizen_token = api_login(client, backend_url, "citizen01", "Citizen@2026")
        officer_token = api_login(client, backend_url, "officer01", "Officer@2026")
        admin_token = api_login(client, backend_url, "admin01", "Admin@2026")

        health_resp = client.get(
            f"{backend_url}/api/v1/internal/orchestrator/health",
            headers={"Authorization": f"Bearer {admin_token}"},
            timeout=15.0,
        )
        health_data = health_resp.json()["data"] if health_resp.status_code == 200 else {}
        try:
            ai_health_resp = client.get(f"{ai_url}/internal/v1/health", timeout=10.0)
            if ai_health_resp.status_code == 200:
                ai_health = ai_health_resp.json()
                if ai_health.get("detector_variant"):
                    health_data["detectorVariant"] = ai_health["detector_variant"]
                if ai_health.get("opinion_engine"):
                    health_data["opinionEngine"] = ai_health["opinion_engine"]
        except Exception:
            pass

        list_resp = client.get(
            f"{backend_url}/api/v1/citizen/packages?page=1&size=100",
            headers={"Authorization": f"Bearer {citizen_token}"},
            timeout=15.0,
        )
        list_resp.raise_for_status()
        existing_records = list_resp.json()["data"]["records"]

        def find_existing(plate: str, duplicate_only: bool = False) -> str | None:
            for rec in existing_records:
                if rec.get("reportedPlate") == plate:
                    is_dup = rec.get("status") == "DUPLICATE_BLOCKED"
                    if duplicate_only and is_dup:
                        return str(rec["packageId"])
                    if not duplicate_only and not is_dup:
                        return str(rec["packageId"])
            return None

        case_rows: list[dict[str, object]] = []
        package_id_to_case: dict[str, str] = {}

        case_order = [
            ("CASE-01-COMPLIANT", False),
            ("CASE-02-INTERVAL-SHORT", False),
            ("CASE-03-VIDEO-SHORT", False),
            ("CASE-03-VIDEO-COMPLIANT-15S", False),
            ("CASE-04-BLUR-AND-OVEREXPOSED", False),
            ("CASE-05-GPS-DRIFT-AND-RESHOOT", False),
            ("CASE-06-DUPLICATE", True),
        ]

        for case_name, is_dup_case in case_order:
            if case_name == "CASE-03-VIDEO-COMPLIANT-15S":
                base_spec = cases_spec["CASE-03-VIDEO-SHORT"]
                plate = base_spec["controlPlate"]
                files = [Path(base_spec["controlVideo"])]
                location_text = base_spec["locationText"]
                district_code = base_spec["districtCode"]
                gps_lng = base_spec.get("gpsLng")
                gps_lat = base_spec.get("gpsLat")
                desc = "15秒合规对照短视频证据包"
            else:
                spec = cases_spec[case_name]
                plate = spec["reportedPlate"]
                files = [Path(f) for f in spec["files"]]
                location_text = spec["locationText"]
                district_code = spec["districtCode"]
                gps_lng = spec.get("gpsLng")
                gps_lat = spec.get("gpsLat")
                desc = spec.get("description", "")

            pkg_id = find_existing(plate, duplicate_only=is_dup_case)
            if pkg_id is None:
                submitted = api_upload(
                    client,
                    backend_url,
                    citizen_token,
                    files,
                    plate,
                    location_text,
                    district_code,
                    gps_lng,
                    gps_lat,
                    desc,
                )
                pkg_id = str(submitted["packageId"])

            package_id_to_case[pkg_id] = case_name

            if is_dup_case:
                c_detail_resp = client.get(
                    f"{backend_url}/api/v1/citizen/packages/{pkg_id}",
                    headers={"Authorization": f"Bearer {citizen_token}"},
                    timeout=15.0,
                )
                c_detail_resp.raise_for_status()
                c_detail = c_detail_resp.json()["data"]
                dup_media_cnt = len(c_detail.get("mediaList") or []) or len(files)
                case_rows.append(
                    {
                        "caseName": case_name,
                        "packageId": pkg_id,
                        "packageNo": c_detail["packageNo"],
                        "mediaSummary": f"{dup_media_cnt} 照片（复用 CASE-01 哈希）",
                        "reportedPlate": plate,
                        "detectedPlate": "-",
                        "subScores": None,
                        "completenessScore": None,
                        "defectPenalty": None,
                        "visionConfidence": None,
                        "hotspotScore": None,
                        "reviewValueScore": None,
                        "defectCodes": [],
                        "defectCounts": {},
                        "defectNote": "`R07` 查重命中（状态 `DUPLICATE_BLOCKED`）",
                        "queueTier": "DUPLICATE_BLOCKED",
                        "status": c_detail["status"],
                    }
                )
            else:
                detail = poll_until_queued(client, backend_url, officer_token, pkg_id)
                sub_scores = inspect_ai_subscores(client, ai_url, backend_url, officer_token, detail)
                media_list = detail.get("mediaList") or []
                photo_cnt = sum(1 for m in media_list if m["mediaType"] == "PHOTO")
                video_cnt = sum(1 for m in media_list if m["mediaType"] == "VIDEO")
                if video_cnt > 0:
                    dur = media_list[0].get("durationSec")
                    kf_cnt = sum(len(m.get("keyframes") or []) for m in media_list if m["mediaType"] == "VIDEO")
                    media_summary = f"{video_cnt} 视频（{dur}s / {kf_cnt} 关键帧）"
                else:
                    media_summary = f"{photo_cnt} 照片"

                defect_counter: Counter[str] = Counter()
                unique_defect_codes: list[str] = []
                for d in detail.get("defects") or []:
                    code = str(d["defectCode"])
                    if code not in defect_counter:
                        unique_defect_codes.append(code)
                    defect_counter[code] += 1

                case_rows.append(
                    {
                        "caseName": case_name,
                        "packageId": pkg_id,
                        "packageNo": detail["packageNo"],
                        "mediaSummary": media_summary,
                        "reportedPlate": plate,
                        "detectedPlate": detail.get("detectedPlate") or "-",
                        "subScores": sub_scores,
                        "completenessScore": detail.get("completenessScore"),
                        "defectPenalty": detail.get("defectPenalty"),
                        "visionConfidence": detail.get("visionConfidence"),
                        "hotspotScore": detail.get("hotspotScore"),
                        "reviewValueScore": detail.get("reviewValueScore"),
                        "defectCodes": unique_defect_codes,
                        "defectCounts": {code: defect_counter[code] for code in unique_defect_codes},
                        "queueTier": detail.get("queueTier"),
                        "status": detail.get("status"),
                    }
                )

    online_data = {
        "capturedAt": datetime.now(SHANGHAI_TZ).isoformat(timespec="seconds"),
        "health": health_data,
        "cases": case_rows,
        "packageIdToCase": package_id_to_case,
    }
    output_dir.mkdir(parents=True, exist_ok=True)
    (output_dir / "online-cases.json").write_text(
        json.dumps(online_data, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"[METRICS] Captured {len(case_rows)} online case metrics")
    return online_data


def parse_pipeline_timings(backend_log: Path, package_id_to_case: dict[str, str]) -> list[dict[str, object]]:
    if not backend_log.is_file():
        return []
    rows: list[dict[str, object]] = []
    seen: set[str] = set()
    for line in backend_log.read_text(encoding="utf-8", errors="replace").splitlines():
        m = PIPELINE_RE.search(line)
        if not m:
            continue
        pkg_id = m.group(1)
        case_name = package_id_to_case.get(pkg_id)
        if not case_name or pkg_id in seen:
            continue
        seen.add(pkg_id)
        rows.append(
            {
                "caseName": case_name,
                "packageId": pkg_id,
                "packageNo": m.group(2),
                "queueTier": m.group(4),
                "virtualThread": m.group(6) == "true",
                "ruleCheckMs": int(m.group(7)),
                "visionInspectMs": int(m.group(8)),
                "opinionGenMs": int(m.group(9)),
                "scoreQueueMs": int(m.group(10)),
                "totalMs": int(m.group(11)),
            }
        )
    return rows


def parse_junit_summary() -> dict[str, object] | None:
    report_dir = REPO_ROOT / "backend" / "target" / "surefire-reports"
    if not report_dir.is_dir():
        return None
    xml_files = sorted(report_dir.glob("TEST-*.xml"))
    if not xml_files:
        return None
    total = 0
    failures = 0
    errors = 0
    skipped = 0
    for xf in xml_files:
        try:
            root = ET.parse(xf).getroot()
            total += int(root.attrib.get("tests", 0))
            failures += int(root.attrib.get("failures", 0))
            errors += int(root.attrib.get("errors", 0))
            skipped += int(root.attrib.get("skipped", 0))
        except Exception:
            continue
    passed = max(0, total - failures - errors - skipped)
    return {
        "suite": "后端 JUnit 单元与集成测试（含 Testcontainers Valkey / WireMock）",
        "command": "./backend/mvnw -f backend/pom.xml -B test",
        "total": total,
        "passed": passed,
        "failed": failures + errors,
        "skipped": skipped,
        "passRate": f"{(passed / total * 100.0):.2f}%" if total > 0 else "N/A",
    }


def parse_pytest_junit(output_dir: Path) -> dict[str, object] | None:
    xml_path = output_dir / "pytest-junit.xml"
    if not xml_path.is_file():
        return None
    root = ET.parse(xml_path).getroot()
    suites = [root] if root.tag == "testsuite" else list(root.findall("testsuite"))
    total = sum(int(s.attrib.get("tests", 0)) for s in suites)
    failures = sum(int(s.attrib.get("failures", 0)) for s in suites)
    errors = sum(int(s.attrib.get("errors", 0)) for s in suites)
    skipped = sum(int(s.attrib.get("skipped", 0)) for s in suites)
    passed = max(0, total - failures - errors - skipped)
    return {
        "suite": "AI 服务 pytest 视觉与合规单测（YOLOX/RapidOCR/五因子/守卫）",
        "command": "uv run --project ai-service pytest ai-service -v",
        "total": total,
        "passed": passed,
        "failed": failures + errors,
        "skipped": skipped,
        "passRate": f"{(passed / total * 100.0):.2f}%" if total > 0 else "N/A",
    }


def parse_vitest_json(output_dir: Path) -> dict[str, object] | None:
    json_path = output_dir / "vitest-report.json"
    if not json_path.is_file():
        return None
    data = json.loads(json_path.read_text(encoding="utf-8"))
    total = int(data.get("numTotalTests", 0))
    passed = int(data.get("numPassedTests", 0))
    failed = int(data.get("numFailedTests", 0))
    skipped = int(data.get("numPendingTests", 0)) + int(data.get("numTodoTests", 0))
    return {
        "suite": "前端 Vitest 组件与路由权限单测（BboxOverlay/权重/终审台）",
        "command": "pnpm --dir frontend test:run",
        "total": total,
        "passed": passed,
        "failed": failed,
        "skipped": skipped,
        "passRate": f"{(passed / total * 100.0):.2f}%" if total > 0 else "N/A",
    }


def parse_playwright_summary(output_dir: Path) -> dict[str, object] | None:
    pw_json = output_dir / "playwright-report.json"
    if not pw_json.is_file():
        return None
    data = json.loads(pw_json.read_text(encoding="utf-8"))
    stats = data.get("stats") or {}
    expected = int(stats.get("expected", 0))
    unexpected = int(stats.get("unexpected", 0))
    skipped = int(stats.get("skipped", 0))
    flaky = int(stats.get("flaky", 0))
    total = expected + unexpected + skipped + flaky
    passed = expected + flaky
    return {
        "suite": "Playwright 全栈串行端到端 E2E 测试（e2e-01..05）",
        "command": "pnpm --dir frontend test:e2e",
        "total": total,
        "passed": passed,
        "failed": unexpected,
        "skipped": skipped,
        "flaky": flaky,
        "passRate": f"{(passed / total * 100.0):.2f}%" if total > 0 else "N/A",
    }


def load_optional_json(path: Path) -> dict | None:
    if not path.is_file():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


def fmt_num(val: object) -> str:
    if val is None:
        return "-"
    try:
        return f"{float(val):.2f}"
    except (TypeError, ValueError):
        return str(val)


def get_git_short_sha() -> str:
    try:
        out = subprocess.check_output(
            ["git", "rev-parse", "--short", "HEAD"],
            cwd=str(REPO_ROOT),
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=5,
        ).strip()
        return out or "unknown"
    except Exception:
        return "unknown"


def render_markdown(payload: dict[str, object]) -> str:
    lines: list[str] = []
    captured_at = payload["capturedAt"]
    git_sha = payload.get("gitCommit", "unknown")
    health = payload.get("health") or {}
    det_engine = health.get("detectorEngine", "unknown")
    det_variant = health.get("detectorVariant")
    det_variant_note = f"（`{det_variant}`）" if det_variant else ""
    ocr_engine = health.get("ocrEngine", "unknown")

    lines.append("# 违法停车证据智能预审系统 — 全栈实测基准数据归档")
    lines.append("")
    lines.append(
        f"> **采集时间**：`{captured_at}` | **提交基线**：`{git_sha}` | "
        f"**运行引擎**：`DETECTOR_ENGINE={det_engine}`{det_variant_note} + "
        f"`OCR_ENGINE={ocr_engine}` + Spring Boot 4 + MySQL 8.4 + Valkey 9"
    )
    lines.append("> **数据真实性声明**：本文档所有五张核心三线表数值均由 `scripts/demo/run-e2e-stack` 在本地全栈真实容器环境中自动化运行并采集生成，未做任何人工篡改或占位捏造。")
    lines.append("")
    lines.append("---")
    lines.append("")

    lines.append("## 表 1：6 类程序化合成测试集视觉五因子、四维复核评分与队列路由实测表")
    lines.append("")
    lines.append("| 测试用例 | 媒体构成 | 识别车牌 | 清晰度 $Q_{blur}$ | 曝光 $Q_{exp}$ | 检测 $Q_{det}$ | 车牌 $Q_{ocr}$ | 真实性 $Q_{auth}$ | 完整性 $C$ | 瑕疵扣分 $D$ | 视觉分 $Q$ | 热点 $H$ | 复核总分 $S$ | 命中瑕疵码（含重复计数） | 入队层级 / 状态 |")
    lines.append("| :--- | :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :--- | :--- |")
    for row in payload.get("cases", []):
        sub = row.get("subScores") or {}
        defect_counts = row.get("defectCounts") or {}
        formatted_defects = []
        for code in row.get("defectCodes") or []:
            cnt = int(defect_counts.get(code, 1))
            formatted_defects.append(f"`{code}`×{cnt}" if cnt > 1 else f"`{code}`")
        defects_str = (
            row.get("defectNote")
            or ", ".join(formatted_defects)
            or "无（0 瑕疵）"
        )
        lines.append(
            f"| `{row['caseName']}` | {row['mediaSummary']} | {row['detectedPlate']} | "
            f"{fmt_num(sub.get('blur'))} | {fmt_num(sub.get('exposure'))} | {fmt_num(sub.get('detection'))} | "
            f"{fmt_num(sub.get('plate_ocr'))} | {fmt_num(sub.get('authenticity'))} | "
            f"{fmt_num(row.get('completenessScore'))} | {fmt_num(row.get('defectPenalty'))} | "
            f"{fmt_num(row.get('visionConfidence'))} | {fmt_num(row.get('hotspotScore'))} | "
            f"**{fmt_num(row.get('reviewValueScore'))}** | {defects_str} | `{row.get('queueTier')}` |"
        )
    lines.append("")

    lines.append("## 表 2：双图证据包与短视频证据包异步预审流水线毫秒级耗时拆解表")
    lines.append("")
    lines.append("| 测试用例 | 证据包编号 | 虚拟线程执行 | 形式规则校验 (ms) | YOLOX+OCR 视觉质检 (ms) | 规范化摘要生成 (ms) | 四维评分与入队 (ms) | 端到端总耗时 (ms) | 目标队列 |")
    lines.append("| :--- | :--- | :---: | ---: | ---: | ---: | ---: | ---: | :--- |")
    for t in payload.get("pipelineTimings", []):
        vt = "是" if t.get("virtualThread") else "否"
        lines.append(
            f"| `{t['caseName']}` | `{t['packageNo']}` | {vt} | "
            f"{t['ruleCheckMs']} | {t['visionInspectMs']} | {t['opinionGenMs']} | "
            f"{t['scoreQueueMs']} | **{t['totalMs']}** | `{t['queueTier']}` |"
        )
    lines.append("")

    perf = payload.get("concurrencyMetrics") or {}
    lat = perf.get("latencyMs") or {}
    raw_conc = perf.get("concurrency")
    conc_int = int(raw_conc) if isinstance(raw_conc, (int, float)) and int(raw_conc) > 0 else None
    conc_label = str(conc_int) if conc_int is not None else "-"
    expected_conflicts = str(conc_int - 1) if conc_int is not None else "-"
    badge_range = perf.get("badgeRange") or (f"JC20001 ~ JC{20000 + conc_int}" if conc_int is not None else "-")
    title_prefix = f"{conc_int} " if conc_int is not None else ""
    lines.append(f"## 表 3：{title_prefix}并发民警抢单原子性与接口延迟压测实测表")
    lines.append("")
    lines.append("| 压测维度 | 实测指标值 | 验收判定口径 |")
    lines.append("| :--- | :--- | :--- |")
    lines.append(f"| 并发线程数与测试民警池 | `{conc_label}` 并发（`{badge_range}`） | {conc_label} 名独立警号民警屏障同步发起 `claim` |")
    lines.append(f"| 动态独立压测证据包 | `{perf.get('packageNo', '-')}`（车牌 `{perf.get('plate', '-')}`） | 内存动态生成唯一哈希图片，避免撞 `R07` 查重 |")
    lines.append(f"| 抢单成功次数（HTTP `200 OK`） | **`{perf.get('successCount', '-')}`**（胜出警号 `{perf.get('winnerBadgeNo', '-')}`） | 严格等于 `1`，杜绝一案多领 |")
    lines.append(f"| 并发冲突拦截次数（HTTP `409 STATE_CONFLICT`） | **`{perf.get('conflictCount', '-')}`** | 严格等于 `{expected_conflicts}`，锁与 `@Version` 乐观锁双重生效 |")
    lines.append(f"| 非预期错误次数 | `{perf.get('unexpectedCount', '-')}` | 严格等于 `0` |")
    lines.append(f"| 响应延迟 Min / Mean (ms) | `{lat.get('min', '-')}` ms / `{lat.get('mean', '-')}` ms | 实测全链路延迟 |")
    lines.append(f"| 响应延迟 P50 / P95 / Max (ms) | `{lat.get('p50', '-')}` ms / `{lat.get('p95', '-')}` ms / `{lat.get('max', '-')}` ms | 实测高并发尾延迟 |")
    lines.append("")

    lines.append("## 表 4：AI 服务离线降级（`BACKEND_FALLBACK`）与 AI 层合规守卫实测对照表（后端二次守卫由 JUnit WireMock 覆盖）")
    lines.append("")
    comp = payload.get("complianceProbe") or {}
    lines.append("| 验证场景 | 触发条件 / 对抗注入测试输入（摘要） | 生成模式 | `guard_triggered` | 实际脱敏输出 / 降级结果 |")
    lines.append("| :--- | :--- | :--- | :---: | :--- |")
    for item in comp.get("aiGuardProbes", []):
        triggered_label = "**`true`（已拦截回退）**" if item.get("guardTriggered") else "`false`（合法放行）"
        summary = str(item.get("outputSummary", "")).replace("|", "\\|").replace("\n", " ")
        injected = str(item.get("injectedPhrase", "")).replace("|", "\\|")
        lines.append(
            f"| {item['scenario']} (`{item['id']}`) | `{injected}` | `{item.get('generationMode')}` | {triggered_label} | {summary} |"
        )
    deg = comp.get("backendDegradedProbe")
    if deg:
        deg_summary = str(deg.get("summaryText", "")).replace("|", "\\|").replace("\n", " ")
        lines.append(
            f"| AI 服务离线容灾降级 (`{deg.get('packageNo')}`) | 停止 `ai-service` 后提交合规双图包 | `{deg.get('generationMode')}` | `{str(bool(deg.get('guardTriggered'))).lower()}` | "
            f"`aiDegraded={deg.get('aiDegraded')}`，`visionConfidence={fmt_num(deg.get('visionConfidence'))}`，瑕疵 `{deg.get('defectCodes')}`，路由 `{deg.get('queueTier')}`；摘要：{deg_summary} |"
        )
    lines.append("")

    lines.append("## 表 5：全栈自动化测试套件用例数与通过率汇总表")
    lines.append("")
    lines.append("| 测试套件 | 验证命令 | 总用例数 | 通过数 | 失败数 | 跳过数 | 通过率 |")
    lines.append("| :--- | :--- | ---: | ---: | ---: | ---: | ---: |")
    total_all = 0
    passed_all = 0
    failed_all = 0
    skipped_all = 0
    for suite in payload.get("testSuites", []):
        total_all += int(suite.get("total", 0))
        passed_all += int(suite.get("passed", 0))
        failed_all += int(suite.get("failed", 0))
        skipped_all += int(suite.get("skipped", 0))
        flaky_cnt = int(suite.get("flaky", 0))
        passed_cell = f"{suite['passed']} (flaky {flaky_cnt})" if flaky_cnt > 0 else str(suite["passed"])
        lines.append(
            f"| {suite['suite']} | `{suite['command']}` | {suite['total']} | {passed_cell} | "
            f"{suite['failed']} | {suite['skipped']} | **{suite['passRate']}** |"
        )
    if total_all > 0:
        lines.append(
            f"| **全栈合计** | `backend + ai-service + frontend + Playwright E2E` | **{total_all}** | **{passed_all}** | **{failed_all}** | **{skipped_all}** | **{(passed_all / total_all * 100.0):.2f}%** |"
        )
    lines.append("")
    lines.append("> **配套高清视觉插图与全栈截图说明**：300 DPI 特征对比图已自动导出至本地 `docs/delivery/figures/`（`laplacian_blur_comparison.png`、`fft_moire_reshoot_comparison.png`），1920×1080 核心交互截图已自动导出至本地 `docs/delivery/screenshots/`（受 `.gitignore` 忽略以保持 Git 仓库轻量干净）。")
    lines.append("")
    return "\n".join(lines)


def sanitize_probe_for_json(comp: dict) -> dict[str, object]:
    safe_probes = []
    for item in comp.get("aiGuardProbes", []):
        safe_probes.append(
            {
                "id": item.get("id"),
                "guardTriggered": item.get("guardTriggered"),
                "generationMode": item.get("generationMode"),
                "outputLength": len(str(item.get("outputSummary", ""))),
            }
        )
    deg = comp.get("backendDegradedProbe")
    safe_deg = None
    if deg:
        safe_deg = {
            "packageId": deg.get("packageId"),
            "packageNo": deg.get("packageNo"),
            "status": deg.get("status"),
            "aiDegraded": deg.get("aiDegraded"),
            "completenessScore": deg.get("completenessScore"),
            "defectPenalty": deg.get("defectPenalty"),
            "visionConfidence": deg.get("visionConfidence"),
            "reviewValueScore": deg.get("reviewValueScore"),
            "queueTier": deg.get("queueTier"),
            "defectCodes": deg.get("defectCodes"),
            "generationMode": deg.get("generationMode"),
            "guardTriggered": deg.get("guardTriggered"),
            "summaryLength": len(str(deg.get("summaryText", ""))),
        }
    return {
        "aiGuardProbes": safe_probes,
        "backendDegradedProbe": safe_deg,
    }


def finalize_metrics(
    output_dir: Path,
    sync_thesis: bool,
    thesis_doc: Path,
    compliance_probe_file: Path | None = None,
) -> None:
    online = load_optional_json(output_dir / "online-cases.json") or {}
    package_id_to_case = online.get("packageIdToCase") or {}
    pipeline_timings = parse_pipeline_timings(output_dir / "backend.log", package_id_to_case)
    concurrency = load_optional_json(output_dir / "concurrency-metrics.json") or {}
    probe_path = compliance_probe_file if compliance_probe_file is not None else (REPO_ROOT / "test-results" / "compliance-probe.json")
    compliance = load_optional_json(probe_path) or {}

    test_suites: list[dict[str, object]] = []
    junit = parse_junit_summary()
    if junit:
        test_suites.append(junit)
    pytest_sum = parse_pytest_junit(output_dir) or load_optional_json(output_dir / "pytest-summary.json")
    if pytest_sum:
        test_suites.append(pytest_sum)
    vitest_sum = parse_vitest_json(output_dir) or load_optional_json(output_dir / "vitest-summary.json")
    if vitest_sum:
        test_suites.append(vitest_sum)
    pw_sum = parse_playwright_summary(output_dir)
    if pw_sum:
        test_suites.append(pw_sum)

    git_sha = get_git_short_sha()
    md_payload: dict[str, object] = {
        "capturedAt": online.get("capturedAt") or datetime.now(SHANGHAI_TZ).isoformat(timespec="seconds"),
        "gitCommit": git_sha,
        "health": online.get("health") or {},
        "cases": online.get("cases") or [],
        "pipelineTimings": pipeline_timings,
        "concurrencyMetrics": concurrency,
        "complianceProbe": compliance,
        "testSuites": test_suites,
    }

    json_payload: dict[str, object] = {
        "capturedAt": md_payload["capturedAt"],
        "gitCommit": git_sha,
        "health": md_payload["health"],
        "cases": md_payload["cases"],
        "pipelineTimings": md_payload["pipelineTimings"],
        "concurrencyMetrics": md_payload["concurrencyMetrics"],
        "complianceProbe": sanitize_probe_for_json(compliance),
        "testSuites": md_payload["testSuites"],
    }

    output_dir.mkdir(parents=True, exist_ok=True)
    json_path = output_dir / "latest-metrics.json"
    md_path = output_dir / "latest-metrics.md"
    json_tmp = output_dir / "latest-metrics.json.tmp"
    md_tmp = output_dir / "latest-metrics.md.tmp"
    json_tmp.write_text(json.dumps(json_payload, ensure_ascii=False, indent=2), encoding="utf-8")
    json_tmp.replace(json_path)
    md_content = render_markdown(md_payload)
    md_tmp.write_text(md_content, encoding="utf-8")
    md_tmp.replace(md_path)
    print(f"[METRICS] Wrote latest metrics to {json_path} and {md_path}")

    if sync_thesis:
        thesis_doc.parent.mkdir(parents=True, exist_ok=True)
        thesis_doc.write_text(md_content, encoding="utf-8")
        print(f"[METRICS] Synced thesis metrics document: {thesis_doc}")


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="采集并汇总全栈 5 项核心实测数据表")
    parser.add_argument("--stage", choices=["online", "finalize"], required=True)
    parser.add_argument("--backend-url", default="http://127.0.0.1:8080")
    parser.add_argument("--ai-url", default="http://127.0.0.1:8001")
    parser.add_argument("--dataset-dir", default=str(DEFAULT_DATASET_DIR))
    parser.add_argument("--output-dir", default=str(DEFAULT_OUTPUT_DIR))
    parser.add_argument("--sync-thesis-metrics", action="store_true")
    parser.add_argument("--thesis-doc", default=str(DEFAULT_THESIS_DOC))
    parser.add_argument("--compliance-probe-file", default="")
    args = parser.parse_args()

    out_dir = Path(args.output_dir).resolve()
    if args.stage == "online":
        collect_online_metrics(
            args.backend_url.rstrip("/"),
            args.ai_url.rstrip("/"),
            Path(args.dataset_dir).resolve(),
            out_dir,
        )
    else:
        probe_file = Path(args.compliance_probe_file).resolve() if args.compliance_probe_file else None
        finalize_metrics(out_dir, args.sync_thesis_metrics, Path(args.thesis_doc).resolve(), probe_file)
    return 0


if __name__ == "__main__":
    sys.exit(main())
