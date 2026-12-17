#!/usr/bin/env python3
from __future__ import annotations

import argparse
import importlib.util
import io
import json
import random
import statistics
import sys
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx
import numpy as np
import piexif
from PIL import Image, ImageDraw

REPO_ROOT = Path(__file__).resolve().parents[2]
SHANGHAI_TZ = timezone(timedelta(hours=8))
ISOLATED_DISTRICT_CODE = "999999"


def _load_exif_utils():
    utils_path = REPO_ROOT / "scripts" / "demo" / "exif_utils.py"
    spec = importlib.util.spec_from_file_location("zhengshen_exif_utils", utils_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load exif utils module from {utils_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


decimal_to_dms_rational = _load_exif_utils().decimal_to_dms_rational


def configure_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def build_unique_jpeg_bytes(
    capture_dt: datetime,
    gps_lng: float,
    gps_lat: float,
    nonce: str,
    rng_seed: int | None = None,
) -> bytes:
    seed = rng_seed if rng_seed is not None else int.from_bytes(uuid.uuid4().bytes[:8], "big")
    rng = np.random.default_rng(seed)
    arr = rng.integers(55, 195, size=(480, 640, 3), dtype=np.uint8)
    img = Image.fromarray(arr, mode="RGB")
    draw = ImageDraw.Draw(img)
    draw.rectangle([160, 140, 480, 340], fill=(72, 86, 108), outline=(220, 220, 220), width=3)
    draw.rectangle([220, 220, 420, 285], fill=(24, 90, 200), outline=(255, 255, 255), width=2)
    draw.text((20, 20), f"PERF-{nonce}", fill=(255, 255, 255))

    local_dt = capture_dt.astimezone(SHANGHAI_TZ)
    dt_str = local_dt.strftime("%Y:%m:%d %H:%M:%S")
    exif_bytes = piexif.dump(
        {
            "0th": {
                piexif.ImageIFD.Make: b"PerfTestCam",
                piexif.ImageIFD.Model: b"PT-2026",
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


def login_with_profile(client: httpx.Client, base_url: str, username: str, password: str) -> tuple[str, str]:
    resp = client.post(
        f"{base_url}/api/v1/auth/login",
        json={"username": username, "password": password},
        timeout=15.0,
    )
    resp.raise_for_status()
    body = resp.json()
    if body.get("code") != "OK":
        raise RuntimeError(f"Login failed for {username}: {body}")
    data = body["data"]
    return str(data["accessToken"]), str(data["user"]["id"])


def ensure_test_officers(
    client: httpx.Client,
    base_url: str,
    admin_token: str,
    count: int = 20,
    password: str = "Officer@2026",
) -> list[dict[str, str]]:
    headers = {"Authorization": f"Bearer {admin_token}"}
    officers: list[dict[str, str]] = []
    for idx in range(1, count + 1):
        username = f"officer_perf_{idx:02d}"
        badge_no = f"JC{20000 + idx}"
        real_name = f"压测民警{idx:02d}"
        resp = client.post(
            f"{base_url}/api/v1/admin/users",
            headers=headers,
            json={
                "username": username,
                "password": password,
                "realName": real_name,
                "badgeNo": badge_no,
                "phone": f"1380020{idx:04d}",
                "role": "ROLE_OFFICER",
            },
            timeout=15.0,
        )
        if resp.status_code not in (200, 400, 409):
            resp.raise_for_status()
        token, user_id = login_with_profile(client, base_url, username, password)
        officers.append({"username": username, "userId": user_id, "badgeNo": badge_no, "token": token})
    return officers


def create_unique_queued_package(
    client: httpx.Client,
    base_url: str,
    citizen_token: str,
    officer_token: str,
    seed: int | None = None,
) -> tuple[str, str, str]:
    py_rng = random.Random(seed) if seed is not None else random.SystemRandom()
    now = datetime.now(SHANGHAI_TZ)
    nonce = (
        "".join(py_rng.choices("0123456789ABCDEF", k=8))
        if seed is not None
        else uuid.uuid4().hex[:8].upper()
    )
    digits = "".join(py_rng.choices("0123456789ABCDEFGHJKLMNPQRSTUVWXYZ", k=5))
    plate = f"京P·{digits}"
    base_lng = round(116.25 + py_rng.uniform(0.0, 0.25), 6)
    base_lat = round(39.85 + py_rng.uniform(0.0, 0.15), 6)

    img1_seed = py_rng.getrandbits(64) if seed is not None else None
    img2_seed = py_rng.getrandbits(64) if seed is not None else None
    img1 = build_unique_jpeg_bytes(now - timedelta(minutes=3), base_lng, base_lat, f"{nonce}-1", rng_seed=img1_seed)
    img2 = build_unique_jpeg_bytes(
        now - timedelta(minutes=2, seconds=35),
        base_lng + 0.00002,
        base_lat + 0.00001,
        f"{nonce}-2",
        rng_seed=img2_seed,
    )

    resp = client.post(
        f"{base_url}/api/v1/citizen/packages",
        headers={"Authorization": f"Bearer {citizen_token}"},
        data={
            "reportedPlate": plate,
            "locationText": f"北京市压测隔离虚拟路段-{nonce}",
            "districtCode": ISOLATED_DISTRICT_CODE,
            "gpsLng": str(base_lng),
            "gpsLat": str(base_lat),
            "description": f"并发抢单动态独立哈希建单 {nonce}",
        },
        files=[
            ("files", (f"perf_{nonce}_1.jpg", img1, "image/jpeg")),
            ("files", (f"perf_{nonce}_2.jpg", img2, "image/jpeg")),
        ],
        timeout=30.0,
    )
    resp.raise_for_status()
    payload = resp.json()
    if payload.get("code") != "OK":
        raise RuntimeError(f"Package upload failed: {payload}")
    data = payload["data"]
    if data.get("status") == "DUPLICATE_BLOCKED":
        raise RuntimeError(f"Unexpected DUPLICATE_BLOCKED for dynamic unique package: {data}")

    pkg_id = str(data["packageId"])
    pkg_no = str(data["packageNo"])

    deadline = time.monotonic() + 60.0
    while time.monotonic() < deadline:
        r = client.get(
            f"{base_url}/api/v1/officer/reviews/{pkg_id}",
            headers={"Authorization": f"Bearer {officer_token}"},
            timeout=15.0,
        )
        if r.status_code == 200:
            body = r.json()
            if body.get("code") == "OK":
                st = body["data"].get("status")
                if st == "QUEUED":
                    return pkg_id, pkg_no, plate
                if st == "PREAUDIT_FAILED":
                    raise RuntimeError(f"Package {pkg_id} entered PREAUDIT_FAILED")
        time.sleep(0.4)
    raise TimeoutError(f"Package {pkg_id} did not reach QUEUED within 60s")


def percentile(sorted_values: list[float], p: float) -> float:
    if not sorted_values:
        return 0.0
    if len(sorted_values) == 1:
        return sorted_values[0]
    k = (len(sorted_values) - 1) * (p / 100.0)
    f = int(k)
    c = min(f + 1, len(sorted_values) - 1)
    if f == c:
        return sorted_values[f]
    return sorted_values[f] + (sorted_values[c] - sorted_values[f]) * (k - f)


def run_concurrency_test(
    base_url: str,
    concurrency: int = 20,
    seed: int | None = None,
) -> dict[str, object]:
    if concurrency < 1:
        raise ValueError("concurrency must be >= 1")
    with httpx.Client() as setup_client:
        admin_token, _ = login_with_profile(setup_client, base_url, "admin01", "Admin@2026")
        citizen_token, _ = login_with_profile(setup_client, base_url, "citizen01", "Citizen@2026")
        officers = ensure_test_officers(setup_client, base_url, admin_token, count=concurrency)
        pkg_id, pkg_no, plate = create_unique_queued_package(
            setup_client, base_url, citizen_token, officers[0]["token"], seed=seed
        )

    barrier = threading.Barrier(concurrency)

    def attempt_claim(officer: dict[str, str]) -> dict[str, object]:
        passed_barrier = False
        try:
            with httpx.Client() as c:
                barrier.wait(timeout=15.0)
                passed_barrier = True
                t0 = time.perf_counter()
                resp = c.post(
                    f"{base_url}/api/v1/officer/queue/{pkg_id}/claim",
                    headers={"Authorization": f"Bearer {officer['token']}"},
                    timeout=15.0,
                )
                elapsed_ms = (time.perf_counter() - t0) * 1000.0
                try:
                    body = resp.json()
                except Exception:
                    body = {"raw": resp.text}
                return {
                    "username": officer["username"],
                    "userId": officer["userId"],
                    "badgeNo": officer["badgeNo"],
                    "httpStatus": resp.status_code,
                    "apiCode": body.get("code"),
                    "elapsedMs": round(elapsed_ms, 2),
                }
        except threading.BrokenBarrierError as exc:
            return {
                "username": officer["username"],
                "userId": officer["userId"],
                "badgeNo": officer["badgeNo"],
                "httpStatus": 0,
                "apiCode": "BROKEN_BARRIER",
                "error": str(exc),
                "elapsedMs": 0.0,
            }
        except Exception as exc:
            if not passed_barrier:
                barrier.abort()
            return {
                "username": officer["username"],
                "userId": officer["userId"],
                "badgeNo": officer["badgeNo"],
                "httpStatus": 0,
                "apiCode": "CLIENT_EXCEPTION",
                "error": str(exc),
                "elapsedMs": 0.0,
            }

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        outcomes = list(pool.map(attempt_claim, officers))

    success_items = [o for o in outcomes if o["httpStatus"] == 200 and o["apiCode"] == "OK"]
    conflict_items = [o for o in outcomes if o["httpStatus"] == 409 and o["apiCode"] == "STATE_CONFLICT"]
    other_items = [o for o in outcomes if o not in success_items and o not in conflict_items]

    latencies = sorted(float(o["elapsedMs"]) for o in outcomes if int(o["httpStatus"]) > 0)
    if not latencies:
        latencies = [0.0]

    badge_range = f"{officers[0]['badgeNo']} ~ {officers[-1]['badgeNo']}"
    metrics: dict[str, object] = {
        "concurrency": concurrency,
        "seed": seed,
        "districtCode": ISOLATED_DISTRICT_CODE,
        "badgeRange": badge_range,
        "packageId": pkg_id,
        "packageNo": pkg_no,
        "plate": plate,
        "successCount": len(success_items),
        "conflictCount": len(conflict_items),
        "unexpectedCount": len(other_items),
        "winnerUserId": success_items[0]["userId"] if success_items else None,
        "winnerBadgeNo": success_items[0]["badgeNo"] if success_items else None,
        "winnerUsername": success_items[0]["username"] if success_items else None,
        "latencyMs": {
            "min": round(min(latencies), 2),
            "mean": round(statistics.mean(latencies), 2),
            "p50": round(percentile(latencies, 50.0), 2),
            "p95": round(percentile(latencies, 95.0), 2),
            "max": round(max(latencies), 2),
        },
        "unexpectedDetails": other_items,
    }

    if len(success_items) != 1 or len(conflict_items) != concurrency - 1 or len(other_items) != 0:
        raise AssertionError(
            f"Concurrency assertion failed: expected 1 OK + {concurrency - 1} STATE_CONFLICT, "
            f"got {len(success_items)} OK, {len(conflict_items)} STATE_CONFLICT, {len(other_items)} other: {other_items}"
        )

    winner = success_items[0]
    winner_officer = next(o for o in officers if o["userId"] == winner["userId"])
    with httpx.Client() as verify_client:
        verify_resp = verify_client.get(
            f"{base_url}/api/v1/officer/reviews/{pkg_id}",
            headers={"Authorization": f"Bearer {winner_officer['token']}"},
            timeout=15.0,
        )
        verify_resp.raise_for_status()
        verify_body = verify_resp.json()
        if verify_body.get("code") != "OK" or not verify_body.get("data"):
            raise AssertionError(f"Failed to read back claimed package {pkg_id}: {verify_body}")
        detail = verify_body["data"]
        actual_status = detail.get("status")
        actual_assigned = str(detail.get("assignedOfficerId")) if detail.get("assignedOfficerId") is not None else None
        claim_logs = [log for log in (detail.get("signoffLogs") or []) if log.get("action") == "CLAIM"]
        if actual_status != "REVIEWING":
            raise AssertionError(f"Expected status=REVIEWING after claim, got {actual_status}")
        if actual_assigned != str(winner["userId"]):
            raise AssertionError(
                f"Expected assignedOfficerId={winner['userId']}, got {actual_assigned}"
            )
        if len(claim_logs) != 1:
            raise AssertionError(f"Expected exactly 1 CLAIM audit log, got {len(claim_logs)}: {claim_logs}")
        metrics["verifiedStatus"] = actual_status
        metrics["verifiedAssignedOfficerId"] = actual_assigned
        metrics["claimLogCount"] = len(claim_logs)

    return metrics


def main() -> int:
    configure_utf8_stdio()
    parser = argparse.ArgumentParser(description="并发民警抢单原子性与延迟压测")
    parser.add_argument("--backend-url", default="http://127.0.0.1:8080")
    parser.add_argument("--concurrency", type=int, default=20)
    parser.add_argument("--seed", type=int, default=None)
    parser.add_argument("--output-json", default="")
    args = parser.parse_args()

    metrics = run_concurrency_test(args.backend_url.rstrip("/"), args.concurrency, seed=args.seed)
    print(
        f"[PERF] Concurrency={metrics['concurrency']} | package={metrics['packageNo']} ({metrics['plate']}) | "
        f"OK={metrics['successCount']} | 409 STATE_CONFLICT={metrics['conflictCount']} | "
        f"winner={metrics['winnerBadgeNo']} | claimLogs={metrics['claimLogCount']} | latency(ms)={metrics['latencyMs']}"
    )
    if args.output_json:
        out = Path(args.output_json)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
