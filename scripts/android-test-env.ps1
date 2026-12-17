# BiliMuse 安卓本地测试环境（Windows 入口）。
# 用法：.\scripts\android-test-env.ps1 dev
# 参数原样转发给 scripts/android-test-env.sh。
$ErrorActionPreference = "Stop"

# WSL 的 System32\bash.exe 把磁盘映射到 /mnt/d/...，不认识 D:/... 路径，必须排除。
function Test-GitBash($path) {
    if (-not $path -or -not (Test-Path $path)) { return $false }
    return ($path -notmatch '\\Windows\\System32\\bash\.exe$')
}

$bash = $null

# 1. 从 git 安装位置推导（兼容 scoop / 自定义目录 / 标准安装）
$git = Get-Command git -ErrorAction SilentlyContinue
if ($git) {
    try {
        $execPath = (& $git.Source --exec-path 2>$null | Select-Object -First 1)
        if ($execPath) {
            # <git-root>/mingw64/libexec/git-core -> <git-root>/bin/bash.exe
            $candidate = [System.IO.Path]::GetFullPath((Join-Path $execPath '..\..\..\bin\bash.exe'))
            if (Test-GitBash $candidate) { $bash = $candidate }
        }
    } catch {}
}

# 2. 常见安装位置
if (-not $bash) {
    foreach ($candidate in @(
        "$env:ProgramFiles\Git\bin\bash.exe",
        "$env:LOCALAPPDATA\Programs\Git\bin\bash.exe",
        "C:\Program Files\Git\bin\bash.exe"
    )) {
        if (Test-GitBash $candidate) { $bash = $candidate; break }
    }
}

# 3. PATH 里的 bash（排除 WSL）
if (-not $bash) {
    $command = Get-Command bash -ErrorAction SilentlyContinue
    if ($command -and (Test-GitBash $command.Source)) { $bash = $command.Source }
}

if (-not $bash) {
    Write-Error "找不到 Git Bash（已排除 WSL 的 System32\bash.exe）。请安装 Git for Windows"
    exit 1
}

& $bash ((Join-Path $PSScriptRoot "android-test-env.sh") -replace '\\', '/') @args
exit $LASTEXITCODE
