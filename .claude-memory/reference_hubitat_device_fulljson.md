---
name: reference_hubitat_device_fulljson
description: GET /device/fullJson/<id> (after hub login) shows each attribute's last-change date and every app using the device; /device/events/<id>/dataTablesJson is 404 on 2.5.3
metadata:
  type: reference
---

To diagnose a device from a script, log in the way `scripts/deploy.ps1` does, then:

- `GET /hub2/devicesList` lists every device with its current states.
- `GET /device/fullJson/<id>` gives `device.currentStates.<attr>.date` (when the value last CHANGED, not last reported), `device.lastActivityTime`, and `appsUsing` (rules that reference it).
- `GET /installedapp/statusJson/<appId>` shows a rule's settings and selected devices.
- `/device/events/<id>/dataTablesJson` answers 404 on firmware 2.5.3.149, so event history is not available this way.

Used 2026-12-13 to show the phones' Mobile App Device presence had not changed in months: a stale `presence.date` while `notificationText` is recent means the hub reaches the phone but the phone's geofence never reports back.
