<#
.SYNOPSIS
  MuMu 模拟器专用演示机联调脚本：按名称严格匹配【小饿外卖-用户端】与【小饿骑手-骑手端】，
  绝不干扰您的 0 号个人模拟器；自动配置 adb reverse（5173/5174/8081）、安装与拉起双端 APK。

.EXAMPLE
  .\android-shell\connect-mumu.ps1 -Install -Launch
#>
param(
    [switch]$Install,
    [switch]$InstallAll,
    [switch]$Launch,
    [string]$UserUrl = "",
    [string]$RiderUrl = "",
    [string]$UserVmName = "小饿外卖-用户端",
    [string]$RiderVmName = "小饿骑手-骑手端"
)

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding  = [System.Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding           = [System.Text.UTF8Encoding]::new($false)
$shellDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$userApk = Join-Path $shellDir 'dist-apk\waimai-user.apk'
$riderApk = Join-Path $shellDir 'dist-apk\waimai-rider.apk'

# 1. 查找 adb.exe（优先使用 MuMu 自带 adb）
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

# 2. 查找 MuMuManager.exe，严格按演示机名称读取正在运行的专属实例（忽略 0 号个人模拟器）
$mumuManager = @(
    "C:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe",
    "C:\Program Files\Netease\MuMuPlayer-12.0\shell\MuMuManager.exe",
    "D:\Program Files\Netease\MuMu\nx_main\MuMuManager.exe"
) | Where-Object { Test-Path $_ } | Select-Object -First 1

$userAddr = $null
$riderAddr = $null
$targets = New-Object System.Collections.Generic.List[string]

if ($mumuManager) {
    $rawInfo = & $mumuManager info -v all 2>$null | Out-String
    if ($rawInfo -and $rawInfo.Trim().StartsWith('{')) {
        $parsed = $rawInfo | ConvertFrom-Json
        foreach ($prop in $parsed.PSObject.Properties) {
            $vm = $prop.Value
            if (-not $vm -or -not $vm.adb_port) { continue }
            if (-not ($vm.is_process_started -eq $true -or $vm.is_android_started -eq $true)) { continue }
            $ip = if ($vm.adb_host_ip) { $vm.adb_host_ip } else { '127.0.0.1' }
            $addr = "${ip}:$($vm.adb_port)"
            if ($vm.name -eq $UserVmName) {
                $userAddr = $addr
                if (-not $targets.Contains($addr)) { $targets.Add($addr) }
                Write-Host ">>> 发现专用用户端模拟器 [$($vm.name) / VM $($vm.index)] -> $addr" -ForegroundColor Cyan
            } elseif ($vm.name -eq $RiderVmName) {
                $riderAddr = $addr
                if (-not $targets.Contains($addr)) { $targets.Add($addr) }
                Write-Host ">>> 发现专用骑手端模拟器 [$($vm.name) / VM $($vm.index)] -> $addr" -ForegroundColor Cyan
            }
        }
    }
}

if ($targets.Count -eq 0) {
    Write-Host "`n❌ 未检测到运行中的专用演示模拟器（[$UserVmName] / [$RiderVmName]）！" -ForegroundColor Red
    Write-Host "请直接运行 .\start-mumu-demo.ps1 或在 MuMu 多开器里启动这两台演示专用模拟器（脚本不会占用您的 0 号主模拟器）。" -ForegroundColor Yellow
    exit 1
}

# 3. 仅连接两台专用演示机
foreach ($t in $targets) {
    & $adb connect $t | Out-Null
}

$onlineAll = @()
$adbOut = & $adb devices
foreach ($line in $adbOut) {
    if ($line -match '^(\S+)\s+device$') {
        $onlineAll += $Matches[1]
    }
}
$devices = @()
foreach ($t in $targets) {
    if ($onlineAll -contains $t) { $devices += $t }
}

if ($devices.Count -eq 0) {
    Write-Host "`n❌ 专用演示模拟器尚未进入可连接状态，请稍等几秒重试。" -ForegroundColor Red
    exit 1
}

Write-Host "`n>>> 已连接 $($devices.Count) 台专用演示设备：$($devices -join ', ')" -ForegroundColor Green

# 4. 建立 adb reverse 端口转发
foreach ($dev in $devices) {
    & $adb -s $dev reverse tcp:5173 tcp:5173 | Out-Null
    & $adb -s $dev reverse tcp:5174 tcp:5174 | Out-Null
    & $adb -s $dev reverse tcp:8081 tcp:8081 | Out-Null
    Write-Host "  [OK] $dev 已建立端口转发：localhost:5173（用户端）、localhost:5174（骑手端）、localhost:8081（后端）" -ForegroundColor Green
}

# 5. 安装 APK 并预授精准定位权限
if ($Install -or $InstallAll) {
    if (-not (Test-Path $userApk) -or -not (Test-Path $riderApk)) {
        throw "未找到 APK 文件，请先运行 .\android-shell\build-apk.ps1 进行编译。"
    }
    if ($InstallAll) {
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
        if ($userAddr -and ($devices -contains $userAddr)) {
            Write-Host ">>> 正在向用户端专用机 ($userAddr) 安装【小饿外卖】..." -ForegroundColor Cyan
            & $adb -s $userAddr install -r $userApk
            & $adb -s $userAddr shell pm grant com.waimai.shell.user android.permission.ACCESS_FINE_LOCATION 2>$null
            & $adb -s $userAddr shell pm grant com.waimai.shell.user android.permission.ACCESS_COARSE_LOCATION 2>$null
        }
        if ($riderAddr -and ($devices -contains $riderAddr)) {
            Write-Host ">>> 正在向骑手端专用机 ($riderAddr) 安装【小饿骑手】..." -ForegroundColor Cyan
            & $adb -s $riderAddr install -r $riderApk
            & $adb -s $riderAddr shell pm grant com.waimai.shell.rider android.permission.ACCESS_FINE_LOCATION 2>$null
            & $adb -s $riderAddr shell pm grant com.waimai.shell.rider android.permission.ACCESS_COARSE_LOCATION 2>$null
        }
    }
}

# 6. 按角色精准拉起对应 APK
if ($Launch) {
    if ($userAddr -and ($devices -contains $userAddr)) {
        $userArgs = @('-s', $userAddr, 'shell', 'am', 'start', '-n', 'com.waimai.shell.user/com.waimai.shell.MainActivity', '--ez', 'reload', 'true')
        if ($UserUrl) { $userArgs += @('--es', 'url', $UserUrl) }
        Write-Host ">>> 在用户端专用机 ($userAddr) 上拉起【小饿外卖】..." -ForegroundColor Cyan
        & $adb @userArgs | Out-Null
    }
    if ($riderAddr -and ($devices -contains $riderAddr)) {
        $riderArgs = @('-s', $riderAddr, 'shell', 'am', 'start', '-n', 'com.waimai.shell.rider/com.waimai.shell.MainActivity', '--ez', 'reload', 'true')
        if ($RiderUrl) { $riderArgs += @('--es', 'url', $RiderUrl) }
        Write-Host ">>> 在骑手端专用机 ($riderAddr) 上拉起【小饿骑手】..." -ForegroundColor Cyan
        & $adb @riderArgs | Out-Null
    }
}

Write-Host "`n🎉 全部就绪！两台专用演示机已连接，您的 0 号个人模拟器保持完全独立不受干扰。" -ForegroundColor Green
