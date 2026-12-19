# Windows PowerShell 一键启动后端（自动识别本机 JDK 17 与 Maven，自动加载 .env）
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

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

$mvn = $null
$cmdMvn = Get-Command mvn -ErrorAction SilentlyContinue
if ($cmdMvn) {
    $mvn = $cmdMvn.Source
} else {
    $mvnCandidates = @(
        "E:\IDEA\Java Web\apache-maven-3.9.9\bin\mvn.cmd",
        "D:\apache-maven-3.9.9\bin\mvn.cmd",
        "C:\Program Files\Apache\maven\bin\mvn.cmd"
    )
    $mvn = $mvnCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
}
if (-not $mvn) {
    throw "未找到 mvn 命令，请安装 Maven 或在 IDEA 中启动 WaimaiApplication。"
}

Write-Host ">>> 使用 JDK: $env:JAVA_HOME" -ForegroundColor Cyan
Write-Host ">>> 使用 Maven: $mvn" -ForegroundColor Cyan
& $mvn -f "$PSScriptRoot\pom.xml" -pl waimai-server spring-boot:run
