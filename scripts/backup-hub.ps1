# Downloads a fresh backup of the hub's database to this PC and keeps the newest 30.
#     powershell -ExecutionPolicy Bypass -File scripts\backup-hub.ps1 [-Destination D:\HubitatBackups]
#
# Why: the hub keeps its nightly backups on the hub itself, so a dead hub takes its backups with
# it. This copy restores onto a replacement hub (Settings > Backup and Restore > Restore).
# Run nightly by the scheduled task that scripts\install-backup-task.ps1 creates.
#
# GET /hub/backupDB?fileName=latest makes a new backup on the hub and returns it (about 2 MB,
# about 20 s on a C-7). Hub login, if turned on, uses local.env like deploy.ps1.
# Exit code 0 = backup saved; 1 = failed (also written to backup.log in the destination).

[CmdletBinding()]
param(
    [string]$HubHost = "192.168.7.147",
    [string]$Destination = (Join-Path $env:USERPROFILE "HubitatBackups"),
    [int]$Keep = 30
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$base = "http://$HubHost"
New-Item -ItemType Directory -Force -Path $Destination | Out-Null
$logFile = Join-Path $Destination "backup.log"

function Write-Log([string]$msg) {
    $line = "{0:yyyy-MM-dd HH:mm:ss}  {1}" -f (Get-Date), $msg
    Add-Content -Path $logFile -Value $line -Encoding UTF8
    Write-Host $line
}

$partial = Join-Path $Destination "download.partial"
try {
    $session = New-Object Microsoft.PowerShell.Commands.WebRequestSession
    # Hub login: the first local.env with HUBITAT_USERNAME, looking in this repo, then the shared
    # C:\github_repos\gfe\hubitat\local.env, then the old lock manager repo copy (machines not yet moved).
    $localEnv = @((Join-Path $repoRoot "local.env"), (Join-Path (Split-Path -Parent $repoRoot) "local.env"), (Join-Path (Split-Path -Parent $repoRoot) "hubitat-advanced-lockcodemanager\local.env")) |
        Where-Object { (Test-Path $_) -and (Select-String -Path $_ -Pattern '^HUBITAT_USERNAME=.+' -Quiet) } | Select-Object -First 1
    if (-not $localEnv) { $localEnv = Join-Path $repoRoot "local.env" }
    if (Test-Path $localEnv) {
        $vars = @{}
        Get-Content $localEnv | Where-Object { $_ -match '^\s*([A-Z0-9_]+)\s*=\s*(.*)$' } | ForEach-Object { $vars[$Matches[1]] = $Matches[2].Trim() }
        if ($vars["HUBITAT_USERNAME"]) {
            $login = Invoke-WebRequest -UseBasicParsing -WebSession $session -Method Post -Uri "$base/login" -MaximumRedirection 0 `
                -Body @{ username = $vars["HUBITAT_USERNAME"]; password = $vars["HUBITAT_PASSWORD"]; submit = "Login" } -ErrorAction SilentlyContinue
            if (-not $login -or [int]$login.StatusCode -ne 302) { throw "hub login failed; check local.env" }
        }
    }

    $resp = Invoke-WebRequest -UseBasicParsing -WebSession $session -Uri "$base/hub/backupDB?fileName=latest" -OutFile $partial -PassThru -TimeoutSec 600
    $name = $null
    if ("$($resp.Headers['Content-Disposition'])" -match 'filename="?([^";]+)"?') { $name = $Matches[1] }
    if (-not $name) { $name = "hub_{0:yyyy-MM-dd_HHmm}.lzf" -f (Get-Date) }
    $name = $name -replace '[\\/:*?"<>|]', '_'

    # A login page or error comes back as a few KB of HTML; a real backup is an H2 database dump.
    $size = (Get-Item $partial).Length
    $head = [System.Text.Encoding]::ASCII.GetString([System.IO.File]::ReadAllBytes($partial), 0, [Math]::Min(16, $size))
    if ($size -lt 100KB -or $head -notmatch 'H2') { throw "download is not a hub backup ($size bytes)" }

    $target = Join-Path $Destination $name
    Move-Item -Force $partial $target
    Write-Log ("saved {0} ({1:N0} KB)" -f $name, ($size / 1KB))

    Get-ChildItem $Destination -Filter *.lzf | Sort-Object LastWriteTime -Descending | Select-Object -Skip $Keep | Remove-Item -Force
    exit 0
} catch {
    if (Test-Path $partial) { Remove-Item -Force $partial }
    Write-Log "FAILED: $($_.Exception.Message)"
    exit 1
}
