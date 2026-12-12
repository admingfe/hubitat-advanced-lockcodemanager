# Checkout-and-go bootstrap for hubitat-advanced-lockcodemanager (Going Fast Enough).
#
# After cloning, run once (safe to re-run any time):
#     powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
#
#   1. Java 11 + Groovy 2.5 for the tests (winget)
#   2. Git hooks: pre-commit runs the tests
#   3. Claude Code project memory -> .claude-memory/, then dev-practices
#   4. local.env check (only needed if hub login is turned on)

[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$repoRoot = (Get-Item (Split-Path -Parent $PSScriptRoot)).FullName
Push-Location $repoRoot
try {
    Write-Host "=== hubitat-advanced-lockcodemanager bootstrap ===" -ForegroundColor Cyan

    Write-Host "[1/4] Java 11 and Groovy 2.5..." -ForegroundColor Cyan
    $jdk = Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-11*" -ErrorAction SilentlyContinue
    if (-not $jdk) {
        winget install --id EclipseAdoptium.Temurin.11.JDK -e --silent --accept-source-agreements --accept-package-agreements
    } else { Write-Host "Java 11: present" }
    $groovy = @("C:\Program Files (x86)\Groovy\bin\groovy.bat", "C:\Program Files\Groovy\bin\groovy.bat") | Where-Object { Test-Path $_ }
    if (-not $groovy) {
        winget install --id Apache.Groovy.2 -e --silent --accept-source-agreements --accept-package-agreements
    } else { Write-Host "Groovy 2.5: present" }

    Write-Host "[2/4] Git hooks..." -ForegroundColor Cyan
    git config core.hooksPath scripts/git-hooks
    if ((git config core.hooksPath) -ne "scripts/git-hooks") { Write-Host "core.hooksPath did not stick." -ForegroundColor Red; exit 1 }
    Write-Host "pre-commit hook active"

    Write-Host "[3/4] Claude Code project memory..." -ForegroundColor Cyan
    $repoMemory = Join-Path $repoRoot ".claude-memory"
    if (-not (Test-Path $repoMemory)) { New-Item -ItemType Directory -Path $repoMemory | Out-Null }
    $projectKey = ($repoRoot -replace '[^A-Za-z0-9]', '-')
    $projectKey = $projectKey.Substring(0, 1).ToLower() + $projectKey.Substring(1)
    $memoryDir = Join-Path $env:USERPROFILE ".claude\projects\$projectKey\memory"
    $item = Get-Item $memoryDir -ErrorAction SilentlyContinue
    if ($item -and $item.LinkType -eq "Junction") {
        Write-Host "memory: already linked -> $($item.Target)"
    } elseif ($item -and (Get-ChildItem $memoryDir -Force | Measure-Object).Count -gt 0) {
        Write-Host "WARNING: $memoryDir already holds files. Move them into .claude-memory\ and re-run." -ForegroundColor Yellow
    } else {
        if ($item) { Remove-Item $memoryDir -Force }
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $memoryDir) | Out-Null
        New-Item -ItemType Junction -Path $memoryDir -Target $repoMemory | Out-Null
        Write-Host "memory: linked $memoryDir -> $repoMemory"
    }
    $devPractices = "C:\github_repos\dev-practices"
    if (-not (Test-Path $devPractices)) {
        git clone https://github.com/jonathan-c213/dev-practices.git $devPractices
    } else {
        git -C $devPractices pull --ff-only --quiet
    }
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $devPractices "scripts\install.ps1")
    if ($LASTEXITCODE -ne 0) { Write-Host "WARNING: dev-practices install failed." -ForegroundColor Yellow }

    Write-Host "[4/4] Hub credentials..." -ForegroundColor Cyan
    if (Test-Path (Join-Path $repoRoot "local.env")) { Write-Host "local.env: present" }
    else { Write-Host "local.env: none (only needed if hub login is turned on; see docs\development.md)" }

    Write-Host "=== bootstrap complete ===" -ForegroundColor Green
    Write-Host "Verify: powershell -File scripts\test.ps1"
} finally {
    Pop-Location
}
