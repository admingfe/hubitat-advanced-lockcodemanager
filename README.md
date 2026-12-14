# Advanced Lock Code Manager for Hubitat

A Hubitat app for managing the user codes on a keypad lock, with a schedule for each code. It is an alternative to Hubitat's built-in Lock Code Manager for people who give codes to guests, cleaners, dog walkers or contractors and want each code to work only when it should.

The hub does the scheduling: it adds a code to the lock when the code's hours start and removes it when they end. The lock itself needs no schedule support.

## What it does

- **Schedules per code.** Each code is Always on, follows a shared schedule (for example "Daytime, Mon-Sun 8:00 AM-7:00 PM"), or has its own hours. Overnight hours (10:00 PM to 6:00 AM) work. Optional start and end dates.
- **Shared schedules.** Change a schedule once and every code on it follows.
- **Active and Inactive lists.** Active shows every code that is turned on, green when its PIN works right now and grey when it is outside its hours, with when it next starts or stops working. Turning a code off moves it to Inactive and takes it off the lock; turning it back on restores its schedule. One click each way.
- **Show PINs** when you need to remind a guest of theirs. Hidden again when you leave the page. PINs are stored encrypted and never written to the hub's logs.
- **Notify on use**, per code: a notice when that code unlocks the door, at most once every 10 minutes per code.
- **Import** the codes already on the lock, for example from the built-in Lock Code Manager. Each code is taken over where it is (same slot, same PIN) and nothing is sent to the lock, so no code stops working during the move.
- **Self-checking.**
  - Every 15 minutes, and after a hub restart, it compares the lock with the schedule and fixes any difference.
  - Every change is sent one at a time and confirmed against the lock before the next. Each is tried up to three times, and you are notified if it still fails.
  - A daily check proves the lock still accepts changes. Some locks stop accepting them without any error until their batteries are pulled.
- **Log page** with every change and every unlock by a managed code.

## Safety

- It only ever changes slots it owns: codes it added, codes you imported, and one slot for its daily check. A slot holding a code it does not manage is never deleted or overwritten.
- New codes go in the first free slot of a range you choose. Keep any code you want to manage yourself outside that range.
- If the hub is down when a code's hours end, the code stays on the lock until the hub is back, and is then removed within a minute. If the hub is down when a code's hours start, the code is added when the hub comes back. Keep a code that must never depend on the hub, such as your own, outside the app.

## Requirements and tested hardware

- A Hubitat Elevation hub (developed on a C-7, firmware 2.5).
- A lock using a driver with the Lock Codes capability. Tested with a Yale touchscreen deadbolt (Z-Wave module, S0) on Hubitat's built-in **Generic Z-Wave Lock** driver. Other locks with that capability should work but are untested; please open an issue with what you find.

## Install

**With Hubitat Package Manager (recommended, gives you updates):** in Hubitat Package Manager choose **Install**, then **From a URL**, and paste:
`https://raw.githubusercontent.com/admingfe/hubitat-advanced-lockcodemanager/main/packageManifest.json`
Then continue at step 2 below. HPM offers each new version under **Update**.

**By hand:**

1. In Hubitat, open **Apps code** (under For Developers), click **New App**, then **Import**, and paste:
   `https://raw.githubusercontent.com/admingfe/hubitat-advanced-lockcodemanager/main/apps/AdvancedLockCodeManager.groovy`
   Click **Import**, then **Save**. Or paste the file's contents by hand.
2. Open **Apps**, click **Add User App**, choose **Advanced Lock Code Manager**.
3. In **Settings**, choose your lock(s), choose the slot range for new codes, and pick a notification device if you want notices. Click **Done**.
4. If another app (such as the built-in Lock Code Manager) manages the lock, remove the lock from that app first, then use **Settings > Import codes already on the lock**.
5. Add a test code with hours starting in a few minutes, and watch the Log page show it added and then removed.

To update, open the app's code in **Apps code** and use **Import** again.

## Using it

- **Active:** turned-on codes. Click a code to edit it, **Turn off** to move it to Inactive. **+ Add code** adds a new one.
- **Inactive:** turned-off codes, each with **Turn on**.
- **Schedules:** shared schedules. A schedule in use cannot be deleted.
- **Log:** recent changes and unlocks.
- **Settings:** locks, slot range, notifications, import, and a button to turn on Notify on use for every code.

## Known limits

- Hubitat app pages cannot change page after a button press, so after Delete the editor shows the Active list in place.
- A schedule's next change is planned up to 8 days ahead; anything further out is picked up as it comes into range.
- Built and used on one home's setup. Treat it as a hobby project, not a security product: MIT licence, no warranty.

## For developers

| Doc | For |
| --- | --- |
| [docs/architecture.md](docs/architecture.md) | How it works: logic, state, safety rules, hub quirks found along the way |
| [docs/development.md](docs/development.md) | Local Groovy tests, the deploy script, setting up a Windows machine |
| [docs/spec.md](docs/spec.md) | The original spec and the decisions made since |

The app is one Groovy file, [apps/AdvancedLockCodeManager.groovy](apps/AdvancedLockCodeManager.groovy). The tests in [tests/run-tests.groovy](tests/run-tests.groovy) run locally with Groovy and a stub of the Hubitat sandbox:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\bootstrap.ps1   # once per machine: JDK, Groovy, git hooks
powershell -File scripts\test.ps1
powershell -File scripts\deploy.ps1                              # tests, then upload to the hub and smoke-check the pages
```

The deploy script uses undocumented hub endpoints and is set up for the maintainer's hub; see docs/development.md.

## Questions and feedback

Ask in the [Hubitat Community thread](https://community.hubitat.com/t/release-beta-advanced-lock-code-manager-a-schedule-for-each-lock-code/168138), or open an issue on GitHub.

## Licence

[MIT](LICENSE). Copyright (c) 2026 Going Fast Enough LLC.
