# 本地一键构建与测试脚本（使用 E:\AndroidDev 零侵入便携工具链）
param(
    [switch]$SkipTests,
    [switch]$Release,
    [string]$ProxyHost = "",
    [int]$ProxyPort = 0
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $PSScriptRoot
$DevRoot = "E:\AndroidDev"
$BuildDir = $ProjectRoot

# AGP 与 Windows NDK/CMake 对中文路径不兼容，自动通过纯 ASCII Junction 构建（源码仍在原目录）
if ($ProjectRoot -match '[^\x00-\x7F]') {
    $BuildDir = "$DevRoot\zimujun-link"
    if (-not (Test-Path $BuildDir)) {
        New-Item -ItemType Junction -Path $BuildDir -Target $ProjectRoot | Out-Null
    }
}

$env:JAVA_HOME = "$DevRoot\jdk-17"
$env:ANDROID_HOME = "$DevRoot\sdk"
$env:ANDROID_SDK_ROOT = "$DevRoot\sdk"
$env:PATH = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:PATH"

if (-not (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    throw "未找到便携 JDK 17：$env:JAVA_HOME"
}
if (-not (Test-Path "$env:ANDROID_HOME\platform-tools\adb.exe")) {
    throw "未找到便携 Android SDK：$env:ANDROID_HOME"
}

$GradleArgs = @("--no-daemon", "--stacktrace")
if ($ProxyHost -and $ProxyPort -gt 0) {
    $env:GRADLE_OPTS = "-Dhttp.proxyHost=$ProxyHost -Dhttp.proxyPort=$ProxyPort -Dhttps.proxyHost=$ProxyHost -Dhttps.proxyPort=$ProxyPort"
}

Push-Location $BuildDir
try {
    if (-not $SkipTests) {
        Write-Host "==> 运行单元测试..." -ForegroundColor Cyan
        & ".\gradlew.bat" testDebugUnitTest @GradleArgs
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    $task = if ($Release) { "assembleRelease" } else { "assembleDebug" }
    Write-Host "==> 编译 APK ($task)..." -ForegroundColor Cyan
    & ".\gradlew.bat" $task @GradleArgs
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $apk = if ($Release) {
        "$ProjectRoot\app\build\outputs\apk\release\app-release-unsigned.apk"
    } else {
        "$ProjectRoot\app\build\outputs\apk\debug\app-debug.apk"
    }
    if (Test-Path $apk) {
        $sizeMb = [math]::Round((Get-Item $apk).Length / 1MB, 2)
        Write-Host "==> 构建成功：$apk ($sizeMb MB)" -ForegroundColor Green
    }
} finally {
    Pop-Location
}
