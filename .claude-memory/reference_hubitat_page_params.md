---
name: reference-hubitat-page-params
description: "Hubitat calls EVERY page method with the href's params map (even [:]); a page declared with no argument crashes with 'String.call() is applicable for HashMap'"
metadata:
  type: reference
---

On firmware 2.5.0 (C-7), clicking an `href(page: "x", params: [:])` calls `x([:])`. A page method declared `def x()` throws "No signature of method: java.lang.String.call() is applicable for argument types: (java.util.HashMap)", shown as "Unexpected Error" on the page. Hit 2026-12-11 on every nav button except Add code.

**How to apply:** declare every page as `def x(params = null)`. The test "every page accepts the params map" guards it, and deploy.ps1 renders every page on the hub after each deploy via `GET /installedapp/configure/json/<appId>/<page>`.
