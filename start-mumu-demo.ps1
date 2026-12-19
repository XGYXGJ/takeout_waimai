<#
.SYNOPSIS
  答辩四端联动一键启动脚本（两台 MuMu 竖屏模拟器 + 电脑网页端）：
  1. 自动启动并等待两台 MuMu 模拟器（VM 0 用户端 + VM 1 骑手端）进入桌面；
  2. 检查并按需启动四端前端开发服务（5173/5174/5175/5176）；
  3. 自动配置 adb reverse 端口转发（支持 GPS 模拟定位），按需安装并拉起【小饿外卖】和【小饿骑手】APK；
  4. 可选自动在电脑浏览器打开商家端（5175）和管理端（5176）。

.EXAMPLE
  # 平时演示直接跑这一条即可（后端请保持在 IDE 或 start-backend.ps1 启动）
  .\start-mumu-demo.ps1

.EXAMPLE
  # 同时在电脑默认浏览器打开商家端和管理端，并强制重新覆盖安装 APK
  .\start-mumu-demo.ps1 -Install -OpenWeb
#>
param(
    [switch]$Install,
    [switch]$OpenWeb,
    [switch]$SkipFrontend
)

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding           = [System.Text.UTF8Encoding]::new($false)
$root = $PSScriptRoot
$mumu = @(
    "C:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe",
    "C:\Program Files\Netease\MuMuPlayer-12.0\shell\MuMuManager.exe",
    "D:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe"
) | Where-Object { Test-Path $_ } | Select-Object -First 1

if (-not $mumu) {
    throw "未找到 MuMuManager.exe，请确认已安装 MuMu 模拟器。"
}

function Test-LocalPort([int]$Port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $iar = $client.BeginConnect('127.0.0.1', $Port, $null, $null)
        $ok = $iar.AsyncWaitHandle.WaitOne(300, $false)
        if ($ok) { $client.EndConnect($iar); return $true }
        return $false
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

# 1. 启动并等待两台 MuMu 模拟器就绪
Write-Host ">>> [1/3] 检查并启动两台 MuMu 模拟器（VM 0 用户端 / VM 1 骑手端）..." -ForegroundColor Cyan
& $mumu control -v 0,1 launch | Out-Null

$ready = $false
for ($i = 0; $i -lt 45; $i++) {
    $raw = & $mumu info -v 0,1 2>$null | Out-String
    if ($raw -and $raw.Trim().StartsWith('{')) {
        $info = $raw | ConvertFrom-Json
        if ([bool]$info.'0'.is_android_started -and [bool]$info.'1'.is_android_started) {
            $ready = $true
            break
        }
    }
    Start-Sleep -Seconds 2
}
if (-not $ready) {
    Write-Host "(!) 模拟器仍在开机中，稍后如未自动连接可再运行一次 .\android-shell\connect-mumu.ps1 -Launch" -ForegroundColor Yellow
} else {
    Write-Host "  [OK] 两台 MuMu 模拟器均已就绪。" -ForegroundColor Green
    # 同步模拟 GPS 至当前阳江市江城区坐标（WGS-84，H5 会自动纠偏至高德富和·海岸城/建设路）
    & $mumu control -v 0 tool location -lon 111.937826 -lat 21.880901 | Out-Null
    & $mumu control -v 1 tool location -lon 111.939600 -lat 21.880100 | Out-Null
    Write-Host "  [OK] 已同步两台 MuMu 模拟 GPS 至阳江市江城区（富和·海岸城/建设路周边）。" -ForegroundColor Green
}

# 2. 按需拉起四端前端 Vite 服务（独立窗口，关闭本脚本不会中断）
if (-not $SkipFrontend) {
    Write-Host ">>> [2/3] 检查四端前端服务（5173 / 5174 / 5175 / 5176）..." -ForegroundColor Cyan
    $webDir = Join-Path $root 'waimai-web'
    $apps = @(
        @{ Name = 'user-h5';      Port = 5173; Script = 'dev:user' },
        @{ Name = 'rider-h5';     Port = 5174; Script = 'dev:rider' },
        @{ Name = 'merchant-web'; Port = 5175; Script = 'dev:merchant' },
        @{ Name = 'admin-web';    Port = 5176; Script = 'dev:admin' }
    )
    $startedAny = $false
    foreach ($a in $apps) {
        if (Test-LocalPort $a.Port) {
            Write-Host "  [OK] $($a.Name) 已在运行 (localhost:$($a.Port))" -ForegroundColor Green
        } else {
            Write-Host "  [启动] 正在后台拉起 $($a.Name) (localhost:$($a.Port))..." -ForegroundColor Yellow
            Start-Process -FilePath "cmd.exe" -ArgumentList "/c title waimai-$($a.Name) && cd /d `"$webDir`" && npm run $($a.Script)" -WindowStyle Minimized
            $startedAny = $true
        }
    }
    if ($startedAny) {
        Write-Host "  等待前端 Vite 端口就绪..." -ForegroundColor Gray
        for ($i = 0; $i -lt 20; $i++) {
            if ((Test-LocalPort 5173) -and (Test-LocalPort 5174)) { break }
            Start-Sleep -Milliseconds 600
        }
    }
}

# 3. 执行 adb reverse 端口转发并拉起两个 APK
Write-Host ">>> [3/3] 打通端口转发并拉起【小饿外卖】和【小饿骑手】APK..." -ForegroundColor Cyan
$connectArgs = @{ Launch = $true }
if ($Install) { $connectArgs['Install'] = $true }
& (Join-Path $root 'android-shell\connect-mumu.ps1') @connectArgs

if (-not (Test-LocalPort 8081)) {
    Write-Host ">>> [额外] 检测到后端 8081 未启动，正在后台自动拉起 Spring Boot 后端..." -ForegroundColor Cyan
    $backendScript = Join-Path $root 'start-backend.ps1'
    Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$backendScript`"" -WindowStyle Minimized
    Write-Host "  等待后端 8081 就绪（首次启动约 10~20 秒）..." -ForegroundColor Gray
    $up8081 = $false
    for ($i = 0; $i -lt 45; $i++) {
        if (Test-LocalPort 8081) { $up8081 = $true; break }
        Start-Sleep -Seconds 1
    }
    if ($up8081) {
        Write-Host "  [OK] 后端 8081 已启动就绪！" -ForegroundColor Green
    } else {
        Write-Host "  (!) 后端仍在启动中，请稍候几秒或在后台窗口查看日志。" -ForegroundColor Yellow
    }
} else {
    Write-Host "  [OK] 后端 8081 已在运行。" -ForegroundColor Green
}

if ($OpenWeb) {
    Start-Process "http://localhost:5175"
    Start-Process "http://localhost:5176"
}
