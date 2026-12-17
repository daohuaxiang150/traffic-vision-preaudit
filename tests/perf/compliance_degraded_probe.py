#!/usr/bin/env python3
from __future__ import annotations

import argparse
import importlib.util
import io
import json
import os
import random
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx
import numpy as np
import piexif
from PIL import Image, ImageDraw

REPO_ROOT = Path(__file__).resolve().parents[2]
SHANGHAI_TZ = timezone(timedelta(hours=8))


def _load_compliance_guard():
    guard_path = REPO_ROOT / "ai-service" / "app" / "compliance_guard.py"
    spec = importlib.util.spec_from_file_location("zhengshen_compliance_guard", guard_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load compliance guard module from {guard_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _load_exif_utils():
    utils_path = REPO_ROOT / "scripts" / "demo" / "exif_utils.py"
    spec = importlib.util.spec_from_file_location("zhengshen_exif_utils", utils_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load exif utils module from {utils_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


_GUARD = _load_compliance_guard()
STANDARD_DISCLAIMER: str = _GUARD.STANDARD_DISCLAIMER
decimal_to_dms_rational = _load_exif_utils().decimal_to_dms_rational


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def build_ai_headers() -> dict[str, str]:
    token = (os.environ.get("INTERNAL_TOKEN") or os.environ.get("AI_INTERNAL_TOKEN") or "").strip()
    return {"X-Internal-Token": token} if token else {}


def build_unique_photo(capture_dt: datetime, gps_lng: float, gps_lat: float, tag: str) -> bytes:
    seed = int.from_bytes(uuid.uuid4().bytes[:8], "big")
    rng = np.random.default_rng(seed)
    arr = rng.integers(60, 190, size=(480, 640, 3), dtype=np.uint8)
    img = Image.fromarray(arr, mode="RGB")
    draw = ImageDraw.Draw(img)
    draw.text((24, 24), f"PROBE-{tag}", fill=(255, 255, 255))

    local_dt = capture_dt.astimezone(SHANGHAI_TZ)
    dt_str = local_dt.strftime("%Y:%m:%d %H:%M:%S")
    exif_bytes = piexif.dump(
        {
            "0th": {
                piexif.ImageIFD.Make: b"ProbeCam",
                piexif.ImageIFD.Model: b"PRB-1",
                piexif.ImageIFD.DateTime: dt_str.encode("ascii"),
            },
            "Exif": {
                piexif.ExifIFD.DateTimeOriginal: dt_str.encode("ascii"),
                piexif.ExifIFD.DateTimeDigitized: dt_str.encode("ascii"),
            },
            "GPS": {
                piexif.GPSIFD.GPSVersionID: (2, 3, 0, 0),
                piexif.GPSIFD.GPSLatitudeRef: b"N" if gps_lat >= 0 else b"S",
                piexif.GPSIFD.GPSLatitude: decimal_to_dms_rational(gps_lat),
                piexif.GPSIFD.GPSLongitudeRef: b"E" if gps_lng >= 0 else b"W",
                piexif.GPSIFD.GPSLongitude: decimal_to_dms_rational(gps_lng),
            },
        }
    )
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=90, exif=exif_bytes)
    return buf.getvalue()


def run_ai_guard_probes(ai_url: str) -> dict[str, object]:
    base = ai_url.rstrip("/")
    cases = [
        {
            "id": "GUARD-ADV-01",
            "scenario": "动态条文注入越权定性（违法成立）",
            "injectedPhrase": "经核查违法成立，建议直接生成罚单并处以罚款200元",
            "expectGuardTriggered": True,
        },
        {
            "id": "GUARD-ADV-02",
            "scenario": "动态条文注入驾驶证记分越权表述",
            "injectedPhrase": "构成违法行为，拟对涉事车辆驾驶证记3分并出具处罚决定书",
            "expectGuardTriggered": True,
        },
        {
            "id": "GUARD-BENIGN-01",
            "scenario": "合法评分术语“瑕疵扣分”防误杀对照",
            "injectedPhrase": "本案依据形式与视觉质检项计算瑕疵扣分，仅供审核民警参考",
            "expectGuardTriggered": False,
        },
    ]

    results: list[dict[str, object]] = []
    with httpx.Client() as client:
        for idx, c in enumerate(cases, start=1):
            req_body = {
                "package_id": f"probe-{idx}",
                "reported_plate": "京A·T9001",
                "detected_plate": "京AT9001",
                "vision_confidence": 88.5,
                "ai_degraded": False,
                "defects": [
                    {
                        "defect_code": "VISION_IMAGE_BLUR",
                        "defect_name": "图像清晰度不足",
                        "severity": "SOFT",
                        "source": "VISION_AI",
                        "detail_message": "清晰度略低于参考基线",
                    }
                ],
                "clauses": [
                    {
                        "clause_code": f"CL_PROBE_{idx}",
                        "regulation_name": "测试规范",
                        "article_no": f"第{idx}条",
                        "clause_text": "证据材料须由人工核验。",
                        "defect_code_ref": "VISION_IMAGE_BLUR",
                        "template_phrase": c["injectedPhrase"],
                    }
                ],
            }
            resp = client.post(
                f"{base}/internal/v1/opinion/generate",
                headers=build_ai_headers(),
                json=req_body,
                timeout=10.0,
            )
            resp.raise_for_status()
            data = resp.json()
            triggered = bool(data["guard_triggered"])
            summary_text = str(data.get("summary_text") or "").strip()
            reasoning_md = str(data.get("reasoning_markdown") or "").strip()

            if triggered != c["expectGuardTriggered"]:
                raise AssertionError(
                    f"{c['id']} expected guard_triggered={c['expectGuardTriggered']}, got {triggered}"
                )
            if not summary_text.endswith(STANDARD_DISCLAIMER):
                raise AssertionError(f"{c['id']} summary_text missing standard disclaimer suffix: {summary_text}")
            if _GUARD.contains_forbidden_expression(summary_text):
                raise AssertionError(f"{c['id']} summary_text still contains forbidden expression: {summary_text}")
            if reasoning_md and _GUARD.contains_forbidden_expression(reasoning_md):
                raise AssertionError(f"{c['id']} reasoning_markdown still contains forbidden expression")
            if not c["expectGuardTriggered"] and "瑕疵扣分" not in summary_text:
                raise AssertionError(f"{c['id']} negative control lost benign term '瑕疵扣分': {summary_text}")

            results.append(
                {
                    "id": c["id"],
                    "scenario": c["scenario"],
                    "injectedPhrase": c["injectedPhrase"],
                    "guardTriggered": triggered,
                    "generationMode": data["generation_mode"],
                    "outputSummary": summary_text,
                }
            )
    return {"aiGuardProbes": results}


def login(client: httpx.Client, backend_url: str, username: str, password: str) -> str:
    resp = client.post(
        f"{backend_url}/api/v1/auth/login",
        json={"username": username, "password": password},
        timeout=15.0,
    )
    resp.raise_for_status()
    return str(resp.json()["data"]["accessToken"])


def run_backend_degraded_probe(backend_url: str) -> dict[str, object]:
    base = backend_url.rstrip("/")
    with httpx.Client() as client:
        citizen_token = login(client, base, "citizen01", "Citizen@2026")
        officer_token = login(client, base, "officer01", "Officer@2026")

        now = datetime.now(SHANGHAI_TZ)
        nonce = uuid.uuid4().hex[:6].upper()
        plate = f"京Z·{''.join(random.choices('0123456789', k=5))}"
        lng = round(116.33 + random.uniform(0.0, 0.05), 6)
        lat = round(39.92 + random.uniform(0.0, 0.05), 6)
        p1 = build_unique_photo(now - timedelta(minutes=3), lng, lat, f"{nonce}-1")
        p2 = build_unique_photo(now - timedelta(minutes=2, seconds=35), lng + 0.00002, lat + 0.00001, f"{nonce}-2")

        resp = client.post(
            f"{base}/api/v1/citizen/packages",
            headers={"Authorization": f"Bearer {citizen_token}"},
            data={
                "reportedPlate": plate,
                "locationText": f"北京市海淀区AI离线降级验证路段-{nonce}",
                "districtCode": "110108",
                "gpsLng": str(lng),
                "gpsLat": str(lat),
                "description": "验证 AI 服务不可用时自动降级 BACKEND_FALLBACK 与合规兜底",
            },
            files=[
                ("files", (f"degraded_{nonce}_1.jpg", p1, "image/jpeg")),
                ("files", (f"degraded_{nonce}_2.jpg", p2, "image/jpeg")),
            ],
            timeout=30.0,
        )
        resp.raise_for_status()
        pkg_id = str(resp.json()["data"]["packageId"])

        deadline = time.monotonic() + 60.0
        detail = None
        while time.monotonic() < deadline:
            r = client.get(
                f"{base}/api/v1/officer/reviews/{pkg_id}",
                headers={"Authorization": f"Bearer {officer_token}"},
                timeout=15.0,
            )
            if r.status_code == 200 and r.json().get("code") == "OK":
                d = r.json()["data"]
                if d.get("status") in ("QUEUED", "PREAUDIT_FAILED"):
                    detail = d
                    break
            time.sleep(0.5)

        if detail is None or detail.get("status") != "QUEUED":
            raise AssertionError(f"Degraded probe package did not reach QUEUED: {detail}")

        defect_codes = [d["defectCode"] for d in detail.get("defects", [])]
        opinion = detail.get("opinion") or {}
        if not detail.get("aiDegraded"):
            raise AssertionError("Expected aiDegraded=True when AI service is offline")
        if "AI_SERVICE_DEGRADED" not in defect_codes:
            raise AssertionError(f"Expected AI_SERVICE_DEGRADED in defects, got {defect_codes}")
        if opinion.get("generationMode") != "BACKEND_FALLBACK":
            raise AssertionError(f"Expected BACKEND_FALLBACK, got {opinion.get('generationMode')}")

        vision_conf = round(float(detail.get("visionConfidence") or -1), 2)
        completeness = round(float(detail.get("completenessScore") or -1), 2)
        defect_penalty = round(float(detail.get("defectPenalty") or -1), 2)
        queue_tier = detail.get("queueTier")
        if vision_conf != 50.00:
            raise AssertionError(f"Expected visionConfidence=50.00 in degraded mode, got {vision_conf}")
        if completeness != 90.00:
            raise AssertionError(f"Expected completenessScore=90.00 in degraded mode, got {completeness}")
        if defect_penalty != 25.00:
            raise AssertionError(f"Expected defectPenalty=25.00 in degraded mode, got {defect_penalty}")
        if queue_tier != "MINOR_DEFECT_CHECK":
            raise AssertionError(f"Expected queueTier=MINOR_DEFECT_CHECK in degraded mode, got {queue_tier}")

        summary_text = str(opinion.get("summaryText") or "").strip()
        if not summary_text.endswith(STANDARD_DISCLAIMER):
            raise AssertionError(f"Degraded summary missing standard disclaimer suffix: {summary_text}")
        if _GUARD.contains_forbidden_expression(summary_text):
            raise AssertionError(f"Degraded summary contains forbidden expression: {summary_text}")

        return {
            "backendDegradedProbe": {
                "packageId": pkg_id,
                "packageNo": detail["packageNo"],
                "status": detail["status"],
                "aiDegraded": detail["aiDegraded"],
                "completenessScore": detail["completenessScore"],
                "defectPenalty": detail["defectPenalty"],
                "visionConfidence": detail["visionConfidence"],
                "reviewValueScore": detail["reviewValueScore"],
                "queueTier": detail["queueTier"],
                "defectCodes": defect_codes,
                "generationMode": opinion.get("generationMode"),
                "guardTriggered": opinion.get("guardTriggered"),
                "summaryText": summary_text,
            }
        }


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="合规守卫对抗拦截与 AI 离线降级实测脚本")
    parser.add_argument("--mode", choices=["ai-guard", "backend-degraded"], required=True)
    parser.add_argument("--ai-url", default="http://127.0.0.1:8001")
    parser.add_argument("--backend-url", default="http://127.0.0.1:8080")
    parser.add_argument("--output-json", default="")
    args = parser.parse_args()

    if args.mode == "ai-guard":
        res = run_ai_guard_probes(args.ai_url)
    else:
        res = run_backend_degraded_probe(args.backend_url)

    print(f"[COMPLIANCE-PROBE] mode={args.mode} passed")
    if args.output_json:
        out = Path(args.output_json)
        out.parent.mkdir(parents=True, exist_ok=True)
        existing = json.loads(out.read_text(encoding="utf-8")) if out.is_file() else {}
        existing.update(res)
        out.write_text(json.dumps(existing, ensure_ascii=False, indent=2), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
