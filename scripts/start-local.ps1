param(
    [switch]$Stop,
    [switch]$Down,
    [switch]$Restart,
    [switch]$Rebuild,
    [switch]$Open
)

$ErrorActionPreference = "Stop"
$Utf8NoBom = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = $Utf8NoBom
$OutputEncoding = $Utf8NoBom

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $RepoRoot

$EnvExamplePath = Join-Path $RepoRoot ".env.example"
$RootEnvPath = Join-Path $RepoRoot ".env"
$FrontendEnvLocalPath = Join-Path $RepoRoot "frontend\.env.local"
$RunDir = Join-Path $RepoRoot "scripts\demo\output"
$PidFile = Join-Path $RunDir "local-pids.json"
$AiLogOut = Join-Path $RunDir "local-ai.log"
$AiLogErr = Join-Path $RunDir "local-ai.err.log"
$BackendLogOut = Join-Path $RunDir "local-backend.log"
$BackendLogErr = Join-Path $RunDir "local-backend.err.log"
$FrontendLogOut = Join-Path $RunDir "local-frontend.log"
$FrontendLogErr = Join-Path $RunDir "local-frontend.err.log"
$BackendJar = Join-Path $RepoRoot "backend\target\zhengshen-backend-1.0.0-SNAPSHOT.jar"

function Resolve-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
        return $env:JAVA_HOME
    }
    $javaCmd = Get-Command java -ErrorAction SilentlyContinue
    if ($javaCmd) {
        return (Split-Path (Split-Path $javaCmd.Source -Parent) -Parent)
    }
    $candidates = @(
        (Join-Path $env:USERPROFILE ".gradle\jdks"),
        (Join-Path $env:USERPROFILE ".jdks"),
        "C:\Program Files\Eclipse Adoptium",
        "C:\Program Files\Java",
        "C:\Program Files\Microsoft"
    )
    foreach ($dir in $candidates) {
        if (-not (Test-Path $dir)) {
            continue
        }
        $dirs = Get-ChildItem -Path $dir -Directory -ErrorAction SilentlyContinue |
            Sort-Object { if ($_.Name -match '25') { 0 } else { 1 } }, Name
        foreach ($sub in $dirs) {
            if (Test-Path (Join-Path $sub.FullName "bin\java.exe")) {
                return $sub.FullName
            }
        }
    }
    throw "未找到可用的 JDK（需要 Java 25 LTS），请先安装或设置 JAVA_HOME 环境变量。"
}

function Import-RootDotEnv {
    param([string]$Path)
    if (-not (Test-Path $Path)) {
        return
    }
    foreach ($rawLine in [System.IO.File]::ReadAllLines($Path, [System.Text.Encoding]::UTF8)) {
        $line = $rawLine.TrimEnd("`r")
        if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith("#")) {
            continue
        }
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $k = $Matches[1]
            $v = $Matches[2].Trim()
            if (($v.StartsWith('"') -and $v.EndsWith('"') -and $v.Length -ge 2) -or ($v.StartsWith("'") -and $v.EndsWith("'") -and $v.Length -ge 2)) {
                $v = $v.Substring(1, $v.Length - 2)
            }
            [Environment]::SetEnvironmentVariable($k, $v, "Process")
        }
    }
}

function Stop-ProcessTree {
    param([int]$ProcessId)
    if ($ProcessId -le 0) {
        return
    }
    $proc = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($proc) {
        & taskkill.exe /T /F /PID $ProcessId 2>$null | Out-Null
    }
}

function Get-ListeningPid {
    param([int]$Port)
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($conn) {
        return [int]$conn.OwningProcess
    }
    return 0
}

function Stop-LocalServices {
    param([bool]$StopContainers)
    Write-Host "[STOP] 正在停止本地 AI / 后端 / 前端进程..."
    if (Test-Path $PidFile) {
        try {
            $saved = Get-Content $PidFile -Raw -Encoding UTF8 | ConvertFrom-Json
            foreach ($prop in @("frontend", "backend", "ai")) {
                if ($null -ne $saved.$prop) {
                    Stop-ProcessTree -ProcessId ([int]$saved.$prop)
                }
            }
        } catch {
            Write-Host "[WARN] 读取 PID 文件失败，改按端口清理。" -ForegroundColor Yellow
        }
        Remove-Item -Path $PidFile -Force -ErrorAction SilentlyContinue
    }
    foreach ($port in @(5173, 8080, 8001)) {
        $ownerPid = Get-ListeningPid -Port $port
        if ($ownerPid -gt 0) {
            Stop-ProcessTree -ProcessId $ownerPid
        }
    }
    if ($StopContainers) {
        Write-Host "[STOP] 正在停止 Docker 容器 (mysql / valkey)..."
        & docker compose stop mysql valkey
    }
    Write-Host "[OK] 本地服务已停止。" -ForegroundColor Green
}

function Test-HttpAlive {
    param(
        [string]$Url,
        [int[]]$ExpectedStatuses = @(200)
    )
    try {
        $resp = Invoke-WebRequest -Uri $Url -Method Get -TimeoutSec 3 -UseBasicParsing -ErrorAction Stop
        return $ExpectedStatuses -contains [int]$resp.StatusCode
    } catch {
        $httpResp = $_.Exception.Response
        if ($null -ne $httpResp) {
            $code = [int]$httpResp.StatusCode
            return $ExpectedStatuses -contains $code
        }
        return $false
    }
}

function Wait-ForEndpoint {
    param(
        [string]$Name,
        [string]$Url,
        [int[]]$ExpectedStatuses = @(200),
        [int]$TimeoutSeconds = 60
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-HttpAlive -Url $Url -ExpectedStatuses $ExpectedStatuses) {
            Write-Host "[READY] $Name ($Url)" -ForegroundColor Green
            return
        }
        Start-Sleep -Milliseconds 800
    }
    throw "等待 $Name 就绪超时 ($Url)，请检查 $RunDir 下对应 *.err.log 日志。"
}

if ($Stop -or $Down) {
    Stop-LocalServices -StopContainers ([bool]$Down)
    exit 0
}

if ($Restart) {
    Stop-LocalServices -StopContainers $false
    Start-Sleep -Milliseconds 600
}

if (-not (Test-Path $RootEnvPath)) {
    if (-not (Test-Path $EnvExamplePath)) {
        throw "未找到 .env.example，请在仓库根目录运行本脚本。"
    }
    Copy-Item -Path $EnvExamplePath -Destination $RootEnvPath
    Write-Host "[INFO] 已从 .env.example 初始化根目录 .env"
}

Import-RootDotEnv -Path $RootEnvPath
$env:npm_config_verify_deps_before_run = "false"

$javaHome = Resolve-JavaHome
$env:JAVA_HOME = $javaHome
$javaExe = Join-Path $javaHome "bin\java.exe"
$env:PATH = (Join-Path $javaHome "bin") + ";" + $env:PATH

$uvicornExe = Join-Path $RepoRoot "ai-service\.venv\Scripts\uvicorn.exe"
if (-not (Test-Path $uvicornExe)) {
    throw "未找到 $uvicornExe，请先运行: uv sync --project ai-service"
}

$nodeModulesDir = Join-Path $RepoRoot "frontend\node_modules"
if (-not (Test-Path $nodeModulesDir)) {
    throw "未找到 frontend\node_modules，请先运行: pnpm --dir frontend install"
}

New-Item -ItemType Directory -Force -Path $RunDir | Out-Null

Write-Host "[1/4] 启动 Docker 基础设施 (mysql / valkey)..." -ForegroundColor Cyan
& docker compose up -d --wait mysql valkey
if ($LASTEXITCODE -ne 0) {
    throw "Docker Compose 启动失败，请确认 Docker Desktop 已运行。"
}

if ($Rebuild -or -not (Test-Path $BackendJar)) {
    Write-Host "[2/4] 打包后端 Spring Boot JAR..." -ForegroundColor Cyan
    & (Join-Path $RepoRoot "backend\mvnw.cmd") -f (Join-Path $RepoRoot "backend\pom.xml") -B -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        throw "后端打包失败。"
    }
} else {
    Write-Host "[2/4] 复用已有后端 JAR（如需重新打包请追加 -Rebuild）。" -ForegroundColor DarkGray
}

$pids = [ordered]@{
    ai       = 0
    backend  = 0
    frontend = 0
}

Write-Host "[3/4] 启动本地三端服务..." -ForegroundColor Cyan

$existingAi = Get-ListeningPid -Port 8001
if ($existingAi -gt 0) {
    $pids.ai = $existingAi
    Write-Host "[SKIP] AI 服务 (:8001) 已在运行 (PID=$existingAi)" -ForegroundColor Yellow
} else {
    $aiProc = Start-Process -FilePath $uvicornExe `
        -ArgumentList @("app.main:app", "--app-dir", "ai-service", "--host", "127.0.0.1", "--port", "8001") `
        -WorkingDirectory $RepoRoot `
        -WindowStyle Hidden `
        -RedirectStandardOutput $AiLogOut `
        -RedirectStandardError $AiLogErr `
        -PassThru
    $pids.ai = $aiProc.Id
    Write-Host "[START] AI 服务 (:8001) PID=$($aiProc.Id)"
}

$existingBackend = Get-ListeningPid -Port 8080
if ($existingBackend -gt 0) {
    $pids.backend = $existingBackend
    Write-Host "[SKIP] 后端服务 (:8080) 已在运行 (PID=$existingBackend)" -ForegroundColor Yellow
} else {
    $backendProc = Start-Process -FilePath $javaExe `
        -ArgumentList @("-jar", "`"$BackendJar`"") `
        -WorkingDirectory $RepoRoot `
        -WindowStyle Hidden `
        -RedirectStandardOutput $BackendLogOut `
        -RedirectStandardError $BackendLogErr `
        -PassThru
    $pids.backend = $backendProc.Id
    Write-Host "[START] 后端服务 (:8080) PID=$($backendProc.Id)"
}

$existingFrontend = Get-ListeningPid -Port 5173
if ($existingFrontend -gt 0) {
    $pids.frontend = $existingFrontend
    Write-Host "[SKIP] 前端服务 (:5173) 已在运行 (PID=$existingFrontend)" -ForegroundColor Yellow
} else {
    $pnpmCmd = (Get-Command pnpm.cmd -ErrorAction SilentlyContinue)
    if (-not $pnpmCmd) {
        $pnpmCmd = (Get-Command pnpm -ErrorAction Stop)
    }
    $frontendProc = Start-Process -FilePath $pnpmCmd.Source `
        -ArgumentList @("--dir", "frontend", "dev", "--host", "0.0.0.0", "--port", "5173", "--strictPort") `
        -WorkingDirectory $RepoRoot `
        -WindowStyle Hidden `
        -RedirectStandardOutput $FrontendLogOut `
        -RedirectStandardError $FrontendLogErr `
        -PassThru
    $pids.frontend = $frontendProc.Id
    Write-Host "[START] 前端服务 (:5173) PID=$($frontendProc.Id)"
}

[System.IO.File]::WriteAllText($PidFile, ($pids | ConvertTo-Json), $Utf8NoBom)

Write-Host "[4/4] 等待三端健康探针就绪..." -ForegroundColor Cyan
Wait-ForEndpoint -Name "AI 服务" -Url "http://127.0.0.1:8001/internal/v1/health" -ExpectedStatuses @(200) -TimeoutSeconds 60
Wait-ForEndpoint -Name "后端 API" -Url "http://127.0.0.1:8080/api/v1/auth/me" -ExpectedStatuses @(200, 401) -TimeoutSeconds 60
Wait-ForEndpoint -Name "前端工作台" -Url "http://localhost:5173/" -ExpectedStatuses @(200) -TimeoutSeconds 45

$geocoderMode = if ($env:GEOCODER_MODE) { $env:GEOCODER_MODE } else { "mock" }
$hasFeAmap = $false
if (Test-Path $FrontendEnvLocalPath) {
    $feRaw = [System.IO.File]::ReadAllText($FrontendEnvLocalPath, [System.Text.Encoding]::UTF8)
    if ($feRaw -match '(?m)^\s*VITE_AMAP_JS_KEY\s*=\s*\S+') {
        $hasFeAmap = $true
    }
}

Write-Host ""
Write-Host "================ 本地部署已就绪 ================" -ForegroundColor Green
Write-Host "  前端页面 : http://localhost:5173"
Write-Host "  后端 API : http://localhost:8080/api/v1"
Write-Host "  AI 健康  : http://127.0.0.1:8001/internal/v1/health"
Write-Host "  定位模式 : GEOCODER_MODE=$geocoderMode | 前端高德底图=$(if ($hasFeAmap) { '已配置' } else { '离线画布' })"
Write-Host "  日志目录 : $RunDir"
Write-Host "  演示账号 : citizen01 / officer01 / admin01（开发模式登录页支持快捷填充）"
Write-Host "  停止命令 : pwsh -File scripts\start-local.ps1 -Stop（加 -Down 同时停 Docker）"
Write-Host "  重启命令 : pwsh -File scripts\start-local.ps1 -Restart"
Write-Host "================================================" -ForegroundColor Green

if ($Open) {
    Start-Process "http://localhost:5173"
}
