---
name: project-lock-user-codes-unresponsive
description: "2026-12-11 the Front Door Lock (Yale, node 0x0A, S0) stopped answering ALL user-code requests (set, get) while lock/unlock still worked; FIXED by pulling the lock batteries"
metadata:
  type: project
---

Evidence (hub log, 2026-12-12 01:40 to 01:57 UTC):
- `setCode(100, ...)` x3 from the app and `setCode(19, ...)` x2 from the device page: no Z-Wave frame came back at all, codes not on the lock, PIN failed at the door.
- `getCodes()` sweep: every slot timed out, including slots 1-18 that hold working codes.
- Radio link healthy: direct route 01 -> 0A, 40 kbps, PER 0; lock/unlock and battery reports normal.

**Resolved 2026-12-12 ~02:00 UTC:** The owner power-cycled the lock (battery pull); the next code read answered every slot in about 0.6 s.

So it was not the app, the slot number, or the PIN. Suspects: the lock/module state (the owner has two modules, YRMZW2-US and AYR202-ZWV-USA; a module swap can leave user-code management broken), or hub firmware 2.5.0.159's Generic Z-Wave Lock driver. If it recurs: battery pull first; then Z-Wave repair/re-include.

**Why:** don't re-debug the app for this; check whether the lock answers user-code requests first.
**How to apply:** read `/logs/past/json` filtered on `dev|2|`, masking `setCode(n, PIN` before printing.
