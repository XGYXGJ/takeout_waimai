<#
.SYNOPSIS
  答辩四端联动一键启动脚本（两台专用 MuMu 竖屏演示机 + 电脑网页端，绝不干扰 0 号个人模拟器）：
  1. 自动按名称查找并启动【小饿外卖-用户端】和【小饿骑手-骑手端】两台专用模拟器；
  2. 同步两台演示机的模拟 GPS 坐标；
  3. 检查并按需启动四端前端开发服务（5173/5174/5175/5176）与后端（8081）；
  4. 自动配置 adb reverse 端口转发，按需安装并拉起【小饿外卖】和【小饿骑手】APK；
  5. 可选自动在电脑浏览器打开商家端（5175）和管理端（5176）。

.EXAMPLE
  .\start-mumu-demo.ps1 -OpenWeb

.EXAMPLE
  .\start-mumu-demo.ps1 -Install -OpenWeb
#>
param(
    [switch]$Install,
    [switch]$OpenWeb,
    [switch]$SkipFrontend,
    [string]$UserVmName = "小饿外卖-用户端",
    [string]$RiderVmName = "小饿骑手-骑手端"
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

# 0. 按名称精准定位两台专用演示机索引（绝不触碰 0 号个人模拟器）
$allRaw = & $mumu info -v all 2>$null | Out-String
$allVms = $allRaw | ConvertFrom-Json
$userIdx = $null
$riderIdx = $null
foreach ($prop in $allVms.PSObject.Properties) {
    $vm = $prop.Value
    if (-not $vm) { continue }
    if ($vm.name -eq $UserVmName)  { $userIdx = "$($vm.index)" }
    if ($vm.name -eq $RiderVmName) { $riderIdx = "$($vm.index)" }
}
if ($null -eq $userIdx -or $null -eq $riderIdx) {
    throw "未找到专用演示模拟器（需要命名为 [$UserVmName] 和 [$RiderVmName]），已中止以避免误操作您的 0 号个人模拟器。"
}

# 1. 启动并等待两台专用演示模拟器就绪
Write-Host ">>> [1/3] 检查并启动两台专用演示机（VM $userIdx $UserVmName / VM $riderIdx $RiderVmName）..." -ForegroundColor Cyan
& $mumu control -v "$userIdx,$riderIdx" launch | Out-Null

$ready = $false
for ($i = 0; $i -lt 50; $i++) {
    $raw = & $mumu info -v "$userIdx,$riderIdx" 2>$null | Out-String
    if ($raw -and $raw.Trim().StartsWith('{')) {
        $info = $raw | ConvertFrom-Json
        $vUser  = $info.$userIdx
        $vRider = $info.$riderIdx
        if ($vUser -and $vRider -and [bool]$vUser.is_android_started -and [bool]$vRider.is_android_started) {
            $ready = $true
            break
        }
    }
    Start-Sleep -Seconds 2
}
if (-not $ready) {
    Write-Host "(!) 演示模拟器仍在开机中，稍后如未自动连接可再运行一次 .\android-shell\connect-mumu.ps1 -Launch" -ForegroundColor Yellow
} else {
    Write-Host "  [OK] 两台专用演示模拟器均已就绪（未触碰您的 0 号主模拟器）。" -ForegroundColor Green
    # 同步模拟 GPS 至当前阳江市江城区坐标（WGS-84，H5 自动纠偏至高德富和·海岸城/建设路）
    & $mumu control -v $userIdx  tool location -lon 111.937826 -lat 21.880901 | Out-Null
    & $mumu control -v $riderIdx tool location -lon 111.939600 -lat 21.880100 | Out-Null
    Write-Host "  [OK] 已同步两台演示机模拟 GPS 至阳江市江城区（富和·海岸城/建设路周边）。" -ForegroundColor Green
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

# 3. 执行 adb reverse 端口转发并拉起两个 APK（严格限定两台专用演示机）
Write-Host ">>> [3/3] 打通端口转发并拉起【小饿外卖】和【小饿骑手】APK..." -ForegroundColor Cyan
$connectArgs = @{
    Launch      = $true
    UserVmName  = $UserVmName
    RiderVmName = $RiderVmName
}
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
