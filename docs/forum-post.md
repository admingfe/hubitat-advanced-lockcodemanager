# Hubitat Community forum drafts

The release post for community.hubitat.com, kept here so a later release post can start from it.

## 1. Release thread

Category: **Custom Apps and Drivers**. Tags: `locks`, `community-app`.

**Title:** [RELEASE - BETA] Advanced Lock Code Manager: a schedule for each lock code

**Body:**

I wanted lock codes that only work when they should: the cleaner on weekday daytimes, the dog walker at lunchtime, a guest from Friday to Sunday. The built-in Lock Code Manager handles dates but not repeating hours, and the usual answer here has been Rule Machine. So I wrote an app for it, and it now runs all the codes on my front door.

The hub does the scheduling. It adds a code to the lock when that code's hours start and removes it when they end, so the lock needs no schedule support of its own.

**What it does**

- Each code is Always on, follows a shared schedule (for example "Daytime, Mon-Sun 8:00 AM-7:00 PM"), or has its own hours. Overnight hours work. Optional start and end dates.
- Shared schedules: change the schedule once and every code on it follows.
- Active and Inactive lists. Green means the PIN works right now, grey means it is outside its hours, with when it next starts or stops. One click turns a code off (it leaves the lock) or back on.
- Notify on use, per code.
- Import the codes already on your lock, for example from Lock Code Manager. Each code is taken over in place (same slot, same PIN) and nothing is sent to the lock, so no code stops working during the move.
- Checks itself every 15 minutes and after a reboot, sends changes one at a time and confirms each against the lock, and runs a daily check that the lock still accepts changes.

**Safety**

- It only changes slots it owns. A slot holding a code it does not manage is never deleted or overwritten.
- Keep your own code outside the app's slot range, so it never depends on the hub.

**Tested on** a C-7 on firmware 2.5 with a Yale touchscreen deadbolt (Z-Wave, S0) on the built-in Generic Z-Wave Lock driver. Other locks with the Lock Codes capability should work but are untested. That is why this is a beta: if you try it on another lock, please post what you find.

**Install**

- Hubitat Package Manager: Install > From a URL, and paste
  `https://raw.githubusercontent.com/admingfe/hubitat-advanced-lockcodemanager/main/packageManifest.json`
- Or by hand: Apps code > New App > Import, and paste
  `https://raw.githubusercontent.com/admingfe/hubitat-advanced-lockcodemanager/main/apps/AdvancedLockCodeManager.groovy`

Then Apps > Add User App > Advanced Lock Code Manager. If another app manages the lock, remove the lock from it first, then use Settings > Import.

Code, docs and issues: https://github.com/admingfe/hubitat-advanced-lockcodemanager (MIT licence).

Posted 2026-12-14: https://community.hubitat.com/t/release-beta-advanced-lock-code-manager-a-schedule-for-each-lock-code/168138

Replies to the older threads that asked for this were planned, but those threads are closed to replies.
