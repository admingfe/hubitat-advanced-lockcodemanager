# Architecture

## In one paragraph

The app is a single Groovy file, `apps/AdvancedLockCodeManager.groovy`, installed on the Hubitat hub as a user app. It keeps every code and schedule in its own state. Whenever something might have changed (a window boundary, a save, a hub restart, every 15 minutes), it works out which codes *should* be on each lock right now and compares that with what the lock reports in its `lockCodes` attribute. It then queues the adds and deletes needed to close the gap and sends them to the lock one at a time, confirming each. The lock itself does no scheduling.

## Pieces

```
            +--------------------+     setCode / deleteCode      +-----------------+
 timers --->|  sync(reason)      |---- one at a time, per lock -->|  Yale Z-Wave    |
 (window    |   desired vs       |                               |  lock (Generic  |
  edges,    |   lockCodes        |<--- codeChanged, lockCodes ----|  Z-Wave Lock    |
  15 min,   |   -> queue         |      events (confirmation)     |  driver)        |
  restart)  +--------------------+                               +-----------------+
                 ^      |
   pages (UI) ---+      +--> state: codes, queue, inflight, owned, log
```

| Part | Functions | What it does |
| --- | --- | --- |
| Schedule logic (pure) | `isCodeActive`, `windowOpen`, `boundaries`, `nextChange`, `nextTick` | Answers "is this code on at instant T?" and "when does that next change?" in the hub's time zone using `java.time`, so DST is handled by the calendar. No hub calls, fully unit tested. |
| Diff (pure) | `desiredForLock`, `planActions`, `parseLockCodes` | Turns desired codes and the lock's current codes into a list of `set` / `delete` actions inside the reserved slot range. |
| Validation (pure) | `validateCode`, `firstFreeSlot` | Checks a code before it is saved. |
| Sync | `sync`, `tick`, `reconcile`, `systemStartHandler`, `refreshLockCodes` | Runs the diff for every lock, queues actions, and schedules the next `tick` with `runOnce` at the next window edge. |
| Command queue | `enqueue`, `pump`, `confirm`, `retryOrGiveUp`, `checkInflight`, `codeChangedHandler`, `lockCodesHandler` | At most one command in flight per lock. A command is confirmed when the lock's `lockCodes` shows the result. A `failed` event or 45 seconds without confirmation means a retry. After 3 tries the slot is marked failed (`state.failed`), the owner is notified once, the Active page shows FAILED, and the app tries again every 60 minutes until it works. "Retry now" on the Active page, or Done on the app, retries at once. Every sync also clears a command left in flight for more than 90 seconds, so a lost timer cannot block a lock. |
| Notify on use | `codeUsedHandler` | The lock's `lastCodeName` event names the code that opened it. Every use of one of the app's codes goes in the Log; codes with Notify on use (off by default) also send a notice, at most once per code every 10 minutes. Code names must be unique so the notice names the right person. |
| Daily lock check | `dailyHealthCheck`, `runHealthCheck`, `setHealth` | 03:15 each day. Skipped for a lock that confirmed a real change in the last 24 hours. Otherwise puts a random throwaway code in the range's last slot (never given to a code) and deletes it once the lock confirms. If the lock does not take it after 3 tries, the owner is notified once and the Active page shows a red banner with Retry now; a notice follows when it works again. Added after the lock silently stopped taking changes on 2026-12-11. |
| Self-upgrade | `sync` | Deploying code does not re-run `initialize()`. `state.initVersion` differs from `APP_VERSION` after a deploy, so the next sync re-subscribes and re-schedules. |
| UI | `activePage`, `inactivePage`, `editPage`, `schedulesPage`, `scheduleEditPage`, `logPage`, `settingsPage` | Hubitat pages linked from a top row of buttons (Hubitat has no native tabs). Active lists every turned-on code, with whether its PIN works now ("works until 7:00 PM today", "works from 8:00 AM tomorrow"). Inactive lists only codes turned off by hand (for example a guest who is not visiting for a while), each with a Turn on button that keeps its schedule. Both A to Z, ignoring capitals. |
| Shared schedules | `codeWindows`, `schedulesPage`, `saveSchedule`, `deleteSchedule` | A code's When is Always on, a shared schedule, or its own custom hours; turning a code off is a separate switch. A scheduled code with `scheduleId` uses that schedule's windows, so editing the schedule moves every code on it. A missing schedule gives no windows: the code fails closed. A schedule in use cannot be deleted. "Daytime" (Mon-Sun 8:00 AM-7:00 PM) is seeded once. |
| PIN cache | `pinOf`, `PIN_CACHE` | `decrypt()` takes about 0.5 s per call on the C-7, so decrypting every code on every sync made each button take over 10 s with 20 codes (measured 2026-12-11). Decrypted PINs are kept in hub memory only, keyed by ciphertext; it empties when the code is re-saved and refills on the next sync (the 15-minute reconcile or hub start). |
| Delete returns to Active | `deleteFromEditor`, `state.showListInEditor` | Hubitat cannot change page after a button, so after Delete the editor page draws the Active list (with a "Deleted X" notice) until an Add or Edit link opens an editor again. |
| Notify on use matching | `codeUsedHandler` | The lock reports the name stored in the slot, which stays the old name after a rename or import. A use is matched by slot (the lock slot whose stored name equals the reported name), then by code name. |
| Unreadable PIN | `sync`, `warnUnreadable` | If a stored PIN cannot be decrypted, that slot is left as it is on the lock (never deleted) and the owner is told once. |
| Turn on check | `turnOn` | Refuses, with a red notice, when another turned-on code or a code outside the app already uses the same PIN on that lock (the lock would reject it). |
| Deferred Save | `requestSave`, `flushPendingSave` | Save buttons only mark a save pending. The save runs on the page redraw that follows, or from a 3-second timer. See Known limits for why. |

## State

All in the app's `state` (persisted by the hub as JSON, so map keys are strings):

| Key | Shape | Notes |
| --- | --- | --- |
| `codes` | id -> `{id, name, pin, slot, lockIds, mode, scheduleId, notifyOnUse, startDate, endDate, windows}` | `pin` is `encrypt()`ed. `enabled: false` means turned off by hand (Inactive page, never on the lock); codes saved before 0.6.0 used `mode: disabled` for this, and `isTurnedOff` reads both. `mode` is `always` or `scheduled`. A scheduled code has either `scheduleId` or its own `windows`. A window is `{days: ["1".."7"], start: "HH:mm", end: "HH:mm"}`, Monday = 1. |
| `schedules` | id -> `{id, name, windows}` | Shared schedules. Ids are `s1`, `s2`, ... |
| `pendingSave` | `code`, `schedule` or null | A Save clicked but not yet run. |
| `queue` | lockId -> list of `{op, slot, codeId, attempts}` | Waiting commands. |
| `inflight` | lockId -> the one command sent and not yet confirmed | Plus `sentAt`. |
| `owned` | lockId -> slots this app has put on that lock | Only these (plus slots of the app's own codes) are ever deleted. |
| `failed` | lockId -> slot -> `{t, op, codeId, why}` | Slots the lock refused; retried hourly, cleared on success. |
| `health` | lockId -> `{ok, t}` | Result of the last daily check. |
| `lastConfirmed` | lockId -> time | Last time the lock confirmed any change. |
| `useNotified` | codeId -> time | Last use notice per code, for the 10-minute limit. |
| `initVersion` | app version | Which version last ran `initialize()`. |
| `log` | newest-first list of `{t, lock, msg}`, max 100 | Shown on the Log page. Never contains a PIN. |
| `editingId`, `editErrors`, `editSaved`, `editorParamsId` | editor scratch | The editor's inputs are settings named `e_*`. `editorParamsId` stops a re-render from resetting the form. |
| `revealPinId`, `revealPage` | which PINs are shown right now | `revealPage` is the list page (Active or Inactive) whose Show PINs was pressed. Cleared when you go to any other page. |

The app is declared `singleThreaded: true`, so the hub never runs two of its handlers at once and these read-modify-write updates cannot race.

## Safety rules, and where they are enforced

1. **Only the reserved slot range, plus slots taken over by Import, is touched** (`planActions`, default 100 to 149; the live hub uses 1 to 200 with the owner's own code above it). New codes skip any slot holding a code the app does not own (`firstFreeSlot`, `foreignSlots`). Import (`importPage`, `importCodes`) offers only readable codes below the range, adopts each in place (same slot and PIN, Always on, marked owned) and sends nothing to the lock, because the lock rejects a PIN that is already in another slot, so copying would fail and moving would leave a gap. Slots above the range are never offered.
2. **Only slots the app itself set are deleted** (`ownedSlots`). A code someone else put inside the range is left alone.
3. **An unreadable PIN on the lock counts as a match**, so a driver that masks PINs cannot cause endless re-sends.
4. **PINs never appear in logs or notifications, and pages show them only on request.** The Active and Inactive pages each have a Show PINs button that reveals every PIN on that page (the app's codes, and on Active also the lock's other codes, for example the built-in Lock Code Manager's); a code's edit page has its own Show PIN. Either hides again when you leave the page. Tests drive a full failure cycle and the reveal buttons and search every log line for the PIN.
5. **Drift is repaired**: on hub restart and every 15 minutes the full diff runs again, so a missed command or an outage heals itself.

## The lock, as seen on the hub (Dec 11, 2026)

- Device 2, "Front Door Lock", driver Generic Z-Wave Lock, securely paired. Hub: C-7, firmware 2.5.0.159, at 192.168.7.147.
- `lockCodes` is plain JSON, for example `{"11":{"code":"1234","name":"A"}}` (driver setting `optEncrypt` is off). `maxCodes` is 250; there is no `codeLength` attribute.
- Commands: `setCode`, `deleteCode`, `getCodes`, `setCodeLength`, `lock`, `unlock`, `refresh`, `configure`.
- `codeChanged` values seen: `added`. The driver also sends `changed`, `deleted` and `failed`. The app does not rely on the event payload; it re-reads `lockCodes` to confirm.

## Known limits

- The scheduling horizon is 8 days. A code whose next change is further out shows "not within the next week" and is picked up by the daily midnight boundary as it comes into range.
- Hubitat app pages cannot navigate after a button press, so Save shows "Saved" in place.
- Clicking a button while still typing in a text box makes the hub UI send the click (`/installedapp/btn`) before the typed values (`/installedapp/update/json`). A button handler that reads text settings sees the old values, which is why Save is deferred (found 2026-12-11 from the browser's network log).
- The deploy script uses undocumented hub endpoints (see [development.md](development.md)). A firmware update could change them; the script fails loudly if it does.
