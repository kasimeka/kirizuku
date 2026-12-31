# Automation (`ControlProvider`)

Since `v1.11.0`, kirizuku replaced the legacy static-token broadcast receivers (`START`, `STOP`, `WATCHDOG_ON`, `WATCHDOG_OFF`, `WATCHDOG_TOGGLE`, `WATCHDOG_STATUS`) with an exported `ContentProvider` that authenticates callers via the kernel (`Binder.getCallingUid()`) and a pinned APK signing certificate SHA-256.

## Setup

1. Open **kirizuku → Settings → Intents**.
2. Turn on **Enable automation control**.
3. Tap **Add app** and choose your automation app (e.g. Tasker, MacroDroid, Automate). kirizuku pins both its package name and its current APK signing certificate SHA-256 (up to 32 allowlisted apps).

## Calling `ControlProvider`

- **Authority:** `<package>.control` (for standard builds: `moe.shizuku.privileged.api.control`; for a hidden copy, use the hidden copy's package name).
- **URI:** `content://moe.shizuku.privileged.api.control`
- **Methods:**
  - `start` — start the Shizuku server
  - `stop` — stop the Shizuku server and what needs it, as Stop on Home does, without its question
  - `watchdog_enable` — enable the watchdog
  - `watchdog_disable` — disable the watchdog
  - `watchdog_toggle` — toggle the watchdog
  - `watchdog_status` — returns `watchdog_enabled` (`boolean`) and `running` (`boolean`)
- **Optional replay protection:** pass a unique `nonce` string in the call `Bundle` (`extras.putString("nonce", ...)`). Duplicate nonces from the same caller are rejected for 5 minutes.
- **Rate limit:** 10 calls per 60 seconds per allowlisted caller.
- **Response `Bundle`:** `ok` (`boolean`), and `error` (`string`) on failure (`denied`, `rate_limited`, `replayed_nonce`, `invalid_nonce`, `unknown_method`, and from `stop` `hiding_not_restored`: a setting that hiding changed does not go back, so Shizuku keeps running).

## Migrating Tasker

- **Tasker listening to `SHIZUKU_CHANGED` or using Shizuku API directly:** unchanged (just approve the one-time Shizuku permission re-prompt after upgrading to `v1.11.x` so Tasker's signing certificate is pinned).
- **Tasker tasks that start/stop kirizuku or toggle the watchdog:**
  1. Allowlist **Tasker** in **kirizuku → Settings → Intents**.
  2. Replace **Send Intent** with a **Java Function** action (so the call executes under Tasker's own UID):
     - **Class or Object:** `CONTEXT` → call `getContentResolver()` → store in `cr`
     - **Class or Object:** `Uri` → call `parse("content://moe.shizuku.privileged.api.control")` → store in `uri`
     - **Class or Object:** `cr` → call `call(uri, "start", null, null)` (replace `"start"` with any method above; pass a `Bundle` with `"nonce"` as the 4th argument if you want replay protection).

> Note: running `content call` via a shell action executes as UID `2000` (`shell`), not as Tasker's UID, so it won't match Tasker's allowlist entry. Always invoke `ContentResolver.call` in-process from the allowlisted app.

## Status broadcast (unchanged)

kirizuku still broadcasts `<package>.SHIZUKU_CHANGED` (`moe.shizuku.privileged.api.SHIZUKU_CHANGED`) with integer extra `status` (`1` = running, `0` = stopped) whenever the server state changes.
