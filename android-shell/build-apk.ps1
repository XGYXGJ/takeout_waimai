<#
.SYNOPSIS
  一键编译小饿外卖用户端 & 骑手端两个 Android APK（零侵入 H5 壳子）。
.EXAMPLE
  .\android-shell\build-apk.ps1
#>
$ErrorActionPreference = 'Stop'
$shellDir = Split-Path -Parent $MyInvocation.MyCommand.Path

# 1. 自动寻找 JDK 17 / 21
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    $jdkCandidates = @(
        "C:\Users\$env:USERNAME\.jdks\ms-17.0.17",
        "C:\Users\$env:USERNAME\.jdks\temurin-17",
        "C:\Users\$env:USERNAME\.jdks\ms-21.0.11",
        "C:\Program Files\Android\Android Studio\jbr"
    )
    $foundJdk = $jdkCandidates | Where-Object { Test-Path "$_\bin\java.exe" } | Select-Object -First 1
    if ($foundJdk) { $env:JAVA_HOME = $foundJdk }
}
if (-not $env:JAVA_HOME) {
    throw "未找到 JDK 17+，请设置 JAVA_HOME 或安装 Android Studio。"
}

# 2. 自动寻找 Android SDK 并写入 local.properties
$sdkCandidates = @(
    $env:ANDROID_HOME,
    $env:ANDROID_SDK_ROOT,
    "$env:LOCALAPPDATA\Android\Sdk",
    "D:\Android\Sdk",
    "E:\Android\Sdk"
) | Where-Object { $_ -and (Test-Path $_) }
$sdkDir = $sdkCandidates | Select-Object -First 1
if (-not $sdkDir) {
    throw "未找到 Android SDK，请先打开 Android Studio 确认 SDK 路径。"
}
$env:ANDROID_HOME = $sdkDir
$escapedSdk = $sdkDir.Replace('\', '\\').Replace(':', '\:')
Set-Content -Path (Join-Path $shellDir 'local.properties') -Value "sdk.dir=$escapedSdk" -Encoding ASCII

# 3. 寻找本机缓存的 Gradle 8.13 或全局 gradle
$gradleBat = $null
$cached813 = Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.13-bin" -Recurse -Filter "gradle.bat" -ErrorAction SilentlyContinue | Select-Object -First 1
if ($cached813) {
    $gradleBat = $cached813.FullName
} elseif (Get-Command gradle -ErrorAction SilentlyContinue) {
    $gradleBat = (Get-Command gradle).Source
} else {
    throw "未找到本地 gradle.bat，请使用 Android Studio 打开 android-shell 目录直接 Build APK。"
}

Write-Host ">>> 使用 JDK: $env:JAVA_HOME" -ForegroundColor Cyan
Write-Host ">>> 使用 SDK: $sdkDir" -ForegroundColor Cyan
Write-Host ">>> 开始编译用户端 & 骑手端 APK..." -ForegroundColor Cyan

Push-Location $shellDir
try {
    & $gradleBat assembleUserDebug assembleRiderDebug --no-daemon
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle 编译失败，退出码 $LASTEXITCODE"
    }

    $distDir = Join-Path $shellDir 'dist-apk'
    New-Item -ItemType Directory -Force -Path $distDir | Out-Null
    Copy-Item (Join-Path $shellDir 'app\build\outputs\apk\user\debug\app-user-debug.apk') (Join-Path $distDir 'waimai-user.apk') -Force
    Copy-Item (Join-Path $shellDir 'app\build\outputs\apk\rider\debug\app-rider-debug.apk') (Join-Path $distDir 'waimai-rider.apk') -Force

    Write-Host "`n✅ 编译完成！APK 输出路径：" -ForegroundColor Green
    Get-ChildItem $distDir | ForEach-Object {
        Write-Host ("   - {0}  ({1:N1} KB)" -f $_.FullName, ($_.Length / 1KB)) -ForegroundColor Green
    }
} finally {
    Pop-Location
}
