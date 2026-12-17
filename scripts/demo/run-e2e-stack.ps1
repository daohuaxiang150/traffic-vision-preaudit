param(
    [switch]$SyncThesisMetrics,
    [switch]$Down
)

$ErrorActionPreference = "Stop"
$Utf8NoBom = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = $Utf8NoBom
$OutputEncoding = $Utf8NoBom

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
Set-Location $RepoRoot

$OutputDir = Join-Path $RepoRoot "scripts\demo\output"
$ProbeDir = Join-Path $RepoRoot "test-results"
$E2eUploadDir = Join-Path $RepoRoot "scripts\demo\.cache\e2e-uploads"
$ScreenshotDir = Join-Path $RepoRoot "docs\delivery\screenshots"
$ProbeScriptPath = Join-Path $OutputDir "health_probe.tmp.py"
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
New-Item -ItemType Directory -Force -Path $ProbeDir | Out-Null
New-Item -ItemType Directory -Force -Path $ScreenshotDir | Out-Null

$ComposeArgs = @("-f", "docker-compose.yml", "-f", "scripts/demo/docker-compose.e2e.yml")
$ContainersStarted = $false
$AiProc = $null
$BackendProc = $null
$FrontendProc = $null
$SavedEnv = @{}

function Set-TrackedEnv {
    param(
        [string]$Name,
        [string]$Value
    )
    if (-not $SavedEnv.ContainsKey($Name)) {
        $existing = [System.Environment]::GetEnvironmentVariable($Name, "Process")
        $SavedEnv[$Name] = $existing
    }
    [System.Environment]::SetEnvironmentVariable($Name, $Value, "Process")
}

function Import-DotEnvIfPresent {
    param([string]$EnvPath)
    if (-not (Test-Path $EnvPath)) {
        return
    }
    foreach ($rawLine in [System.IO.File]::ReadAllLines($EnvPath, [System.Text.Encoding]::UTF8)) {
        $line = $rawLine.TrimEnd("`r")
        if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith("#")) {
            continue
        }
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $k = $Matches[1]
            $v = $Matches[2]
            if (($v.StartsWith('"') -and $v.EndsWith('"') -and $v.Length -ge 2) -or ($v.StartsWith("'") -and $v.EndsWith("'") -and $v.Length -ge 2)) {
                $v = $v.Substring(1, $v.Length - 2)
            }
            if ($null -eq [System.Environment]::GetEnvironmentVariable($k, "Process")) {
                Set-TrackedEnv -Name $k -Value $v
            }
        }
    }
}

function Assert-PortsFree {
    param([int[]]$Ports)
    $busy = @()
    foreach ($port in $Ports) {
        $client = [System.Net.Sockets.TcpClient]::new()
        try {
            $async = $client.BeginConnect("127.0.0.1", $port, $null, $null)
            if ($async.AsyncWaitHandle.WaitOne(500, $false) -and $client.Connected) {
                $client.EndConnect($async)
                $busy += $port
            }
        } catch {
        } finally {
            $client.Close()
        }
    }
    if ($busy.Count -gt 0) {
        throw "Local port(s) already in use: $($busy -join ', '). Stop conflicting processes before running run-e2e-stack.ps1."
    }
}

function Stop-ProcessTree {
    param([System.Diagnostics.Process]$Proc)
    if ($null -ne $Proc) {
        try {
            if (-not $Proc.HasExited) {
                & taskkill /T /F /PID $Proc.Id 2>$null | Out-Null
            }
        } catch {
        }
    }
}

try {
    Import-DotEnvIfPresent -EnvPath (Join-Path $RepoRoot ".env")

    foreach ($cmd in @("ffprobe", "ffmpeg", "docker", "uv", "pnpm", "java", "python")) {
        if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) {
            throw "Missing required executable: $cmd"
        }
    }

    Assert-PortsFree -Ports @(8001, 8080, 5173)

    $CacheDir = if ([string]::IsNullOrWhiteSpace($env:AI_MODEL_CACHE_DIR)) {
        Join-Path $RepoRoot "ai-service\.model_cache"
    } elseif ([System.IO.Path]::IsPathRooted($env:AI_MODEL_CACHE_DIR)) {
        $env:AI_MODEL_CACHE_DIR
    } else {
        Join-Path $RepoRoot $env:AI_MODEL_CACHE_DIR
    }
    Set-TrackedEnv -Name "AI_MODEL_CACHE_DIR" -Value $CacheDir
    if ([string]::IsNullOrWhiteSpace($env:DETECTOR_ENGINE)) { Set-TrackedEnv -Name "DETECTOR_ENGINE" -Value "yolox" }
    if ([string]::IsNullOrWhiteSpace($env:OCR_ENGINE)) { Set-TrackedEnv -Name "OCR_ENGINE" -Value "rapidocr" }

    Write-Host "[PRECHECK] AI_MODEL_CACHE_DIR: $CacheDir"
    $YoloxVariant = if ([string]::IsNullOrWhiteSpace($env:YOLOX_MODEL_VARIANT)) { "yolox_tiny" } else { $env:YOLOX_MODEL_VARIANT }
    if ($env:DETECTOR_ENGINE -eq "yolox") {
        if (-not [string]::IsNullOrWhiteSpace($env:YOLOX_MODEL_PATH)) {
            $ResolvedYoloxPath = if ([System.IO.Path]::IsPathRooted($env:YOLOX_MODEL_PATH)) {
                $env:YOLOX_MODEL_PATH
            } else {
                Join-Path $RepoRoot $env:YOLOX_MODEL_PATH
            }
            if (-not (Test-Path $ResolvedYoloxPath) -or (Get-Item $ResolvedYoloxPath).Length -le 0) {
                throw "Configured YOLOX_MODEL_PATH does not exist or is empty: $ResolvedYoloxPath"
            }
        } else {
            $YoloxModel = Join-Path $CacheDir "$YoloxVariant.onnx"
            if (-not (Test-Path $YoloxModel) -or (Get-Item $YoloxModel).Length -le 0) {
                throw "YOLOX ONNX model not found: $YoloxModel. Run 'uv run --project ai-service python scripts/warmup-ai-models.py' or set DETECTOR_ENGINE=mock."
            }
        }
    }
    if ($env:OCR_ENGINE -eq "rapidocr") {
        $OcrCandidates = @()
        if (Test-Path $CacheDir) {
            $OcrCandidates = @(Get-ChildItem -Path $CacheDir -Recurse -File -Filter "*.onnx" | Where-Object {
                $lower = $_.Name.ToLowerInvariant()
                $_.Length -gt 0 -and (-not $lower.Contains("yolox")) -and (-not $lower.StartsWith("plate_rec")) -and (-not $lower.StartsWith("plate_rectify"))
            })
        }
        foreach ($stage in @("det", "cls", "rec")) {
            $matched = @($OcrCandidates | Where-Object { $_.Name.ToLowerInvariant().Contains($stage) })
            if ($matched.Count -eq 0) {
                throw "Missing RapidOCR '$stage' ONNX model in $CacheDir (det/cls/rec are all required). Run 'uv run --project ai-service python scripts/warmup-ai-models.py' or set OCR_ENGINE=mock."
            }
        }
    }

    Write-Host "========================================================================"
    Write-Host "[WARNING] 即将清空本地演示数据库与 Valkey 数据卷（docker compose down -v）"
    Write-Host "          并重建空白 MySQL 8.4 + Valkey 9 环境以执行串行 E2E 与并发压测！"
    Write-Host "========================================================================"

    & docker compose @ComposeArgs down -v
    if ($LASTEXITCODE -ne 0) { throw "docker compose down -v failed" }

    if (Test-Path $E2eUploadDir) { Remove-Item -Recurse -Force $E2eUploadDir }
    New-Item -ItemType Directory -Force -Path $E2eUploadDir | Out-Null
    foreach ($f in @("backend.log", "backend.err.log", "ai.log", "ai.err.log", "frontend.log", "frontend.err.log", "concurrency-metrics.json", "compliance-probe.json", "online-cases.json", "playwright-report.json", "latest-metrics.json", "latest-metrics.md", "latest-metrics.json.tmp", "latest-metrics.md.tmp", "pytest-junit.xml", "vitest-report.json", "health_probe.tmp.py")) {
        $fp = Join-Path $OutputDir $f
        if (Test-Path $fp) { Remove-Item -Force $fp }
    }
    $ProbeFile = Join-Path $ProbeDir "compliance-probe.json"
    if (Test-Path $ProbeFile) { Remove-Item -Force $ProbeFile }
    Get-ChildItem -Path $ScreenshotDir -Filter "*.png" -ErrorAction SilentlyContinue | Remove-Item -Force

    Write-Host "[DATASET] Generating fresh 6-class synthetic dataset and 300 DPI vision figures..."
    & uv run --with pillow --with piexif --with opencv-python-headless scripts/demo/generate_demo_dataset.py
    if ($LASTEXITCODE -ne 0) { throw "generate_demo_dataset.py failed" }
    & uv run --with pillow --with opencv-python-headless --with matplotlib scripts/demo/generate_thesis_vision_figures.py
    if ($LASTEXITCODE -ne 0) { throw "generate_thesis_vision_figures.py failed" }

    Write-Host "[BUILD] Packaging backend Spring Boot jar..."
    & .\backend\mvnw.cmd -f backend/pom.xml -DskipTests -B package -q
    if ($LASTEXITCODE -ne 0) { throw "mvnw package failed" }

    $BackendJar = Get-ChildItem -Path (Join-Path $RepoRoot "backend\target") -Filter "*.jar" |
        Where-Object { -not $_.Name.EndsWith(".original") } |
        Select-Object -First 1
    if ($null -eq $BackendJar) { throw "Backend jar not found in backend\target" }

    Write-Host "[BUILD] Building frontend production bundle for E2E preview..."
    $PrevViteApiBaseUrl = [System.Environment]::GetEnvironmentVariable("VITE_API_BASE_URL", "Process")
    $PrevViteUseMock = [System.Environment]::GetEnvironmentVariable("VITE_USE_MOCK", "Process")
    try {
        [System.Environment]::SetEnvironmentVariable("VITE_API_BASE_URL", "http://127.0.0.1:8080/api/v1", "Process")
        [System.Environment]::SetEnvironmentVariable("VITE_USE_MOCK", "false", "Process")
        & pnpm --dir frontend build
        if ($LASTEXITCODE -ne 0) { throw "frontend build failed" }
    } finally {
        [System.Environment]::SetEnvironmentVariable("VITE_API_BASE_URL", $PrevViteApiBaseUrl, "Process")
        [System.Environment]::SetEnvironmentVariable("VITE_USE_MOCK", $PrevViteUseMock, "Process")
    }

    & docker compose @ComposeArgs up -d mysql valkey
    if ($LASTEXITCODE -ne 0) { throw "docker compose up -d failed" }
    $ContainersStarted = $true

    foreach ($cname in @("zhengshen-mysql", "zhengshen-valkey")) {
        $healthy = $false
        for ($elapsed = 0; $elapsed -lt 90; $elapsed += 2) {
            $status = (& docker inspect -f "{{.State.Health.Status}}" $cname 2>$null)
            if ($status -eq "healthy") {
                Write-Host "[READY] Container $cname is healthy"
                $healthy = $true
                break
            }
            Start-Sleep -Seconds 2
        }
        if (-not $healthy) {
            throw "Container $cname failed to become healthy within 90s"
        }
    }

    Write-Host "[START] Launching ai-service on :8001..."
    if ([string]::IsNullOrWhiteSpace($env:ONNX_INTRA_OP_THREADS)) { Set-TrackedEnv -Name "ONNX_INTRA_OP_THREADS" -Value "1" }
    if ([string]::IsNullOrWhiteSpace($env:MAX_CONCURRENT_VISION)) { Set-TrackedEnv -Name "MAX_CONCURRENT_VISION" -Value "1" }
    Set-TrackedEnv -Name "OMP_NUM_THREADS" -Value "1"
    Set-TrackedEnv -Name "OPENBLAS_NUM_THREADS" -Value "1"
    Set-TrackedEnv -Name "MKL_NUM_THREADS" -Value "1"
    $AiProc = Start-Process -FilePath "uv" `
        -ArgumentList @("run", "--project", "ai-service", "uvicorn", "app.main:app", "--app-dir", "ai-service", "--host", "127.0.0.1", "--port", "8001") `
        -RedirectStandardOutput (Join-Path $OutputDir "ai.log") `
        -RedirectStandardError (Join-Path $OutputDir "ai.err.log") `
        -PassThru -NoNewWindow

    Write-Host "[START] Launching backend on :8080..."
    Set-TrackedEnv -Name "LOCAL_STORAGE_ROOT" -Value $E2eUploadDir
    Set-TrackedEnv -Name "STORAGE_TYPE" -Value "local"
    Set-TrackedEnv -Name "GEOCODER_MODE" -Value "mock"
    Set-TrackedEnv -Name "AI_SERVICE_URL" -Value "http://127.0.0.1:8001"
    if ([string]::IsNullOrWhiteSpace($env:AI_MAX_CONCURRENT_PIPELINES)) { Set-TrackedEnv -Name "AI_MAX_CONCURRENT_PIPELINES" -Value "1" }
    Set-TrackedEnv -Name "SERVER_PORT" -Value "8080"
    $BackendProc = Start-Process -FilePath "java" `
        -ArgumentList @("-Xms64m", "-Xmx224m", "-XX:+UseSerialGC", "-XX:MaxMetaspaceSize=128m", "-Xss256k", "-jar", "`"$($BackendJar.FullName)`"") `
        -RedirectStandardOutput (Join-Path $OutputDir "backend.log") `
        -RedirectStandardError (Join-Path $OutputDir "backend.err.log") `
        -PassThru -NoNewWindow

    Write-Host "[START] Launching frontend SPA server on :5173..."
    $ServeSpaPath = Join-Path $RepoRoot "scripts\demo\serve_spa.py"
    $FrontendDistPath = Join-Path $RepoRoot "frontend\dist"
    $FrontendProc = Start-Process -FilePath "python" `
        -ArgumentList @("`"$ServeSpaPath`"", "--dir", "`"$FrontendDistPath`"", "--host", "127.0.0.1", "--port", "5173") `
        -RedirectStandardOutput (Join-Path $OutputDir "frontend.log") `
        -RedirectStandardError (Join-Path $OutputDir "frontend.err.log") `
        -PassThru -NoNewWindow

    Write-Host "[PROBE] Waiting up to 90s for AI (:8001), Backend (:8080), and Frontend (:5173)..."
    $ProbeCode = @'
import base64, json, os, sys, time
from pathlib import Path
import httpx

deadline = time.monotonic() + 90.0
ai_ok = backend_ok = frontend_ok = False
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
                lr = client.post("http://127.0.0.1:8080/api/v1/auth/login", json={"username": "admin01", "password": "Admin@2026"})
                if lr.status_code == 200 and lr.json().get("code") == "OK":
                    token = lr.json()["data"]["accessToken"]
                    hr = client.get("http://127.0.0.1:8080/api/v1/internal/orchestrator/health", headers={"Authorization": f"Bearer {token}"})
                    if hr.status_code == 200:
                        hd = hr.json()["data"]
                        if hd.get("databaseStatus") == "UP" and hd.get("redisStatus") == "UP" and hd.get("aiServiceStatus") == "UP":
                            backend_ok = True
                            print("[READY] backend:", hd)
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
        json={"package_id": "warmup-only", "reported_plate": "京A·T0001", "images": [{"media_id": "0", "media_type": "PHOTO", "keyframe_index": None, "image_base64": b64}]},
        timeout=30.0,
    )
    if wr.status_code != 200:
        print(f"[ERROR] ai-service warmup failed: status={wr.status_code} body={wr.text[:300]}", file=sys.stderr)
        sys.exit(1)
    print(f"[WARMUP] ai-service pre-warmed: status={wr.status_code}")
    sys.exit(0)
'@
    [System.IO.File]::WriteAllText($ProbeScriptPath, $ProbeCode, $Utf8NoBom)
    & uv run --project ai-service python $ProbeScriptPath
    if ($LASTEXITCODE -ne 0) { throw "Service health probe or warmup failed" }

    Write-Host "[E2E] Running 5 serial Playwright E2E specs..."
    Set-TrackedEnv -Name "PLAYWRIGHT_JSON_OUTPUT_NAME" -Value (Join-Path $OutputDir "playwright-report.json")
    Set-TrackedEnv -Name "E2E_BASE_URL" -Value "http://127.0.0.1:5173"
    Set-TrackedEnv -Name "E2E_BACKEND_URL" -Value "http://127.0.0.1:8080"
    & pnpm --dir frontend exec playwright test "--reporter=list,json"
    if ($LASTEXITCODE -ne 0) { throw "Playwright E2E failed" }

    Stop-ProcessTree -Proc $FrontendProc
    $FrontendProc = $null

    Write-Host "[PERF] Running 20-concurrency officer claim test..."
    & uv run --project ai-service --with pillow --with piexif python tests/perf/queue_concurrency_test.py `
        --backend-url "http://127.0.0.1:8080" `
        --concurrency 20 `
        --output-json (Join-Path $OutputDir "concurrency-metrics.json")
    if ($LASTEXITCODE -ne 0) { throw "20-concurrency claim test failed" }

    Write-Host "[COMPLIANCE] Running AI compliance guard probes..."
    if (Test-Path $ProbeFile) { Remove-Item -Force $ProbeFile }
    & uv run --project ai-service --with pillow --with piexif python tests/perf/compliance_degraded_probe.py `
        --mode ai-guard `
        --ai-url "http://127.0.0.1:8001" `
        --output-json $ProbeFile
    if ($LASTEXITCODE -ne 0) { throw "AI compliance guard probe failed" }

    Write-Host "[METRICS] Collecting online 6-case & video pipeline metrics..."
    & uv run --project ai-service python scripts/demo/collect_thesis_metrics.py `
        --stage online `
        --backend-url "http://127.0.0.1:8080" `
        --ai-url "http://127.0.0.1:8001" `
        --output-dir $OutputDir
    if ($LASTEXITCODE -ne 0) { throw "Online metrics collection failed" }

    Write-Host "[FALLBACK] Stopping ai-service to verify backend BACKEND_FALLBACK..."
    Stop-ProcessTree -Proc $AiProc
    $AiProc = $null
    Start-Sleep -Seconds 1

    & uv run --project ai-service --with pillow --with piexif python tests/perf/compliance_degraded_probe.py `
        --mode backend-degraded `
        --backend-url "http://127.0.0.1:8080" `
        --output-json $ProbeFile
    if ($LASTEXITCODE -ne 0) { throw "Backend degraded probe failed" }

    $FinalizeArgs = @("run", "--project", "ai-service", "python", "scripts/demo/collect_thesis_metrics.py", "--stage", "finalize", "--output-dir", $OutputDir, "--compliance-probe-file", $ProbeFile)
    if ($SyncThesisMetrics) {
        Write-Host "[METRICS] Capturing fresh pytest & Vitest counts for thesis Table 5..."
        $PytestJunitPath = Join-Path $OutputDir "pytest-junit.xml"
        $VitestReportPath = Join-Path $OutputDir "vitest-report.json"
        & uv run --project ai-service pytest ai-service -q "--junitxml=$PytestJunitPath"
        if ($LASTEXITCODE -ne 0) { throw "pytest summary capture failed" }
        & pnpm --dir frontend exec vitest run --reporter=json "--outputFile=$VitestReportPath" | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "vitest summary capture failed" }
        $FinalizeArgs += "--sync-thesis-metrics"
    }
    & uv @FinalizeArgs
    if ($LASTEXITCODE -ne 0) { throw "Metrics finalization failed" }

    Write-Host "[SUCCESS] Stage 5 full E2E stack, 20-concurrency test, and metrics pipeline completed cleanly!"
} finally {
    Write-Host "[CLEANUP] Stopping background services (AI/Backend/Frontend)..."
    Stop-ProcessTree -Proc $FrontendProc
    Stop-ProcessTree -Proc $BackendProc
    Stop-ProcessTree -Proc $AiProc
    if (Test-Path $ProbeScriptPath) {
        Remove-Item -Force $ProbeScriptPath -ErrorAction SilentlyContinue
    }
    if ($Down -and $ContainersStarted) {
        Write-Host "[CLEANUP] Stopping docker compose containers (-Down)..."
        & docker compose @ComposeArgs down 2>$null | Out-Null
    }
    foreach ($entry in $SavedEnv.GetEnumerator()) {
        [System.Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, "Process")
    }
}
