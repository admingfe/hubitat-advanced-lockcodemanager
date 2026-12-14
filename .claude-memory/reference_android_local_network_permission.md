---
name: reference_android_local_network_permission
description: A phone on the same Wi-Fi as the hub can't open it (Chrome ERR_LOCAL_NETWORK_PERMISSION_MISSING); newer Android needs a per-app local network permission
metadata:
  type: reference
---

Newer Android versions block an app from reaching devices on the home network until that app is granted local network access (on the Pixel it is the "Nearby devices" permission in the app's Permissions; there is no separate "Local network" entry). Without it, the Hubitat Elevation app shows "This site can't be reached" for the hub, and Chrome fails with `ERR_LOCAL_NETWORK_PERMISSION_MISSING`, even though the phone is on the same subnet and a PC on the same Wi-Fi can reach the hub.

Found 2026-12-14 while fixing phone presence (Pixel, on the home /22 network, with no VPN). Presence was also stale, from May 2026, which may have the same root cause.

**How to apply:** if a phone can't reach the hub on home Wi-Fi, ask for Chrome's error code before suspecting the router; grant "Nearby devices" to both Chrome and Hubitat Elevation. Fixed it on 2026-12-14; the new app then linked to the existing phone device, with no new device created.

Related: [[reference_hubitat_device_fulljson]]
