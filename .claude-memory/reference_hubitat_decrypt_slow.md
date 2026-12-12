---
name: reference_hubitat_decrypt_slow
description: Hubitat decrypt() costs ~0.5 s per call on the C-7; never decrypt in a loop on a hot path, cache in a @Field static map
metadata:
  type: reference
---

On the C-7 (firmware 2.5.0.159) `decrypt()` measured about 0.56 s per call (20 decrypts = 11.3 s, 2026-12-11), and `encrypt()` is similar (import took ~0.55 s per code). The app is `singleThreaded`, so a slow handler also delays lock `codeChanged` events, which made Turn off feel like it took 14 s.

Fix used: `@Field static final Map PIN_CACHE = new ConcurrentHashMap()` keyed by ciphertext, read through `pinOf()`. Memory only, never state or logs. Tests count `decrypt` calls in the stub.

Also: an app method named `notifyAll()` (or `wait`, `notify`) fails to compile because it clashes with `java.lang.Object`.

Related: [[reference_hubitat_button_before_values]].
