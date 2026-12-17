#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$REPO_ROOT"

SYNC_THESIS_METRICS=false
DOWN_CONTAINERS=false
for arg in "$@"; do
  case "$arg" in
    --sync-thesis-metrics)
      SYNC_THESIS_METRICS=true
      ;;
    --down)
      DOWN_CONTAINERS=true
      ;;
    *)
      echo "[ERROR] Unknown argument: $arg (supported: --sync-thesis-metrics, --down)" >&2
      exit 1
      ;;
  esac
done

load_dotenv_if_present() {
  local env_file="$REPO_ROOT/.env"
  if [ ! -f "$env_file" ]; then
    return 0
  fi
  local raw_line line env_key env_val
  while IFS= read -r raw_line || [ -n "$raw_line" ]; do
    line="${raw_line%$'\r'}"
    if [[ -z "${line// }" ]] || [[ "$line" == [[:space:]]\#* ]] || [[ "$line" == \#* ]]; then
      continue
    fi
    if [[ "$line" =~ ^[[:space:]]*([A-Za-z_][A-Za-z0-9_]*)=(.*)$ ]]; then
      env_key="${BASH_REMATCH[1]}"
      env_val="${BASH_REMATCH[2]}"
      if [[ "$env_val" =~ ^\"(.*)\"$ ]]; then
        env_val="${BASH_REMATCH[1]}"
      elif [[ "$env_val" =~ ^\'(.*)\'$ ]]; then
        env_val="${BASH_REMATCH[1]}"
      fi
      if [ -z "${!env_key+x}" ]; then
        export "$env_key=$env_val"
      fi
    fi
  done < "$env_file"
}

load_dotenv_if_present

OUTPUT_DIR="$REPO_ROOT/scripts/demo/output"
PROBE_DIR="$REPO_ROOT/test-results"
E2E_UPLOAD_DIR="$REPO_ROOT/scripts/demo/.cache/e2e-uploads"
SCREENSHOT_DIR="$REPO_ROOT/docs/delivery/screenshots"
mkdir -p "$OUTPUT_DIR" "$PROBE_DIR" "$SCREENSHOT_DIR"

COMPOSE_ARGS=(-f docker-compose.yml -f scripts/demo/docker-compose.e2e.yml)
CONTAINERS_STARTED=false
AI_PID=""
BACKEND_PID=""
FRONTEND_PID=""

kill_tree() {
  local pid="$1"
  if [ -z "$pid" ]; then
    return 0
  fi
  if kill -0 "$pid" 2>/dev/null; then
    local children
    children="$(pgrep -P "$pid" 2>/dev/null || true)"
    for child in $children; do
      kill_tree "$child"
    done
    kill -TERM "$pid" 2>/dev/null || true
    sleep 1
    kill -KILL "$pid" 2>/dev/null || true
  fi
}

cleanup() {
  local exit_code=$?
  echo "[CLEANUP] Stopping background services (AI/Backend/Frontend)..."
  kill_tree "$FRONTEND_PID"
  kill_tree "$BACKEND_PID"
  kill_tree "$AI_PID"
  wait "$FRONTEND_PID" 2>/dev/null || true
  wait "$BACKEND_PID" 2>/dev/null || true
  wait "$AI_PID" 2>/dev/null || true
  if [ "$DOWN_CONTAINERS" = "true" ] && [ "$CONTAINERS_STARTED" = "true" ]; then
    echo "[CLEANUP] Stopping docker compose containers (--down)..."
    docker compose "${COMPOSE_ARGS[@]}" down >/dev/null 2>&1 || true
  fi
  exit "$exit_code"
}
trap cleanup EXIT INT TERM

for bin in ffprobe ffmpeg docker uv pnpm java python3; do
  if ! command -v "$bin" >/dev/null 2>&1; then
    echo "[ERROR] Missing required executable: $bin" >&2
    exit 1
  fi
done

check_ports_free() {
  python3 - "$@" <<'PY'
import socket, sys
busy = []
for raw in sys.argv[1:]:
    port = int(raw)
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.settimeout(0.5)
        if s.connect_ex(("127.0.0.1", port)) == 0:
            busy.append(port)
if busy:
    print(f"[ERROR] Local port(s) already in use: {busy}. Stop conflicting processes before running run-e2e-stack.sh.", file=sys.stderr)
    sys.exit(1)
PY
}

check_ports_free 8001 8080 5173

CACHE_DIR="${AI_MODEL_CACHE_DIR:-$REPO_ROOT/ai-service/.model_cache}"
if [[ "$CACHE_DIR" != /* ]]; then
  CACHE_DIR="$REPO_ROOT/$CACHE_DIR"
fi
export AI_MODEL_CACHE_DIR="$CACHE_DIR"
export DETECTOR_ENGINE="${DETECTOR_ENGINE:-yolox}"
export OCR_ENGINE="${OCR_ENGINE:-rapidocr}"

echo "[PRECHECK] ffprobe: $(ffprobe -version | head -n 1)"
echo "[PRECHECK] AI_MODEL_CACHE_DIR: $AI_MODEL_CACHE_DIR"
YOLOX_VARIANT="${YOLOX_MODEL_VARIANT:-yolox_tiny}"
if [ "$DETECTOR_ENGINE" = "yolox" ]; then
  if [ -n "${YOLOX_MODEL_PATH:-}" ]; then
    RESOLVED_YOLOX_PATH="$YOLOX_MODEL_PATH"
    if [[ "$RESOLVED_YOLOX_PATH" != /* ]]; then
      RESOLVED_YOLOX_PATH="$REPO_ROOT/$RESOLVED_YOLOX_PATH"
    fi
    if [ ! -s "$RESOLVED_YOLOX_PATH" ]; then
      echo "[ERROR] Configured YOLOX_MODEL_PATH does not exist or is empty: $RESOLVED_YOLOX_PATH" >&2
      exit 1
    fi
  elif [ ! -s "$AI_MODEL_CACHE_DIR/${YOLOX_VARIANT}.onnx" ]; then
    echo "[ERROR] YOLOX ONNX model not found: $AI_MODEL_CACHE_DIR/${YOLOX_VARIANT}.onnx" >&2
    echo "        Run 'uv run --project ai-service python scripts/warmup-ai-models.py' or set DETECTOR_ENGINE=mock." >&2
    exit 1
  fi
fi
if [ "$OCR_ENGINE" = "rapidocr" ]; then
  for stage in det cls rec; do
    OCR_STAGE_FOUND="$(find "$AI_MODEL_CACHE_DIR" -type f -iname "*${stage}*.onnx" ! -iname '*yolox*' ! -iname 'plate_rec*' ! -iname 'plate_rectify*' -size +0c 2>/dev/null | head -n 1 || true)"
    if [ -z "$OCR_STAGE_FOUND" ]; then
      echo "[ERROR] Missing RapidOCR '${stage}' ONNX model in $AI_MODEL_CACHE_DIR (det/cls/rec are all required)." >&2
      echo "        Run 'uv run --project ai-service python scripts/warmup-ai-models.py' or set OCR_ENGINE=mock." >&2
      exit 1
    fi
  done
fi

echo "========================================================================"
echo "[WARNING] 即将清空本地演示数据库与 Valkey 数据卷（docker compose down -v）"
echo "          并重建空白 MySQL 8.4 + Valkey 9 环境以执行串行 E2E 与并发压测！"
echo "========================================================================"

docker compose "${COMPOSE_ARGS[@]}" down -v

rm -rf "$E2E_UPLOAD_DIR"
mkdir -p "$E2E_UPLOAD_DIR"
rm -f "$OUTPUT_DIR/backend.log" "$OUTPUT_DIR/ai.log" "$OUTPUT_DIR/frontend.log" \
      "$OUTPUT_DIR/concurrency-metrics.json" "$OUTPUT_DIR/compliance-probe.json" \
      "$OUTPUT_DIR/online-cases.json" "$OUTPUT_DIR/playwright-report.json" \
      "$OUTPUT_DIR/latest-metrics.json" "$OUTPUT_DIR/latest-metrics.md" \
      "$OUTPUT_DIR/latest-metrics.json.tmp" "$OUTPUT_DIR/latest-metrics.md.tmp" \
      "$OUTPUT_DIR/pytest-junit.xml" "$OUTPUT_DIR/vitest-report.json" \
      "$PROBE_DIR/compliance-probe.json"
rm -f "$SCREENSHOT_DIR"/*.png

echo "[DATASET] Generating fresh 6-class synthetic dataset and 300 DPI vision figures..."
uv run --with pillow --with piexif --with opencv-python-headless scripts/demo/generate_demo_dataset.py
uv run --with pillow --with opencv-python-headless --with matplotlib scripts/demo/generate_thesis_vision_figures.py

echo "[BUILD] Packaging backend Spring Boot jar..."
./backend/mvnw -f backend/pom.xml -DskipTests -B package -q

BACKEND_JAR="$(find "$REPO_ROOT/backend/target" -maxdepth 1 -type f -name '*.jar' ! -name '*.original' | head -n 1)"
if [ -z "$BACKEND_JAR" ]; then
  echo "[ERROR] Failed to locate built backend jar in backend/target" >&2
  exit 1
fi

echo "[BUILD] Building frontend production bundle for E2E preview..."
NODE_OPTIONS="${NODE_OPTIONS:---max-old-space-size=1024}" \
VITE_API_BASE_URL="http://127.0.0.1:8080/api/v1" \
VITE_USE_MOCK="false" \
pnpm --dir frontend build

docker compose "${COMPOSE_ARGS[@]}" up -d mysql valkey
CONTAINERS_STARTED=true

echo "[WAIT] Waiting up to 90s for MySQL and Valkey container healthchecks..."
wait_container_healthy() {
  local cname="$1"
  local elapsed=0
  while [ "$elapsed" -lt 90 ]; do
    local st
    st="$(docker inspect -f '{{.State.Health.Status}}' "$cname" 2>/dev/null || echo "starting")"
    if [ "$st" = "healthy" ]; then
      echo "[READY] Container $cname is healthy"
      return 0
    fi
    sleep 2
    elapsed=$((elapsed + 2))
  done
  echo "[ERROR] Container $cname failed to become healthy within 90s" >&2
  docker logs --tail 50 "$cname" >&2 || true
  return 1
}

wait_container_healthy "zhengshen-mysql"
wait_container_healthy "zhengshen-valkey"

echo "[START] Launching ai-service on :8001..."
if [ -x "$REPO_ROOT/ai-service/.venv/bin/uvicorn" ]; then
  MALLOC_ARENA_MAX=2 \
  OMP_NUM_THREADS=1 \
  OPENBLAS_NUM_THREADS=1 \
  MKL_NUM_THREADS=1 \
  ONNX_INTRA_OP_THREADS="${ONNX_INTRA_OP_THREADS:-1}" \
  MAX_CONCURRENT_VISION="${MAX_CONCURRENT_VISION:-1}" \
  "$REPO_ROOT/ai-service/.venv/bin/uvicorn" app.main:app --app-dir ai-service --host 127.0.0.1 --port 8001 \
    >"$OUTPUT_DIR/ai.log" 2>&1 &
else
  MALLOC_ARENA_MAX=2 \
  OMP_NUM_THREADS=1 \
  OPENBLAS_NUM_THREADS=1 \
  MKL_NUM_THREADS=1 \
  ONNX_INTRA_OP_THREADS="${ONNX_INTRA_OP_THREADS:-1}" \
  MAX_CONCURRENT_VISION="${MAX_CONCURRENT_VISION:-1}" \
  uv run --project ai-service uvicorn app.main:app --app-dir ai-service --host 127.0.0.1 --port 8001 \
    >"$OUTPUT_DIR/ai.log" 2>&1 &
fi
AI_PID=$!

echo "[START] Launching backend on :8080..."
MALLOC_ARENA_MAX=2 \
LOCAL_STORAGE_ROOT="$E2E_UPLOAD_DIR" \
STORAGE_TYPE="local" \
GEOCODER_MODE="mock" \
AI_SERVICE_URL="http://127.0.0.1:8001" \
AI_MAX_CONCURRENT_PIPELINES="${AI_MAX_CONCURRENT_PIPELINES:-1}" \
SERVER_PORT="8080" \
java -Xms64m -Xmx224m -XX:+UseSerialGC -XX:MaxMetaspaceSize=128m -Xss256k -jar "$BACKEND_JAR" >"$OUTPUT_DIR/backend.log" 2>&1 &
BACKEND_PID=$!

echo "[START] Launching frontend SPA server on :5173..."
python3 "$REPO_ROOT/scripts/demo/serve_spa.py" --dir "$REPO_ROOT/frontend/dist" --host 127.0.0.1 --port 5173 \
  >"$OUTPUT_DIR/frontend.log" 2>&1 &
FRONTEND_PID=$!

echo "[PROBE] Waiting up to 90s for AI (:8001), Backend (:8080), and Frontend (:5173)..."
uv run --project ai-service python - <<'PY'
import base64, json, os, sys, time
from pathlib import Path
import httpx

deadline = time.monotonic() + 90.0
ai_ok = False
backend_ok = False
frontend_ok = False

with httpx.Client(timeout=5.0) as client:
    while time.monotonic() < deadline:
        if not ai_ok:
            try:
                r = client.get("http://127.0.0.1:8001/internal/v1/health")
                if r.status_code == 200 and r.json().get("status") == "ok":
                    ai_ok = True
                    print("[READY] ai-service:", r.json())
            except Exception:
                pass
        if not backend_ok:
            try:
                lr = client.post(
                    "http://127.0.0.1:8080/api/v1/auth/login",
                    json={"username": "admin01", "password": "Admin@2026"},
                )
                if lr.status_code == 200 and lr.json().get("code") == "OK":
                    token = lr.json()["data"]["accessToken"]
                    hr = client.get(
                        "http://127.0.0.1:8080/api/v1/internal/orchestrator/health",
                        headers={"Authorization": f"Bearer {token}"},
                    )
                    if hr.status_code == 200:
                        hd = hr.json()["data"]
                        if hd.get("databaseStatus") == "UP" and hd.get("redisStatus") == "UP" and hd.get("aiServiceStatus") == "UP":
                            backend_ok = True
                            print("[READY] backend orchestrator health:", hd)
            except Exception:
                pass
        if not frontend_ok:
            try:
                r = client.get("http://127.0.0.1:5173/")
                if r.status_code == 200:
                    frontend_ok = True
                    print("[READY] frontend static server (serve_spa.py) on :5173")
            except Exception:
                pass
        if ai_ok and backend_ok and frontend_ok:
            break
        time.sleep(1.5)
    else:
        print(f"[ERROR] Health probe timed out: ai={ai_ok}, backend={backend_ok}, frontend={frontend_ok}", file=sys.stderr)
        sys.exit(1)

    manifest = json.loads(Path("scripts/demo/.cache/dataset/manifest.json").read_text(encoding="utf-8"))
    sample_fp = Path(manifest["cases"]["CASE-01-COMPLIANT"]["files"][0])
    b64 = base64.b64encode(sample_fp.read_bytes()).decode("ascii")
    internal_token = (os.environ.get("INTERNAL_TOKEN") or os.environ.get("AI_INTERNAL_TOKEN") or "").strip()
    ai_headers = {"X-Internal-Token": internal_token} if internal_token else {}
    wr = client.post(
        "http://127.0.0.1:8001/internal/v1/vision/inspect",
        headers=ai_headers,
        json={
            "package_id": "warmup-only",
            "reported_plate": "京A·T0001",
            "images": [{"media_id": "0", "media_type": "PHOTO", "keyframe_index": None, "image_base64": b64}],
        },
        timeout=30.0,
    )
    if wr.status_code != 200:
        print(f"[ERROR] ai-service warmup failed: status={wr.status_code} body={wr.text[:300]}", file=sys.stderr)
        sys.exit(1)
    print(f"[WARMUP] ai-service pre-warmed: status={wr.status_code}")
    sys.exit(0)
PY

echo "[E2E] Running 5 serial Playwright E2E specs (clean DB, no pre-seeding)..."
if [ -x "$REPO_ROOT/frontend/node_modules/.bin/playwright" ]; then
  (
    cd "$REPO_ROOT/frontend"
    PLAYWRIGHT_JSON_OUTPUT_NAME="$OUTPUT_DIR/playwright-report.json" \
    E2E_BASE_URL="http://127.0.0.1:5173" \
    E2E_BACKEND_URL="http://127.0.0.1:8080" \
    ./node_modules/.bin/playwright test --reporter=list,json
  )
else
  PLAYWRIGHT_JSON_OUTPUT_NAME="$OUTPUT_DIR/playwright-report.json" \
  E2E_BASE_URL="http://127.0.0.1:5173" \
  E2E_BACKEND_URL="http://127.0.0.1:8080" \
  pnpm --dir frontend exec playwright test --reporter=list,json
fi

kill_tree "$FRONTEND_PID"
wait "$FRONTEND_PID" 2>/dev/null || true
FRONTEND_PID=""

echo "[PERF] Running 20-concurrency officer claim test..."
uv run --project ai-service --with pillow --with piexif python tests/perf/queue_concurrency_test.py \
  --backend-url "http://127.0.0.1:8080" \
  --concurrency 20 \
  --output-json "$OUTPUT_DIR/concurrency-metrics.json"

echo "[COMPLIANCE] Running AI compliance guard adversarial & negative-control probes..."
uv run --project ai-service --with pillow --with piexif python tests/perf/compliance_degraded_probe.py \
  --mode ai-guard \
  --ai-url "http://127.0.0.1:8001" \
  --output-json "$PROBE_DIR/compliance-probe.json"

echo "[METRICS] Collecting online 6-case & video pipeline metrics..."
uv run --project ai-service python scripts/demo/collect_thesis_metrics.py \
  --stage online \
  --backend-url "http://127.0.0.1:8080" \
  --ai-url "http://127.0.0.1:8001" \
  --output-dir "$OUTPUT_DIR"

echo "[FALLBACK] Stopping ai-service briefly to verify backend AI offline BACKEND_FALLBACK..."
kill_tree "$AI_PID"
wait "$AI_PID" 2>/dev/null || true
AI_PID=""
sleep 1

uv run --project ai-service --with pillow --with piexif python tests/perf/compliance_degraded_probe.py \
  --mode backend-degraded \
  --backend-url "http://127.0.0.1:8080" \
  --output-json "$PROBE_DIR/compliance-probe.json"

FINALIZE_ARGS=(--stage finalize --output-dir "$OUTPUT_DIR" --compliance-probe-file "$PROBE_DIR/compliance-probe.json")
if [ "$SYNC_THESIS_METRICS" = "true" ]; then
  echo "[METRICS] Capturing fresh pytest & Vitest counts for thesis Table 5..."
  uv run --project ai-service pytest ai-service -q --junitxml="$OUTPUT_DIR/pytest-junit.xml"
  pnpm --dir frontend exec vitest run --reporter=json --outputFile="$OUTPUT_DIR/vitest-report.json" >/dev/null
  FINALIZE_ARGS+=(--sync-thesis-metrics)
fi
uv run --project ai-service python scripts/demo/collect_thesis_metrics.py "${FINALIZE_ARGS[@]}"

echo "[SUCCESS] Stage 5 full E2E stack, 20-concurrency test, and metrics pipeline completed cleanly!"
