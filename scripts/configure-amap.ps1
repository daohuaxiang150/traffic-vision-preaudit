param(
    [switch]$Reset,
    [string]$TargetRoot = ""
)

$ErrorActionPreference = "Stop"
$Utf8NoBom = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = $Utf8NoBom
$OutputEncoding = $Utf8NoBom

$RepoRoot = if ([string]::IsNullOrWhiteSpace($TargetRoot)) {
    (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
} else {
    (Resolve-Path $TargetRoot).Path
}

$EnvExamplePath = Join-Path $RepoRoot ".env.example"
$RootEnvPath = Join-Path $RepoRoot ".env"
$FrontendDir = Join-Path $RepoRoot "frontend"
$FrontendEnvLocalPath = Join-Path $FrontendDir ".env.local"

function Read-EnvMap {
    param([string]$Path)
    $map = @{}
    if (-not (Test-Path $Path)) {
        return $map
    }
    foreach ($rawLine in [System.IO.File]::ReadAllLines($Path, [System.Text.Encoding]::UTF8)) {
        $line = $rawLine.TrimEnd("`r")
        if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith("#")) {
            continue
        }
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
            $map[$Matches[1]] = $Matches[2].Trim()
        }
    }
    return $map
}

function Set-EnvKeys {
    param(
        [string]$Path,
        [System.Collections.Specialized.OrderedDictionary]$Updates
    )
    $lines = [System.Collections.Generic.List[string]]::new()
    if (Test-Path $Path) {
        foreach ($rawLine in [System.IO.File]::ReadAllLines($Path, [System.Text.Encoding]::UTF8)) {
            $lines.Add($rawLine.TrimEnd("`r"))
        }
    }
    $written = @{}
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=') {
            $k = $Matches[1]
            if ($Updates.Contains($k)) {
                $lines[$i] = "$k=$($Updates[$k])"
                $written[$k] = $true
            }
        }
    }
    foreach ($k in $Updates.Keys) {
        if (-not $written.ContainsKey($k)) {
            $lines.Add("$k=$($Updates[$k])")
        }
    }
    $content = ($lines -join "`n") + "`n"
    [System.IO.File]::WriteAllText($Path, $content, $Utf8NoBom)
}

function Format-MaskedValue {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return "未配置"
    }
    $trimmed = $Value.Trim()
    $len = $trimmed.Length
    if ($len -le 8) {
        return "已配置 (***, 共 $len 位)"
    }
    return "已配置 ($($trimmed.Substring(0, 4))...$($trimmed.Substring($len - 4)), 共 $len 位)"
}

function Read-SecretPrompt {
    param(
        [string]$Label,
        [string]$CurrentValue
    )
    $status = Format-MaskedValue $CurrentValue
    Write-Host ""
    Write-Host "$Label" -ForegroundColor Cyan
    Write-Host "  当前状态: $status（直接回车保持当前值，输入 CLEAR 可清空）" -ForegroundColor DarkGray
    $sec = Read-Host -Prompt "  请输入（输入内容已隐藏）" -AsSecureString
    $plain = [System.Net.NetworkCredential]::new("", $sec).Password
    $sec.Dispose()
    if ([string]::IsNullOrEmpty($plain)) {
        return $CurrentValue
    }
    $cleaned = $plain.Trim().Trim('"', "'")
    if ($cleaned -match '[\r\n]') {
        throw "$Label 不能包含换行符"
    }
    if ($cleaned -eq "CLEAR") {
        return ""
    }
    return $cleaned
}

if (-not (Test-Path $RootEnvPath)) {
    if (-not (Test-Path $EnvExamplePath)) {
        throw "未找到 $EnvExamplePath，请在仓库根目录运行本脚本"
    }
    Copy-Item -Path $EnvExamplePath -Destination $RootEnvPath
    Write-Host "[INFO] 已从 .env.example 初始化根目录 .env"
}

if ($Reset) {
    $resetRoot = [ordered]@{
        "GEOCODER_MODE"                 = "mock"
        "AMAP_API_KEY"                  = ""
        "VITE_AMAP_JS_KEY"              = ""
        "VITE_AMAP_SECURITY_PROXY_HOST" = ""
        "VITE_AMAP_JS_SECURITY_CODE"    = ""
    }
    Set-EnvKeys -Path $RootEnvPath -Updates $resetRoot
    if (Test-Path $FrontendEnvLocalPath) {
        Remove-Item -Path $FrontendEnvLocalPath -Force
    }
    Write-Host "[OK] 已重置为纯离线 mock 模式，并清空本地高德配置（.env 已更新，frontend/.env.local 已移除）。" -ForegroundColor Green
    Write-Host "[NEXT] 如后端/前端正在运行，请重启服务使其生效。"
    exit 0
}

$curRoot = Read-EnvMap $RootEnvPath
$curFe = Read-EnvMap $FrontendEnvLocalPath

$curBackendKey = if ($curRoot.ContainsKey("AMAP_API_KEY")) { $curRoot["AMAP_API_KEY"] } else { "" }
$curJsKey = if ($curFe.ContainsKey("VITE_AMAP_JS_KEY")) { $curFe["VITE_AMAP_JS_KEY"] } else { "" }
$curProxyHost = if ($curFe.ContainsKey("VITE_AMAP_SECURITY_PROXY_HOST")) { $curFe["VITE_AMAP_SECURITY_PROXY_HOST"] } else { "" }
$curSecCode = if ($curFe.ContainsKey("VITE_AMAP_JS_SECURITY_CODE")) { $curFe["VITE_AMAP_JS_SECURITY_CODE"] } else { "" }

Write-Host "============================================================" -ForegroundColor Blue
Write-Host " 高德地图本地配置写入向导（.env 与 frontend/.env.local）" -ForegroundColor Blue
Write-Host "============================================================" -ForegroundColor Blue
Write-Host "提示：两份文件均已被 .gitignore 忽略，不会提交到 Git。"
Write-Host "注意：后端 Web 服务 Key 与前端 Web 端(JS API) Key 必须分开申请，严禁混用！" -ForegroundColor Yellow

$newBackendKey = Read-SecretPrompt -Label "1) 后端「Web 服务」Key (AMAP_API_KEY，用于逆地理编码与 POI 搜索)" -CurrentValue $curBackendKey
$newJsKey = Read-SecretPrompt -Label "2) 前端「Web 端 (JS API)」Key (VITE_AMAP_JS_KEY，可选，用于在线地图底图)" -CurrentValue $curJsKey

if (-not [string]::IsNullOrWhiteSpace($newBackendKey) -and $newBackendKey -eq $newJsKey) {
    throw "检测到后端 AMAP_API_KEY 与前端 VITE_AMAP_JS_KEY 完全相同！高德平台要求二者分开申请，且后端 Key 严禁下发前端，已中止写入。"
}

$newProxyHost = $curProxyHost
$newSecCode = $curSecCode

if (-not [string]::IsNullOrWhiteSpace($newJsKey)) {
    Write-Host ""
    Write-Host "3) 前端 JS API 安全密钥配置（二选一：生产推荐代理地址，本地调试可直接填 jscode）" -ForegroundColor Cyan
    Write-Host "  当前代理地址 (VITE_AMAP_SECURITY_PROXY_HOST): $(if ($curProxyHost) { $curProxyHost } else { '未配置' })" -ForegroundColor DarkGray
    Write-Host "  当前安全密钥 (VITE_AMAP_JS_SECURITY_CODE):    $(Format-MaskedValue $curSecCode)" -ForegroundColor DarkGray
    $modeChoice = (Read-Host -Prompt "  请选择 [1=填本地安全密钥jscode / 2=填代理地址 / 回车=保持当前]").Trim()
    if ($modeChoice -eq "1") {
        $newSecCode = Read-SecretPrompt -Label "   -> 前端 JS API 安全密钥 jscode (VITE_AMAP_JS_SECURITY_CODE)" -CurrentValue $curSecCode
        if (-not [string]::IsNullOrWhiteSpace($newSecCode)) {
            $newProxyHost = ""
        }
    } elseif ($modeChoice -eq "2") {
        $proxyInput = (Read-Host -Prompt "   -> 代理地址（如 https://your-domain/_AMapService，输入 CLEAR 清空）").Trim().Trim('"', "'")
        if ($proxyInput -match '[\r\n]') {
            throw "代理地址不能包含换行符"
        }
        if ($proxyInput -eq "CLEAR") {
            $newProxyHost = ""
        } elseif (-not [string]::IsNullOrWhiteSpace($proxyInput)) {
            if ($proxyInput -notmatch '^https?://') {
                throw "代理地址必须以 http:// 或 https:// 开头"
            }
            $newProxyHost = $proxyInput
            $newSecCode = ""
        }
    }
} else {
    $newProxyHost = ""
    $newSecCode = ""
}

$geocoderMode = if ([string]::IsNullOrWhiteSpace($newBackendKey)) { "mock" } else { "amap" }

$rootUpdates = [ordered]@{
    "GEOCODER_MODE" = $geocoderMode
    "AMAP_API_KEY"  = $newBackendKey
}
Set-EnvKeys -Path $RootEnvPath -Updates $rootUpdates

if (-not (Test-Path $FrontendDir)) {
    New-Item -ItemType Directory -Force -Path $FrontendDir | Out-Null
}

if ([string]::IsNullOrWhiteSpace($newJsKey)) {
    if (Test-Path $FrontendEnvLocalPath) {
        Remove-Item -Path $FrontendEnvLocalPath -Force
    }
} else {
    $feUpdates = [ordered]@{
        "VITE_AMAP_JS_KEY"              = $newJsKey
        "VITE_AMAP_SECURITY_PROXY_HOST" = $newProxyHost
        "VITE_AMAP_JS_SECURITY_CODE"    = $newSecCode
    }
    Set-EnvKeys -Path $FrontendEnvLocalPath -Updates $feUpdates
}

Write-Host ""
Write-Host "================ 写入完成（密钥已脱敏） ================" -ForegroundColor Green
Write-Host "  根目录 .env:"
Write-Host "    GEOCODER_MODE                 = $geocoderMode"
Write-Host "    AMAP_API_KEY                  = $(Format-MaskedValue $newBackendKey)"
Write-Host "  前端 frontend/.env.local:"
if ([string]::IsNullOrWhiteSpace($newJsKey)) {
    Write-Host "    (未配置前端 JS Key，地图选点将自动使用内置离线画布)"
} else {
    Write-Host "    VITE_AMAP_JS_KEY              = $(Format-MaskedValue $newJsKey)"
    Write-Host "    VITE_AMAP_SECURITY_PROXY_HOST = $(if ($newProxyHost) { $newProxyHost } else { '未配置' })"
    Write-Host "    VITE_AMAP_JS_SECURITY_CODE    = $(Format-MaskedValue $newSecCode)"
}
Write-Host "========================================================" -ForegroundColor Green
Write-Host "[NEXT] 重启后端（:8080）使 .env 生效；前端 Vite（:5173）刷新或重启后即可生效。"
Write-Host "[TIP]  如需恢复离线 mock 模式，可运行: pwsh -File scripts\configure-amap.ps1 -Reset"
