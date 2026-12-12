---
name: reference_hubitat_button_before_values
description: Hubitat app UI sends a button click before the typed text values, so a Save handler reading settings sees stale fields; defer the save to the next page render
metadata:
  type: reference
---

Clicking a Hubitat app `button` input while the cursor is still in a text or password box makes the hub UI POST `/installedapp/btn` first and `/installedapp/update/json` (the typed values) second. `appButtonHandler` therefore reads the OLD settings, and the page redraw that follows shows the new ones. Seen on firmware 2.5.0.159, 2026-12-11, from the browser network log; looked to the user like "Name is required" with the name filled in.

Fix in this app: Save buttons only set `state.pendingSave`; the page method runs the save at the top of its next render (which comes after update/json), with `runIn(3, "flushPendingSave")` as a backup. Tests simulate the order: button, then settings, then render.

Related: [[reference_hubitat_page_redraws]], [[reference_hubitat_page_params]].
