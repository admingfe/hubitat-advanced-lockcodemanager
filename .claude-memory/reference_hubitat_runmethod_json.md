---
name: reference_hubitat_runmethod_json
description: Run a device command by script with POST /device/runmethod as JSON {id, method, args:[{value, type}]}; the old form-encoded arg[1]/argType.1 body gives a 500 on 2.5.3
metadata:
  type: reference
---

On firmware 2.5.3.149, after hub login (as in `scripts/deploy.ps1`):

`POST /device/runmethod`, Content-Type `application/json`, body `{"id":248,"method":"deviceNotification","args":[{"value":"text","type":"STRING"}]}`. A good call answers `{"success":true}`.

The older form-encoded body (`id`, `method`, `arg[1]`, `argType.1`) returns HTTP 500 and runs nothing. Verify by reading the attribute back with `/device/fullJson/<id>`.

Used 2026-12-14 to send a test notification to a phone's Mobile App Device. Related: [[reference_hubitat_device_fulljson]]
