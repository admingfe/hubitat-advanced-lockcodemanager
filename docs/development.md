# Development

## Set up a machine

```powershell
gh auth login   # once per machine, as admingfe; then: gh auth switch -u jonathan-c213
gh repo clone admingfe/hubitat-advanced-lockcodemanager C:\github_repos\gfe\hubitat\hubitat-advanced-lockcodemanager
cd C:\github_repos\gfe\hubitat\hubitat-advanced-lockcodemanager
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
```

The repo belongs to the `admingfe` GitHub account. Keep `jonathan-c213` as the active gh account; bootstrap gives this repo its own git credential helper that uses admingfe's gh token, so nothing else on the machine changes. If the clone itself fails, run `gh auth switch -u admingfe`, clone, then switch back.

`bootstrap.ps1` is safe to run again at any time. It:

1. Installs Java 11 (Eclipse Temurin) and Groovy 2.5 with winget if they are missing. Groovy 2.5 is the closest current release to the Groovy 2.4 the hub runs, so code that passes here does not use newer syntax the hub would reject.
2. Points git at `scripts/git-hooks`, whose pre-commit hook runs the tests, and sets this repo to push as admingfe.
3. Links Claude Code's project memory to `.claude-memory/` and installs the shared dev-practices.
4. Checks for `local.env` (only needed if hub login is turned on).

The PC must be on the same network as the hub (192.168.7.147) to deploy. Tests do not need the hub.

## Everyday loop

| Step | Command |
| --- | --- |
| Run tests | `powershell -File scripts\test.ps1` |
| Deploy to the hub | `powershell -File scripts\deploy.ps1` (runs the tests first) |
| Commit | `git commit` (the hook runs the tests; a red test blocks the commit) |

Deploying replaces the app's code on the hub. It does not touch the installed app's settings, codes or schedules; the new code runs from the app's next event.

## Tests

`tests/run-tests.groovy` loads the app file on a stub of the Hubitat app sandbox (`HubitatAppBase`) and runs plain `assert` tests. A `FakeLock` stands in for the Generic Z-Wave Lock driver: it records commands and, unless told otherwise, updates its codes and fires `codeChanged` the way the real driver does.

- `persist()` round-trips `state` through JSON after each step, because the hub does that between executions (integer map keys come back as strings). Call it in new tests after every handler call.
- Time is fixed with `app.clock`; tests use Los Angeles time and Monday 2027-01-04.
- Set `TEST_TRACE=1` to print stack traces for failures.

Add a test for every bug before fixing it.

## Deploying: how it works

`scripts/deploy.ps1` uses the hub's own web endpoints, the same ones Hubitat Package Manager uses. Hubitat does not document them:

| Call | Purpose |
| --- | --- |
| `GET /hub2/userAppTypes` | Find our app code by name and namespace (`gfe`). Currently id 388. |
| `GET /app/ajax/code?id=N` | Read the current version number. |
| `POST /app/ajax/update` (id, version, source) | Replace the code. The hub compiles it and returns `status` and the new `version`, or an error message if it does not compile. |
| `POST /app/save` | Create the app code the first time. |
| `GET /installedapp/configure/json/<appId>/<page>` | After each deploy, render the read-only pages of every installed copy; the deploy fails if one errors. |

It talks plain HTTP: the hub has no trusted certificate, and the traffic stays on the local network.

**Moving an older machine:** clones made before 2026-12-17 sit at `C:\github_repos\gfe\hubitat-*`. Run `git -C C:\github_repos\gfe\hubitat-advanced-lockcodemanager pull` and then `powershell -ExecutionPolicy Bypass -File C:\github_repos\gfe\hubitat-advanced-lockcodemanager\scripts\move-to-hubitat-folder.ps1`: it moves all four repos and the hub login into `C:\github_repos\gfe\hubitat\`.

**Hub login:** the hub has security turned on. Every script reads the login from the first `local.env` that has `HUBITAT_USERNAME`: this repo's, then the shared `C:\github_repos\gfe\hubitat\local.env` (the parent folder, one hub login for all four Hubitat repos), then the old `..\hubitat-advanced-lockcodemanager\local.env` on machines not yet moved. All are outside git. Format:

```
HUBITAT_USERNAME=...
HUBITAT_PASSWORD=...
```

Login is a `POST /login` (username, password). The hub answers 302 and sets a `HUBSESSION` cookie when the login is good, and 200 with the login form again when it is not; the script stops with "Hub login failed" on a 200.

This repo's `local.env` is separate from `C:\github_repos\gfe\local.env`, which belongs to the dashboard. The two share no credentials.

## Off-hub backups

The hub keeps its nightly backups on the hub, so a dead hub loses them too. `scripts/backup-hub.ps1` calls `GET /hub/backupDB?fileName=latest`, which makes a fresh backup and returns it (about 2 MB, about 20 s). It checks the file really is a backup (an H2 database dump, not a login page), saves it under `%USERPROFILE%\HubitatBackups` by default, keeps the newest 30, and writes each result to `backup.log` there. Exit code 1 means it failed.

`scripts/install-backup-task.ps1` registers the Windows scheduled task "Hubitat hub backup" (daily 4:30 AM, catches up if the PC was off) and runs it once. Install it on one always-on PC on the hub's network. To restore: Settings > Backup and Restore > Restore on the new hub.

## Releasing a version (Hubitat Package Manager)

`packageManifest.json` and `repository.json` in the repo root describe the app to Hubitat Package Manager (HPM). HPM offers users an update only when the manifest's `version` changes, so when you change `APP_VERSION`, change `version`, `dateReleased` and `releaseNotes` in `packageManifest.json` in the same commit. A test fails if the manifest's version, name or download link does not match the app. Never change the app `id` in the manifest; HPM uses it to recognise installed copies.

## First install on the hub (one time)

1. Hubitat: Apps, Add User App, Advanced Lock Code Manager.
2. Settings: choose the Front Door Lock, set the slot range (the live hub uses 1 to 200; the default 100 to 149 is safe while another lock manager still uses low slots), pick a notification device. Done. To move codes from another lock manager, remove the lock from it first, then use Settings > Import.
3. Add a test code with a window starting 5 minutes from now and 5 minutes long. Watch the Log page: "Added" then "Deleted".
4. Reboot the hub during a window, and again after one closes; confirm the code is restored or removed within a minute of the hub coming back.

## Rules for changes

- Never log a PIN. Pass names and slots only to `addLog`, `logDebug` and `notifyOwner`. Pages show a PIN only behind the Show PIN(s) buttons.
- Keep schedule and diff logic in plain functions with no hub calls, so they stay testable.
- Stay inside Groovy 2.4: no lambdas (`->` in Java style), no `var`, no `!in`, no `?.[]`.
- Anything that can delete a code must go through `planActions`, which enforces the reserved range and slot ownership.
