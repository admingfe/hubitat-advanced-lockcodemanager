# Hubitat lock code scheduler spec

Dec 11, 2026 · @Jon

## Goal and scope

A private Hubitat app that replaces the built-in Lock Code Manager with a clearer UI and per-code schedules by day and time. For personal use only, kept in a private GitHub repo.

1. Built from scratch in Groovy, since the built-in Lock Code Manager source is not public.
2. Runs on Jon's Hubitat hub and talks to locks through Hubitat's standard Lock Codes commands.
3. Out of scope: publishing, Hubitat Package Manager listing, multi-user access.

## Features

**UI (tab-style pages)**

1. Active tab: codes currently loaded on the lock, with name, slot and when the window closes.
2. Inactive tab: scheduled codes outside their window, plus disabled codes, with when they next turn on.
3. Add/Edit page: name, PIN, which locks, schedule, enable toggle.
4. Log tab: recent add, delete and failure events per lock.

Hubitat app pages have no native tabs, so these are separate pages linked from a top row of buttons.

**Codes**

1. Each code has a name, PIN, slot number and one or more locks.
2. Modes: Always on, Scheduled, or Disabled.
3. Optional start and end dates for temporary guests.

**Schedules**

1. Days of week (any combination).
2. Start and end time per code, for example Mon to Fri 08:00 to 17:00.
3. Multiple windows per code (for example weekday mornings plus Saturday afternoon).

## How it works on Hubitat

The app adds a code to the lock when its window opens and deletes it when the window closes. The lock itself does no scheduling.

1. The app stores all codes and schedules in its own state, not on the lock.
2. At each window start it calls `setCode(slot, pin, name)` on each assigned lock.
3. At each window end it calls `deleteCode(slot)`.
4. It subscribes to the lock's `codeChanged` events to confirm each change or catch a failure.
5. On hub reboot and every 15 minutes, it compares what should be on the lock with the lock's `lockCodes` attribute and fixes any drift.
6. Uses Hubitat's `schedule()` (cron) and `runOnce()` for timing, in the hub's time zone.

Reference: [Hubitat lock code commands in its public driver examples](https://github.com/hubitat/HubitatPublic/blob/master/examples/drivers/irisKeypadV3.groovy).

## Risks and safeguards

The main risk is a code staying active past its window if the hub is down or the lock misses a command.

| Risk | Safeguard |
| --- | --- |
| Hub offline at window end | Reconcile on reboot; deletes any code outside its window |
| Lock misses a Z-Wave/Zigbee command | Confirm via `codeChanged`; retry up to 3 times, then notify |
| Slot collision with codes set elsewhere | App manages a reserved slot range only |
| Owner locked out by a bug | Keep a permanent master code outside the app's range |
| PINs exposed in logs | Never log PINs; mask in the UI |

Lock: Yale touchscreen deadbolt with a Z-Wave module (YRMZW2-US Z-Wave Plus, or the older AYR202-ZWV-USA), paired securely to a C-7 hub on firmware 2.5.0 and using Hubitat's built-in Generic Z-Wave Lock driver. It holds up to 250 codes. On 2026-12-11 slots 1 to 18 held 4-digit codes set by the built-in Lock Code Manager. Some Yale Z-Wave locks support native schedules, but setting them from Hubitat would need a custom driver, so version 1 uses hub-driven add and delete.

## Build steps with Claude Code

1. Private GitHub repo: `admingfe/hubitat-advanced-lockcodemanager`.
2. Give Claude Code this spec and ask for a single Groovy app file plus a README.
3. In Hubitat: Apps Code, New App, paste the code, Save.
4. Apps, Add User App, pick the new app, select one test lock.
5. Test with a short window (for example 5 minutes from now) and confirm the code is added and removed.
6. Test a hub reboot mid-window and after a window closes.
7. Move remaining locks over and retire the built-in Lock Code Manager for those locks.
8. For updates: edit in the repo with Claude Code, then run `scripts\deploy.ps1`, which runs the tests and pushes the code to the hub. No copy and paste.

## Review decisions (Dec 11, 2026)

These came out of the spec review and are built into version 1.

1. **One command at a time per lock.** Yale Z-Wave locks drop commands sent back to back, and secure (S0) pairing roughly triples the radio traffic per command. The app sends one add or delete, waits for the lock to confirm it, then sends the next.
2. **Overnight windows are allowed.** An end time earlier than the start time means the window ends the next day: Fri 22:00 to 06:00 runs until Saturday 06:00. Start equal to end means all day.
3. **Overlapping windows** for one code simply count as one open period; the code is not deleted and re-added at the seam.
4. **Hub down when a window opens** would lock a guest out. The reconcile on hub restart adds the code as soon as the hub is back.
5. **The 15-minute check reads the hub's cached copy of the lock's codes**, not the lock itself, to save the lock's batteries. A full read of every slot from the lock at 03:30 is optional and off by default: on this lock it means 250 requests, and about an hour of retries when the lock is not answering.
6. **The driver can encrypt `lockCodes`** (driver setting "optEncrypt", currently off). The app decrypts it when needed.
7. **PINs are stored encrypted** in the app's state, because the app status page shows state in plain text. Nothing logs a PIN. The UI shows one only on request (Show PINs on the Active and Inactive pages, which covers the app's codes and the lock's other codes; Show PIN on a code's edit page), because guests often need reminding of their old PIN. Revealed PINs hide again when you leave the page.
8. **Duplicate PINs are refused on save**, both against the app's own codes and against codes already on the lock, because the lock rejects them.
9. **PIN length**: 4 to 8 digits, and the lock's `codeLength` when the driver reports one (this lock does not).
10. **Reserved range defaults to slots 100 to 149**, well clear of the 18 existing codes. The app also deletes only slots it put on the lock itself, so a badly chosen range can never wipe codes set elsewhere.
11. **Failure notifications** go to the notification devices chosen in Settings.
12. **Built-in Lock Code Manager and this app on the same lock**: safe as long as they use different slots. Retire Lock Code Manager per lock when its codes have been moved over.

## Added after first use (Dec 11, 2026)

1. **Show PINs** on the Active and Inactive pages, because guests often need reminding of their PIN.
2. **Notify on use**, per code and off by default: a notice when that code opens the lock, at most once every 10 minutes per code. Notices go to the notification devices in Settings.
3. **Daily lock check** at 03:15. On Dec 11 the lock stopped accepting code changes without any error until its batteries were pulled. The check proves each lock still takes a change and notifies the owner if not. The last slot of the reserved range is kept for it.
4. **Shared schedules.** Most codes are Always on or daytime (friends, contractors, cleaners). A Schedules page holds named schedules; a code picks one in its When dropdown, and changing the schedule updates every code on it. A code can still have custom hours. New codes default to Always on.
5. **A to Z lists.** Active and Inactive list codes by name.
6. **Active means turned on, Inactive means turned off by hand.** A code outside its hours is still Active; its line says when the PIN works. A guest who is not visiting for a while is turned off, which moves them to Inactive and keeps their schedule for when they are turned back on.
7. **Import takes codes over in place.** The lock refuses the same PIN in two slots, so a copy into 100-149 fails and a move leaves a gap where the PIN does not work. Import instead adopts each ticked code in its current slot with its PIN, Always on, and sends nothing to the lock. Remove the lock from the built-in Lock Code Manager first. The owner's own code lives above the reserved range and is never offered.
8. **Save shows its result beside the Save button**, red "Not saved" with the reasons or green "Saved", because the hub keeps the scroll position and a message only at the top went unseen.
9. **Add code is an action on the Active page,** beside Show PINs, not a tab.
10. **Slots:** with this app the only lock manager, the range can start at 1. New codes skip any slot holding a code the app does not manage, and the owner keeps his own code above the last slot.
