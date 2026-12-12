# Advanced Lock Code Manager (Hubitat)

A private Hubitat app that replaces the built-in Lock Code Manager. It gives each code a schedule by day and time, and has a clearer UI: Active, Inactive, Add/Edit and Log pages.

The hub adds a code to the lock when its window opens and deletes it when the window closes. Every 15 minutes, and after any hub restart, it checks the lock against the schedule and fixes any drift.

| Doc | For |
| --- | --- |
| [docs/spec.md](docs/spec.md) | What it does and why, including the review decisions |
| [docs/architecture.md](docs/architecture.md) | How it works: logic, state, safety rules, what the lock looks like on the hub |
| [docs/development.md](docs/development.md) | Setting up a machine, testing, deploying, first install on the hub |

Quick start on a new machine:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1
powershell -File scripts\test.ps1
powershell -File scripts\deploy.ps1
```

Personal use only. Not published to Hubitat Package Manager.
