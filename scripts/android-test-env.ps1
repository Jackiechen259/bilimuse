# BiliMuse 安卓本地测试环境（Windows 入口）。
# 用法：.\scripts\android-test-env.ps1 dev
# 参数原样转发给 scripts/android-test-env.sh。
$ErrorActionPreference = "Stop"

$bash = $null
$command = Get-Command bash -ErrorAction SilentlyContinue
if ($command) {
    $bash = $command.Source
} else {
    foreach ($candidate in @(
        "$env:ProgramFiles\Git\bin\bash.exe",
        "$env:LOCALAPPDATA\Programs\Git\bin\bash.exe",
        "C:\Program Files\Git\bin\bash.exe"
    )) {
        if (Test-Path $candidate) { $bash = $candidate; break }
    }
}
if (-not $bash) {
    Write-Error "找不到 bash，请安装 Git for Windows"
    exit 1
}

& $bash ((Join-Path $PSScriptRoot "android-test-env.sh") -replace '\\', '/') @args
exit $LASTEXITCODE
