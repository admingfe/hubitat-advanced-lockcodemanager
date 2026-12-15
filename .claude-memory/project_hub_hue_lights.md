---
name: project_hub_hue_lights
description: The hub's Hue setup (2026-12-14) - built-in Hue Bridge Integration (app 195) with event stream, 6 colour bulbs, existing time-of-day light rules in Rule Machine
metadata:
  type: project
---

Read-only spike on the live hub, 2026-12-14, for a possible colour-themes app:

- Hue reaches the hub through the built-in **Hue Bridge Integration** (installed app 195, bridge device 129). CoCoHue is not installed. The bridge device has `connectEventStream`, which only exists on the Hue v2 (CLIP v2) API, so the bridge is a v2 (square) bridge and dynamic scenes and effects are available from its API.
- Colour lights (driver `hueBridgeBulbRGBW`): Hue Go (130), Cone (177), Hue Discover outdoor wall 1 and 2 (175, 176), Bedroom floor left and right (200, 201). Everything else is Lutron (35 dimmers, 7 switches), not colour.
- The bulbs offer `setEffect(number)`, `setNextEffect` and `setPreviousEffect` and an `effect` attribute (currently "none"), but no effect list was visible in fullJson, so which effects each bulb supports is still unknown.
- Existing lighting rules in Rule Machine: "Stairs lights 0..6" (a time-of-day ladder from before sunset to late night), "Xmas tree on", and the Goodnight / Sleepytime / gamingtime / TV Time scenes that already drive the Hue bulbs.
- A custom app talking to the bridge directly would need its own bridge app key (one press of the bridge link button); it cannot read app 195's stored key.

**How to apply:** start any lighting app design from this list, and check the stairs and scene rules for overlap before scheduling the same lights.
