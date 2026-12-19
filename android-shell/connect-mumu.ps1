<#
.SYNOPSIS
  MuMu 模拟器多开一键联调脚本：自动发现已启动的 MuMu 实例、执行 adb connect、
  配置 adb reverse（5173/5174/8081），并支持自动安装与拉起用户端/骑手端 APK。

.EXAMPLE
  # 仅打通所有已开启 MuMu 模拟器的 localhost 端口转发（最常用）
  .\android-shell\connect-mumu.ps1

.EXAMPLE
  # 自动转发端口 + 给模拟器 1 装「小饿外卖」、模拟器 2 装「小饿骑手」并直接打开
  .\android-shell\connect-mumu.ps1 -Install -Launch

.EXAMPLE
  # 每台模拟器都同时安装两个 APK
  .\android-shell\connect-mumu.ps1 -InstallAll

.EXAMPLE
  # 将两个 APK 指向公网 HTTPS（例如 Cloudflare Tunnel）
  .\android-shell\connect-mumu.ps1 -Launch -UserUrl "https://xxx.trycloudflare.com/" -RiderUrl "https://xxx.trycloudflare.com/rider/"
#>
param(
    [switch]$Install,
    [switch]$InstallAll,
    [switch]$Launch,
    [string]$UserUrl = "",
    [string]$RiderUrl = ""
)

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding           = [System.Text.UTF8Encoding]::new($false)
$shellDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$userApk = Join-Path $shellDir 'dist-apk\waimai-user.apk'
$riderApk = Join-Path $shellDir 'dist-apk\waimai-rider.apk'

# 1. 查找 adb.exe（优先使用 MuMu 自带 adb，避免与模拟器协议冲突）
$adbCandidates = @(
    "C:\Program Files\Netease\MuMu\nx_main\adb.exe",
    "C:\Program Files\Netease\MuMuPlayer-12.0\shell\adb.exe",
    "D:\Program Files\Netease\MuMu\nx_main\adb.exe",
    "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
)
$adb = $adbCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $adb) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { $adb = $cmd.Source }
}
if (-not $adb) {
    throw "未找到 adb.exe，请确认已安装 MuMu 模拟器或 Android SDK。"
}

# 2. 查找 MuMuManager.exe，精确读取正在运行的 MuMu 实例端口
$mumuManager = @(
    "C:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe",
    "C:\Program Files\Netease\MuMuPlayer-12.0\shell\MuMuManager.exe",
    "D:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe"
) | Where-Object { Test-Path $_ } | Select-Object -First 1

$targets = New-Object System.Collections.Generic.List[string]
if ($mumuManager) {
    try {
        $rawInfo = & $mumuManager info -v all 2>$null | Out-String
        if ($rawInfo -and $rawInfo.Trim().StartsWith('{')) {
            $parsed = $rawInfo | ConvertFrom-Json
            foreach ($prop in $parsed.PSObject.Properties) {
                $vm = $prop.Value
                if ($vm -and $vm.adb_port -and ($vm.is_process_started -eq $true -or $vm.is_android_started -eq $true)) {
                    $ip = if ($vm.adb_host_ip) { $vm.adb_host_ip } else { '127.0.0.1' }
                    $addr = "${ip}:$($vm.adb_port)"
                    if (-not $targets.Contains($addr)) {
                        $targets.Add($addr)
                        Write-Host ">>> 发现运行中的 MuMu 实例 [$($vm.name)] -> $addr" -ForegroundColor Cyan
                    }
                }
            }
        }
    } catch {
        Write-Host "(!) 解析 MuMuManager 信息失败，将回退到常见端口扫描。" -ForegroundColor Yellow
    }
}

# 若未通过 MuMuManager 发现，扫描 MuMu 12 默认多开端口（16384, 16416, 16448）
if ($targets.Count -eq 0) {
    foreach ($port in @(16384, 16416, 16448, 7555)) {
        $tcp = Test-NetConnection -ComputerName 127.0.0.1 -Port $port -WarningAction SilentlyContinue -InformationLevel Quiet
        if ($tcp) {
            $targets.Add("127.0.0.1:$port")
        }
    }
}

# 3. 执行 adb connect
foreach ($t in $targets) {
    & $adb connect $t | Out-Null
}

# 收集当前在线设备（若 MuMuManager 已精确发现 127.0.0.1:xxxx，则去重忽略同一台虚拟机的 emulator-555x 别名）
$onlineAll = @()
$adbOut = & $adb devices
foreach ($line in $adbOut) {
    if ($line -match '^(\S+)\s+device$') {
        $onlineAll += $Matches[1]
    }
}
$devices = @()
if ($targets.Count -gt 0) {
    foreach ($t in $targets) {
        if ($onlineAll -contains $t) { $devices += $t }
    }
}
if ($devices.Count -eq 0) {
    $devices = $onlineAll
}

if ($devices.Count -eq 0) {
    Write-Host "`n❌ 当前没有检测到在线的 MuMu 模拟器！" -ForegroundColor Red
    Write-Host "请先打开 MuMu 模拟器（单开或双开），等进入安卓桌面后再重新运行本脚本。" -ForegroundColor Yellow
    exit 1
}

Write-Host "`n>>> 已连接 $($devices.Count) 台安卓设备：$($devices -join ', ')" -ForegroundColor Green

# 4. 为每台模拟器配置 adb reverse（使模拟器内 http://localhost:5173/5174 直接直连宿主机，并满足 GPS 定位安全上下文）
foreach ($dev in $devices) {
    & $adb -s $dev reverse tcp:5173 tcp:5173 | Out-Null
    & $adb -s $dev reverse tcp:5174 tcp:5174 | Out-Null
    & $adb -s $dev reverse tcp:8081 tcp:8081 | Out-Null
    Write-Host "  [OK] $dev 已建立端口转发：localhost:5173（用户端）、localhost:5174（骑手端）、localhost:8081（后端）" -ForegroundColor Green
}

# 5. 安装 APK 并预先授予精准定位权限（避免演示时弹出系统权限框打断）
if ($Install -or $InstallAll) {
    if (-not (Test-Path $userApk) -or -not (Test-Path $riderApk)) {
        throw "未找到 APK 文件，请先运行 .\android-shell\build-apk.ps1 进行编译。"
    }
    if ($InstallAll -or $devices.Count -eq 1) {
        foreach ($dev in $devices) {
            Write-Host ">>> 正在向 $dev 安装【小饿外卖】和【小饿骑手】..." -ForegroundColor Cyan
            & $adb -s $dev install -r $userApk
            & $adb -s $dev install -r $riderApk
            & $adb -s $dev shell pm grant com.waimai.shell.user android.permission.ACCESS_FINE_LOCATION 2>$null
            & $adb -s $dev shell pm grant com.waimai.shell.user android.permission.ACCESS_COARSE_LOCATION 2>$null
            & $adb -s $dev shell pm grant com.waimai.shell.rider android.permission.ACCESS_FINE_LOCATION 2>$null
            & $adb -s $dev shell pm grant com.waimai.shell.rider android.permission.ACCESS_COARSE_LOCATION 2>$null
        }
    } else {
        Write-Host ">>> 正在向第 1 台设备 ($($devices[0])) 安装【小饿外卖（用户端）】..." -ForegroundColor Cyan
        & $adb -s $devices[0] install -r $userApk
        & $adb -s $devices[0] shell pm grant com.waimai.shell.user android.permission.ACCESS_FINE_LOCATION 2>$null
        & $adb -s $devices[0] shell pm grant com.waimai.shell.user android.permission.ACCESS_COARSE_LOCATION 2>$null

        Write-Host ">>> 正在向第 2 台设备 ($($devices[1])) 安装【小饿骑手（骑手端）】..." -ForegroundColor Cyan
        & $adb -s $devices[1] install -r $riderApk
        & $adb -s $devices[1] shell pm grant com.waimai.shell.rider android.permission.ACCESS_FINE_LOCATION 2>$null
        & $adb -s $devices[1] shell pm grant com.waimai.shell.rider android.permission.ACCESS_COARSE_LOCATION 2>$null
    }
}

# 6. 启动应用（支持通过 --es url 注入自定义地址）
if ($Launch) {
    $userDev = $devices[0]
    $riderDev = if ($devices.Count -ge 2) { $devices[1] } else { $devices[0] }

    $userArgs = @('-s', $userDev, 'shell', 'am', 'start', '-n', 'com.waimai.shell.user/com.waimai.shell.MainActivity', '--ez', 'reload', 'true')
    if ($UserUrl) { $userArgs += @('--es', 'url', $UserUrl) }
    Write-Host ">>> 在 $userDev 上拉起【小饿外卖】..." -ForegroundColor Cyan
    & $adb @userArgs | Out-Null

    if ($devices.Count -ge 2) {
        $riderArgs = @('-s', $riderDev, 'shell', 'am', 'start', '-n', 'com.waimai.shell.rider/com.waimai.shell.MainActivity', '--ez', 'reload', 'true')
        if ($RiderUrl) { $riderArgs += @('--es', 'url', $RiderUrl) }
        Write-Host ">>> 在 $riderDev 上拉起【小饿骑手】..." -ForegroundColor Cyan
        & $adb @riderArgs | Out-Null
    }
}

Write-Host "`n🎉 全部就绪！现在可以在 MuMu 里直接演示手机端 App，同时用电脑浏览器打开商家端(5175)和管理端(5176)。" -ForegroundColor Green
