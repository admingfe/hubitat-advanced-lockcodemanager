# One-off, per machine: moves the GFE Hubitat repos from C:\github_repos\gfe\hubitat-* into
# C:\github_repos\gfe\hubitat\, and the hub login into the shared C:\github_repos\gfe\hubitat\local.env.
#     powershell -ExecutionPolicy Bypass -File C:\github_repos\gfe\hubitat-advanced-lockcodemanager\scripts\move-to-hubitat-folder.ps1
# Safe to run again: repos already moved are skipped. Close VS Code windows open on these repos first,
# or Windows refuses to move the folder. Then reopen VS Code on the new path.

[CmdletBinding()]
param([string]$GfeRoot = "C:\github_repos\gfe")

$ErrorActionPreference = "Stop"
$target = Join-Path $GfeRoot "hubitat"
Set-Location $GfeRoot   # never stand inside a folder we are about to move
New-Item -ItemType Directory -Force $target | Out-Null

$failed = @()
foreach ($repo in Get-ChildItem $GfeRoot -Directory -Filter "hubitat-*") {
    $dest = Join-Path $target $repo.Name
    if (Test-Path $dest) { Write-Host "$($repo.Name): already in hubitat\ AND at the old path; left both alone, check by hand" -ForegroundColor Yellow; $failed += $repo.Name; continue }
    try { Move-Item $repo.FullName $dest; Write-Host "$($repo.Name): moved" -ForegroundColor Green }
    catch { Write-Host "$($repo.Name): could not move ($($_.Exception.Message)). Close any window or terminal open in it and run again." -ForegroundColor Red; $failed += $repo.Name }
}

# The hub login used to live in the lock manager repo. Move it up to the shared file, unless one is already there.
$shared = Join-Path $target "local.env"
$old = Join-Path $target "hubitat-advanced-lockcodemanager\local.env"
if ((Test-Path $old) -and -not (Test-Path $shared) -and (Select-String -Path $old -Pattern '^HUBITAT_USERNAME=.+' -Quiet)) {
    Move-Item $old $shared
    Write-Host "hub login: moved to $shared" -ForegroundColor Green
} elseif (Test-Path $shared) { Write-Host "hub login: $shared" }
else { Write-Host "hub login: none found. Put HUBITAT_USERNAME and HUBITAT_PASSWORD in $shared" -ForegroundColor Yellow }

foreach ($repo in Get-ChildItem $target -Directory -Filter "hubitat-*") {
    Write-Host "=== bootstrap $($repo.Name)"
    # Bring in the scripts that know about the shared local.env (a no-op on an up-to-date clone).
    if (Test-Path (Join-Path $repo.FullName ".git")) { git -C $repo.FullName pull --ff-only --quiet }
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $repo.FullName "scripts\bootstrap.ps1") | Select-Object -Last 3
}

if ($failed) { Write-Host "Not moved: $($failed -join ', ')" -ForegroundColor Red; exit 1 }
Write-Host "Done. Reopen VS Code on the repos under $target." -ForegroundColor Green
