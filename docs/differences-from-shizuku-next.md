# Differences from Shizuku-Next

kirizuku forked from [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) (`v14.0.43-next`). It keeps the `moe.shizuku.privileged.api` package name and the Shizuku wire protocol so existing Shizuku apps keep working without changes.

## Scope & licensing

- **ADB-first, root optional:** Shizuku starts over Wireless debugging, Loopback or USB debugging, or with root. The System start path is removed.
- **Root with its own permissions:** What an app or an extension may do over ADB says nothing about root: the first use as root asks, in so many words, and the Apps list shows both. Allowing root allows ADB with it, and taking ADB away takes root too. The list of who may use root is kept where only root can write. A start with root needs no debugging, no pairing and no Wi-Fi, and leaves the debugging switches alone. **Drop to shell privileges after starting** has root only start Shizuku, which then has no more than ADB gives it. When root is refused or gone, the start fails and says why, and no other method is tried.
- **Android 11+ (`minSdk 30`):** Legacy Android 6–10 compatibility paths and dead code are removed.
- **License:** Relicensed under `GPL-3.0`; Apache-2.0 notices for inherited Shizuku and Shizuku-Next code are kept in [NOTICE](../NOTICE) and `LICENSES/`.
- **Leaner app chrome:** Removed upstream's donation links, Crowdin and upstream's translations, and the contributors wall; replaced launcher icons and branding. A Sponsor row in Settings links to kirizuku's [GitHub Sponsors](https://github.com/sponsors/kasimeka) instead.
- **Translations:** English, plus a community Simplified Chinese translation kept in step with every string. On Android 13 and later the app's language can be set on its own in Android's settings, and a Language row in Appearance opens that page.

## Startup & Loopback

- **Loopback start method:** Replaces Shizuku-Next's "Without Wi-Fi" toggle with a dedicated start method. Unlike upstream's "Without Wi-Fi" option—which turns USB debugging on for every start—Loopback leaves USB debugging off the entire time, requests wireless debugging so Android brings up `adbd` before checking Wi-Fi, and connects locally. Losing Wi-Fi, disconnected or switched off, interrupts the server, and it recovers by itself: Android turns wireless debugging off, which stops the server, and Loopback restarts it within seconds over the ADB TCP port (default `54321`), so it requires TCP mode and turns it on. A stuck wireless debugging toggle is cycled to recover. When the first `adbd` that answers is gone the moment Loopback stops requesting wireless debugging, the same start requests it again at once, up to ten times, instead of waiting out a timeout or a retry scheduled a minute later.
- **Starts before the unlock:** After a reboot, start on boot brings Shizuku up before the first unlock, from device-encrypted storage, so it's already running when you unlock. With the watchdog on, the same service starts it again if it stops before the unlock, with the watchdog's limit of five failed starts in a row; the watchdog takes over at the unlock. A start before the unlock leaves USB debugging on rather than turning it off after starting, since Android turns wireless debugging off without a network before the unlock.
- **Defaults for a phone kept running:** Loopback, start on boot, the watchdog, turning USB debugging off after a start, and ADB without Developer options are on by default. Unattended starts wait until Shizuku has started once, and Developer options are hidden only after that first start, so pairing still works.
- **State-machine startup model:** The device's ADB state (debugging toggles, TCP port, running server) and Loopback's port discovery are modeled as explicit, unit-tested state machines (`AdbEnvironment`, `StartConfigPolicy`, Loopback port search) rather than scattered flags.
- **Android 17:** Where Android refuses to let kirizuku turn on a debugging switch, the running server does it, then root if it started Shizuku before. With neither, the start waits, asks you to turn on **Wireless debugging**, and goes on by itself. A phone that does not announce its debugging port has its own ports tried instead. System apps can be uninstalled over ADB again, and where Android still refuses, kirizuku shows its reason and offers to disable the app.
- **Upfront about every change:** kirizuku tells you what a change will do before it happens, worked out from the phone's actual state rather than from guesses or the saved start method. The home screen's debugging switches show the system's real settings. Turning one off asks first only when it would really stop Shizuku or disconnect something on ADB's TCP port, and says it in one sentence; turning off Developer options doesn't warn, since it leaves both debugging switches as they are. When the watchdog is on and its restart would switch the same thing back on, the warning ends by saying so, and it stays quiet when the restart wouldn't. Settings that would cut the running server are greyed out with the reason, choosing Loopback says it turns TCP mode on, and a start that has to turn TCP mode on tells you.
- **Safer "ADB without Developer options":** Only keeps the active ADB transport enabled and never turns debugging switches back on unexpectedly.
- **Shorter USB restart command:** After the first start, the server links its starter at `/data/local/tmp/kirizuku`, so subsequent USB starts only need `adb shell /data/local/tmp/kirizuku`.
- **Diagnostics:** Includes the device's current local IP address and surfaces Portable Hotspot incompatibilities.

## Stealth & hiding

- **Event-driven hiding:** Temporarily disables the actual system feature (Developer options, USB debugging, wireless debugging, accessibility services, VPN, etc.) while a listed app is active, rather than spoofing a check, and restores it once you leave. Uses a synchronous `IActivityController` hook on launch plus an event-driven watch (`HidingWatchService`, with an `IProcessObserver` in `HidingActivityWatcherService`) instead of polling.
- **Lists instead of switches:** Each setting hides from exactly the apps on its list, and an empty list puts it back; there is no separate on/off per setting. The six per-setting tiles and widgets are gone, and the Hiding tile and widget pause and resume hiding without touching the lists.
- **Overlay hold & system apps:** Keeps signals hidden across overlays such as biometric prompts, and adds a system-apps filter to hiding lists.
- **Grace through app handoffs:** A listed app's signals stay hidden for a grace after it leaves the front (1 minute by default, 1–30 minutes on a slider or off, per app), each app with its own deadline; the watch wakes once at the earliest deadline with an exact alarm, also with the screen off. A countdown notification lists the held apps and offers "Restore now" and "+1 min". Hiding's settings live on a Settings page instead of the Toolbox.
- **Clean restore (`putBack`):** Only restores settings that kirizuku actually recorded turning off, never re-enabling switches that were already off.

## App access

- **Pause all apps:** One switch on the Apps page holds back every app at once while keeping their grants. Pausing stops the apps' user services, permission requests are answered "denied" without a prompt, and Home shows a card with a Resume button.
- **Users and profiles:** A Settings page chooses which Android users have their apps served: the main user always, work profiles by default, other users and isolated spaces (Private Space, second space, app clones, Secure Folder) only when switched on. Apps in unserved users are excluded from the Apps list and never handed the binder, and multiselect/grant state is keyed by `uid` rather than package name.
- **Server-enforced temporary grants (`13.6+kiri-1.1`):** The permission prompt offers Always allow, Allow once, Allow for 5m, Allow until… (native date and time picker, up to a week), and Deny in a single dialog. Timed leases are enforced inline inside `shizuku_server` using monotonic `elapsedRealtime`, kernel `boot_id`, and a wall-clock bound (immune to clock rollback, invalidated on reboot, never granted the OS `API_V23` runtime permission). Expiry proactively tears down attached clients, user services, and processes with zero idle timers or polling when no timed grants are active.
- **Permissions & health:** Merges the Permissions and Health Check screens into one **Permissions & health** page under Settings → Tools, keeping vendor-specific checks at the bottom and dropping checks already on Home.

## Log & updates

- **One log:** kirizuku keeps one structured log of starts, the watchdog, hiding, pairing, and the server's and starter's own records, capped at 1 MiB and 24 hours. It works before the first unlock, mirrors to logcat under the `kirizuku` tag, and saves or shares as JSON lines. Wi-Fi passwords, network names and pairing codes are never logged.
- **Updates show what changed:** The update card and Settings' update check open a dialog with the release notes of every release since the installed one, and nothing downloads until Update is tapped.
- **Online server upgrades:** Upgrading the kirizuku APK replaces the running `shizuku_server` automatically in milliseconds via detached `setsid libshizuku.so` (flushing `shizuku.json` first so active timed leases survive) with no ADB required. If live replacement ever fails, a build-time server content hash (`assets/server.sha256` + `BuildConfig.SERVER_HASH`) decides whether the server must exit fail-closed for a `MY_PACKAGE_REPLACED` restart or can safely stay running when only the manager UI changed.

## Security

- **ADB transport checks:** Each port kirizuku tries is marked as a wireless debugging port or the classic TCP port, and a wireless debugging port that doesn't start TLS is refused before anything is signed.
- **Pairing secrets:** Pairing wipes its copies of the pairing code and keys from memory as soon as it no longer needs them.
- **Binder trust:** Apps using `kirizuku-api` only hand out or accept the Shizuku binder from root, the shell and themselves, and only attach a binder that really is the Shizuku server's.
- **Server hardening:** Manager-only transactions check the caller before reading anything it sent, and sizes that come from a caller are bounded, so no app can crash the server with one call.
- **APK signer SHA-256 pinning & fail-closed config (`v1.11.0`):** Every granted client and the manager itself are pinned by APK signing certificate SHA-256 (verified with live UID/package ownership on startup and attach); `shizuku.json` is written `0600` and loaded via `O_RDONLY | O_NOFOLLOW` + `fstat`; permission/grant/automation dialogs hide overlays (`HIDE_OVERLAY_WINDOWS` + `filterTouchesWhenObscured`); and static-token automation broadcasts are replaced by a signer-pinned, rate-limited `ControlProvider` (see [docs/automation.md](automation.md)).

## Power efficiency & performance

- **`ServerWatchdog`:** Replaced 5-second `ServiceManager` + `pingBinder` polling (96 Binder IPCs/min) and 5-second main-looper heartbeat messages with one-shot `IBinder.linkToDeath` callbacks and a 60-second on-demand hang probe, cutting idle watchdog CPU cycles by >99%.
- **Watchdog alarms & recovery loop:** Replaced Doze-breaking `RTC_WAKEUP` alarms in `WatchdogAlarmReceiver` with non-wakeup `ELAPSED_REALTIME` alarms, and made `WatchdogService`'s recovery loop event-driven so it cancels completely while the server is running.
- **Background services:** Replaced `RingerLockService`'s 300 ms / 1200 ms polling loop with a `BroadcastReceiver` + conflated channel, and dropped `AccessibilityKeepAliveService`'s redundant 60-second heartbeat loop.
- **UI launch & jank:** Removed synchronous shell subprocess calls from `HomeScreen`'s main-thread first composition, coalesced duplicate launch refreshes, and gated off-screen `ToolboxScreen` data loads on whether their tab is actually active (halving launch CPU cycles and cutting startup subprocesses by ~80%). App labels are read once, off the main thread, and kept for the process, rather than read again every time a list changes.

## `kirizuku-api` & `kish`

- **`kirizuku-api`:** Swapped the upstream Shizuku API submodule for [kasimeka/kirizuku-api](https://github.com/kasimeka/kirizuku-api), a Kotlin rewrite of the API, client, provider, and server. Exposes `Shizuku.newProcess` publicly (no reflection needed), fixes user services such as Material Files' `Android/data` access, and carries the server side of app access (pausing and blocked users) and the shared log format.
- **`kish`:** Replaces `rish`. Runs in any terminal app, returns real exit codes (including piped commands), supports single commands (`kish CMD`) or an interactive shell (`kish`), and ships a small `kish.dex` loader that locates kirizuku automatically. Its natives are written in Rust.

## Dependencies & build toolchain

- **Stripped libraries:** Dropped `material-icons-extended` and `material-icons-core` (replaced with vendored vector XMLs), BouncyCastle (-7,234 classes, replaced with pure-JDK `SelfSignedX509`), OkHttp + Okio (-424 classes, replaced with `HttpURLConnection`), and unused AndroidX/RikkaX dependencies.
- **Kotlin and Rust only:** No Java or C++ is left in kirizuku or `kirizuku-api`. The app is Kotlin 2.5; the starter, pairing and `kish`'s natives are Rust. Pairing uses BoringSSL's own SPAKE2, HKDF and AES-GCM, the same code `adbd` runs, built from source and linked statically, so the native libraries need nothing beyond Android's `libc` and `liblog`.
- **The starter in Rust:** The starter `adb shell` runs is `no_std` Rust with no heap, built for speed (`opt-level = 3`, ThinLTO, `-Z build-std=core`, aborting on panic) and linked against nothing but Android's `libc` and `liblog`. Its output lines, exit codes and the server's command line are unchanged. Each run also leaves one structured `starter_run` record in the shell user's device-encrypted storage (`/data/user_de/0/com.android.shell/kirizuku-starter.jsonl`), so a start before the first unlock is explained in kirizuku's log after it.
- **Strict verification & Nix dev shell:** Pinned toolchain via `flake.nix`, Kotlin/Java/Android lint set to warnings-as-errors, `detekt --all-rules`, `ktfmt`, and `./scripts/check.sh` gating releases.
