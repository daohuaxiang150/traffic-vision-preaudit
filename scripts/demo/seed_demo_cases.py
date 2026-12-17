#!/usr/bin/env python3
from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

import httpx

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DATASET_DIR = REPO_ROOT / "scripts" / "demo" / ".cache" / "dataset"


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def login(client: httpx.Client, base_url: str, username: str, password: str) -> str:
    resp = client.post(
        f"{base_url}/api/v1/auth/login",
        json={"username": username, "password": password},
        timeout=15.0,
    )
    resp.raise_for_status()
    payload = resp.json()
    if payload.get("code") != "OK":
        raise RuntimeError(f"Login failed for {username}: {payload}")
    return str(payload["data"]["accessToken"])


MIME_BY_EXT: dict[str, str] = {
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
    ".png": "image/png",
    ".webp": "image/webp",
    ".mp4": "video/mp4",
    ".mov": "video/quicktime",
}


def resolve_mime_type(path: Path) -> str:
    return MIME_BY_EXT.get(path.suffix.lower(), "application/octet-stream")


def upload_package(
    client: httpx.Client,
    base_url: str,
    token: str,
    files_paths: list[Path],
    reported_plate: str,
    location_text: str,
    district_code: str,
    gps_lng: float | None,
    gps_lat: float | None,
    description: str,
) -> dict:
    multipart_files = []
    opened = []
    try:
        for p in files_paths:
            mime = resolve_mime_type(p)
            fh = p.open("rb")
            opened.append(fh)
            multipart_files.append(("files", (p.name, fh, mime)))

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
            f"{base_url}/api/v1/citizen/packages",
            headers={"Authorization": f"Bearer {token}"},
            data=data,
            files=multipart_files,
            timeout=30.0,
        )
        resp.raise_for_status()
        return resp.json()
    finally:
        for fh in opened:
            fh.close()


def poll_until_queued(
    client: httpx.Client,
    base_url: str,
    officer_token: str,
    package_id: str,
    timeout_sec: float = 120.0,
) -> dict:
    deadline = time.monotonic() + timeout_sec
    last_data: dict = {}
    while time.monotonic() < deadline:
        resp = client.get(
            f"{base_url}/api/v1/officer/reviews/{package_id}",
            headers={"Authorization": f"Bearer {officer_token}"},
            timeout=15.0,
        )
        if resp.status_code == 200:
            body = resp.json()
            if body.get("code") == "OK":
                last_data = body["data"]
                status = last_data.get("status")
                if status in ("QUEUED", "PREAUDIT_FAILED", "DUPLICATE_BLOCKED"):
                    return last_data
        time.sleep(0.5)
    raise TimeoutError(f"Package {package_id} did not reach QUEUED within {timeout_sec}s: {last_data.get('status')}")


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="向运行中的后端灌入 6 类合成演示案例（仅用于人工演示，严禁在 Playwright 前调用）")
    parser.add_argument("--backend-url", default="http://127.0.0.1:8080")
    parser.add_argument("--dataset-dir", default=str(DEFAULT_DATASET_DIR))
    parser.add_argument("--include-control-video", action="store_true")
    parser.add_argument("--output-json", default="")
    args = parser.parse_args()

    dataset_dir = Path(args.dataset_dir).resolve()
    manifest_path = dataset_dir / "manifest.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(f"未找到合成数据集清单 {manifest_path}，请先运行 scripts/demo/generate_demo_dataset.py")

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    base_url = args.backend_url.rstrip("/")

    results: list[dict] = []
    with httpx.Client() as client:
        citizen_token = login(client, base_url, "citizen01", "Citizen@2026")
        officer_token = login(client, base_url, "officer01", "Officer@2026")

        order = [
            "CASE-01-COMPLIANT",
            "CASE-02-INTERVAL-SHORT",
            "CASE-03-VIDEO-SHORT",
            "CASE-04-BLUR-AND-OVEREXPOSED",
            "CASE-05-GPS-DRIFT-AND-RESHOOT",
            "CASE-06-DUPLICATE",
        ]
        for case_name in order:
            spec = manifest["cases"][case_name]
            files = [Path(f) for f in spec["files"]]
            submit_resp = upload_package(
                client,
                base_url,
                citizen_token,
                files,
                spec["reportedPlate"],
                spec["locationText"],
                spec["districtCode"],
                spec.get("gpsLng"),
                spec.get("gpsLat"),
                spec.get("description", ""),
            )
            submit_data = submit_resp["data"]
            pkg_id = str(submit_data["packageId"])
            status = submit_data["status"]

            if status == "DUPLICATE_BLOCKED":
                entry = {
                    "caseName": case_name,
                    "packageId": pkg_id,
                    "packageNo": submit_data["packageNo"],
                    "status": status,
                    "duplicateOfId": submit_data.get("duplicateOfId"),
                    "statusRemark": submit_data.get("statusRemark"),
                    "queueTier": None,
                    "reviewValueScore": None,
                    "defects": [],
                }
            else:
                detail = poll_until_queued(client, base_url, officer_token, pkg_id)
                entry = {
                    "caseName": case_name,
                    "packageId": pkg_id,
                    "packageNo": detail["packageNo"],
                    "status": detail["status"],
                    "queueTier": detail.get("queueTier"),
                    "completenessScore": detail.get("completenessScore"),
                    "defectPenalty": detail.get("defectPenalty"),
                    "visionConfidence": detail.get("visionConfidence"),
                    "hotspotScore": detail.get("hotspotScore"),
                    "reviewValueScore": detail.get("reviewValueScore"),
                    "detectedPlate": detail.get("detectedPlate"),
                    "defects": [d["defectCode"] for d in detail.get("defects", [])],
                }
            results.append(entry)
            print(
                f"[SEED] {case_name}: status={entry['status']} tier={entry.get('queueTier')} "
                f"score={entry.get('reviewValueScore')} defects={entry['defects']}"
            )

        if args.include_control_video:
            spec = manifest["cases"]["CASE-03-VIDEO-SHORT"]
            ctrl_video = Path(spec["controlVideo"])
            submit_resp = upload_package(
                client,
                base_url,
                citizen_token,
                [ctrl_video],
                spec["controlPlate"],
                spec["locationText"],
                spec["districtCode"],
                spec.get("gpsLng"),
                spec.get("gpsLat"),
                "15秒合规对照短视频证据包",
            )
            pkg_id = str(submit_resp["data"]["packageId"])
            detail = poll_until_queued(client, base_url, officer_token, pkg_id)
            ctrl_entry = {
                "caseName": "CASE-03-VIDEO-COMPLIANT-15S",
                "packageId": pkg_id,
                "packageNo": detail["packageNo"],
                "status": detail["status"],
                "queueTier": detail.get("queueTier"),
                "reviewValueScore": detail.get("reviewValueScore"),
                "defects": [d["defectCode"] for d in detail.get("defects", [])],
            }
            results.append(ctrl_entry)
            print(
                f"[SEED] CASE-03-VIDEO-COMPLIANT-15S: status={ctrl_entry['status']} "
                f"tier={ctrl_entry['queueTier']} score={ctrl_entry['reviewValueScore']} defects={ctrl_entry['defects']}"
            )

    if args.output_json:
        out_path = Path(args.output_json)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")

    return 0


if __name__ == "__main__":
    sys.exit(main())
