# hubitat-advanced-lockcodemanager

A Hubitat app (one Groovy file) that schedules lock codes by day and time. It belongs to Going Fast Enough (GFE): keep it separate from Breathing Records.

- **Read first:** [docs/architecture.md](docs/architecture.md) for how it works, [docs/development.md](docs/development.md) for test and deploy.
- **App:** `apps/AdvancedLockCodeManager.groovy`. **Tests:** `tests/run-tests.groovy`, run with `scripts/test.ps1`.
- **Hub:** C-7 at http://192.168.7.147 on the home network. App code id 388. Lock is device 2, "Front Door Lock".
- **This repo is public.** Every file, including `.claude-memory/`, is published on push. Never write a real PIN, a guest's or family member's name, the owner's name, the home's address or building, where the owner keeps his own code or a spare key, or the hub's security settings. Use placeholders in tests and notes ("Guest A", "the owner"). Check new memory notes against this before committing.
- **Never** log, print or display a PIN, including in your own tool output. When reading the lock's `lockCodes` from the hub, mask the `code` values before printing.
- **Live setup (2026-12-11):** this app is the only lock manager (the built-in Lock Code Manager no longer manages the lock). The owner imported 27 codes in place (slots 1 to 27). Settings: slots 1 to 200 (200 is the daily check slot).
- **Never** change a slot the app does not own: only app codes, imported (owned) slots and the check slot. A slot holding a code the app does not manage is never deleted or overwritten, and slots above the range are never touched.
- GitHub account for this repo: `admingfe`. `scripts/bootstrap.ps1` sets a repo-local git credential helper that hands git `gh auth token -u admingfe`, so this repo pushes as admingfe while `jonathan-c213` stays the active gh account everywhere else. Never `gh auth switch`.

## Shipping

`/ship` reads this section:

- **Gates:** `powershell -File scripts\test.ps1` (also the pre-commit hook).
- **Bringing in origin:** rebase is fine; one worker.
- **Deploy:** `powershell -File scripts\deploy.ps1` after the push. It reports the hub's new code version; that number is the deploy check.
- **Hub backups:** `scripts\backup-hub.ps1` downloads a hub backup; `scripts\install-backup-task.ps1` schedules it nightly. Install the task on the workstation only, never on the laptop. It needs the hub login in `C:\github_repos\gfe\hubitat\local.env` on that machine.
