---
name: reference-hubitat-page-redraws
description: "Hubitat redraws a page with the SAME href params after every button/submitOnChange, and can draw the parent page in between: never key editor state on 'another page was drawn'"
metadata:
  type: reference
---

Seen on firmware 2.5.0 (2026-12-11), two bugs from the same cause:
1. editPage([id: new]) is called again after every button press, so loading the editor on each call wiped the form.
2. Resetting the editor whenever another page drew (activePage etc.) broke editing an existing code: the hub draws the parent page (URL `.../activePage/editPage`) while submitting, so edits were wiped before Save.

**Fix that works:** every Add/Edit href carries a one-off marker (`editLink()` -> `[id, n]`); the editor reloads only when `id|n` changes. Tests click links via `app.hrefParams[name]`, exactly as rendered.

**How to apply:** for any per-visit page state in a Hubitat app, put a fresh marker in the href params; never infer "user left the page" from other pages being drawn.

Also: deploying new code does not re-run initialize(); the app compares `state.initVersion` to `APP_VERSION` in sync() and re-initializes itself (proven on the hub: 0.4.0 subscribed to lastCodeName within 15 minutes).
