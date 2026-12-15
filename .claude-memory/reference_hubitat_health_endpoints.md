---
name: reference_hubitat_health_endpoints
description: Hub read endpoints that work on 2.5.3 for a health review (logs, devices, apps, radios, backups); app removal has no endpoint in the UI scripts
metadata:
  type: reference
---

Checked 2026-12-14 on a C-7, firmware 2.5.3.149, with hub login on (POST /login first; see docs/development.md).

Work (JSON unless noted): `/logs/past/json` (about 4 days of log lines, tab-separated), `/hub2/hubData`, `/hub2/devicesList` (tree; `data.lastActivity`, `currentStates`), `/hub2/appsList` (tree; paused/disabled in the name and `disabled`), `/hub2/userAppTypes` and `/hub2/userDeviceTypes` (`usedBy` shows unused custom code), `/hub/zwaveDetails/json` and `/hub/zigbeeDetails/json` (per-node route, PER, lastActivity), `/hub2/localBackups`, `/hub2/networkConfiguration`, `/hub/messages`, `/device/fullJson/<id>` (`appsUsing`). Plain text: `/hub/advanced/freeOSMemory`, `/hub/advanced/databaseSize`, `/hub/advanced/internalTempCelsius`.

404: `/hub2/zwaveInfo`, `/hub2/zigbeeInfo`, `/hub/stats`, `/logs/stats/json`.

Removing an installed app: the delete call is not in the page's scripts, so it was done with the app page's Remove button in Chrome (already logged in). It asks a second time when the app owns child devices, and removes them too.

Git Bash rewrites a leading `/path` argument into `C:/Program Files/Git/path`; prefix `MSYS_NO_PATHCONV=1` when passing hub paths to a PowerShell script.
