# Creates (or updates) a Windows scheduled task that runs scripts\backup-hub.ps1 every night.
#     powershell -ExecutionPolicy Bypass -File scripts\install-backup-task.ps1 [-Destination D:\HubitatBackups] [-At 4:30am]
#
# Install it on one PC only, one that is on the hub's network and usually on (the maintainer's
# workstation). The task runs as you, only while you are signed in, and catches up after the PC
# was off at the scheduled time. Running this again replaces the task.

[CmdletBinding()]
param(
    [string]$Destination = (Join-Path $env:USERPROFILE "HubitatBackups"),
    [string]$At = "4:30am"
)

$ErrorActionPreference = "Stop"
$script = Join-Path $PSScriptRoot "backup-hub.ps1"
$taskName = "Hubitat hub backup"

$action = New-ScheduledTaskAction -Execute "powershell.exe" `
    -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$script`" -Destination `"$Destination`""
$trigger = New-ScheduledTaskTrigger -Daily -At $At
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 30)
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings `
    -Description "Downloads a Hubitat hub backup to $Destination and keeps the newest 30." -Force | Out-Null

Write-Host "Scheduled '$taskName' daily at $At, saving to $Destination." -ForegroundColor Green
Write-Host "Running it once now to check it works..." -ForegroundColor Cyan
& powershell -NoProfile -ExecutionPolicy Bypass -File $script -Destination $Destination
exit $LASTEXITCODE
