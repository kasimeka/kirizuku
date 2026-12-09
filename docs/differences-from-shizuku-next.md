# Differences from Shizuku-Next

kirizuku forked from [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) (`v14.0.43-next`). It keeps the `moe.shizuku.privileged.api` package name and the Shizuku wire protocol so existing Shizuku apps keep working without changes.

## Scope & licensing

- **ADB-only:** Root and System start paths are removed; only Wireless debugging, Loopback, and USB debugging remain.
- **Android 11+ (`minSdk 30`):** Legacy Android 6–10 compatibility paths and dead code are removed.
- **License:** Relicensed under `GPL-3.0`; Apache-2.0 notices for inherited Shizuku and Shizuku-Next code are kept in [NOTICE](../NOTICE) and `LICENSES/`.
- **Leaner app chrome:** Removed donation links, Crowdin/non-English string sets, and the contributors wall; replaced launcher icons and branding.

## Startup & Loopback

- **Loopback start method:** Replaces Shizuku-Next's "Without Wi-Fi" toggle with a dedicated start method. Unlike upstream's "Without Wi-Fi" option—which turns USB debugging on for every start—Loopback leaves USB debugging off the entire time, requests wireless debugging so Android brings up `adbd` before checking Wi-Fi, and connects locally. Losing Wi-Fi, disconnected or switched off, interrupts the server, and it recovers by itself: Android turns wireless debugging off, which stops the server, and Loopback restarts it within seconds over the ADB TCP port (default `54321`), so it requires TCP mode and turns it on. A stuck wireless debugging toggle is cycled to recover. When the first `adbd` that answers is gone the moment Loopback stops requesting wireless debugging, the same start requests it again at once, up to ten times, instead of waiting out a timeout or a retry scheduled a minute later.
- **Starts before the unlock:** After a reboot, start on boot brings Shizuku up before the first unlock, from device-encrypted storage, so it's already running when you unlock. With the watchdog on, the same service starts it again if it stops before the unlock, with the watchdog's limit of five starts in twenty minutes; the watchdog takes over at the unlock. A start before the unlock leaves USB debugging on rather than turning it off after starting, since Android turns wireless debugging off without a network before the unlock.
- **Defaults for a phone kept running:** Loopback, start on boot, the watchdog, turning USB debugging off after a start, and ADB without Developer options are on by default. Unattended starts wait until Shizuku has started once, and Developer options are hidden only after that first start, so pairing still works.
- **State-machine startup model:** The device's ADB state (debugging toggles, TCP port, running server) and Loopback's port discovery are modeled as explicit, unit-tested state machines (`AdbEnvironment`, `StartConfigPolicy`, Loopback port search) rather than scattered flags.
- **Upfront about every change:** kirizuku tells you what a change will do before it happens, worked out from the phone's actual state rather than from guesses or the saved start method. The home screen's debugging switches show the system's real settings. Turning one off asks first only when it would really stop Shizuku or disconnect something on ADB's TCP port, and says it in one sentence; turning off Developer options doesn't warn, since it leaves both debugging switches as they are. When the watchdog is on and its restart would switch the same thing back on, the warning ends by saying so, and it stays quiet when the restart wouldn't. Settings that would cut the running server are greyed out with the reason, choosing Loopback says it turns TCP mode on, and a start that has to turn TCP mode on tells you.
- **Safer "ADB without Developer options":** Only keeps the active ADB transport enabled and never turns debugging switches back on unexpectedly.
- **Shorter USB restart command:** After the first start, the server links its starter at `/data/local/tmp/kirizuku`, so subsequent USB starts only need `adb shell /data/local/tmp/kirizuku`.
- **Diagnostics:** Includes the device's current local IP address and surfaces Portable Hotspot incompatibilities.

## Stealth & hiding

- **Event-driven pre-launch hiding:** Uses a hybrid synchronous `IActivityController` hook plus an event-driven watch service (`HidingWatchService`) instead of polling, hiding configured signals right as a listed app launches.
- **Overlay hold & system apps:** Keeps signals hidden across overlays such as biometric prompts, and adds a system-apps filter to hiding lists.
- **Grace through app handoffs:** A listed app's signals stay hidden for a grace after it leaves the front (1 minute by default, 1–30 minutes or off, per app), each app with its own deadline; the watch wakes once at the earliest deadline with an exact alarm, also with the screen off. Hiding's settings live on a Settings page instead of Labs.
- **Clean restore (`putBack`):** Only restores settings that kirizuku actually recorded turning off, never re-enabling switches that were already off.

## Power efficiency & performance

- **`ServerWatchdog`:** Replaced 5-second `ServiceManager` + `pingBinder` polling (96 Binder IPCs/min) and 5-second main-looper heartbeat messages with one-shot `IBinder.linkToDeath` callbacks and a 60-second on-demand hang probe, cutting idle watchdog CPU cycles by >99%.
- **Watchdog alarms & recovery loop:** Replaced Doze-breaking `RTC_WAKEUP` alarms in `WatchdogAlarmReceiver` with non-wakeup `ELAPSED_REALTIME` alarms, and made `WatchdogService`'s recovery loop event-driven so it cancels completely while the server is running.
- **Background services:** Replaced `RingerLockService`'s 300 ms / 1200 ms polling loop with a `BroadcastReceiver` + conflated channel, and dropped `AccessibilityKeepAliveService`'s redundant 60-second heartbeat loop.
- **UI launch & jank:** Removed synchronous shell subprocess calls from `HomeScreen`'s main-thread first composition, coalesced duplicate launch refreshes, and gated off-screen `LabsScreen` and `ModulesScreen` data loads on whether their tab is actually active (halving launch CPU cycles and cutting startup subprocesses by ~80%).

## `kirizuku-api` & `kish`

- **`kirizuku-api`:** Swapped the upstream Shizuku API submodule for [kasimeka/kirizuku-api](https://github.com/kasimeka/kirizuku-api), a Kotlin rewrite of the API, client, provider, and server. Exposes `Shizuku.newProcess` publicly (no reflection needed) and fixes user services such as Material Files' `Android/data` access.
- **`kish`:** Replaces `rish`. Runs in any terminal app, returns real exit codes (including piped commands), supports single commands (`kish CMD`) or an interactive shell (`kish`), and ships a small `kish.dex` loader that locates kirizuku automatically.

## Dependencies & build toolchain

- **Stripped libraries:** Dropped `material-icons-extended` and `material-icons-core` (replaced with vendored vector XMLs), BouncyCastle (-7,234 classes, replaced with pure-JDK `SelfSignedX509`), OkHttp + Okio (-424 classes, replaced with `HttpURLConnection`), and unused AndroidX/RikkaX dependencies.
- **The starter in Rust:** The starter `adb shell` runs is `no_std` Rust with no heap, built for speed (`opt-level = 3`, ThinLTO, `-Z build-std=core`, aborting on panic) and linked against nothing but Android's `libc` and `liblog`. Its output lines, exit codes and the server's command line are unchanged. Each run also leaves one structured `starter_run` record in the shell user's device-encrypted storage (`/data/user_de/0/com.android.shell/kirizuku-starter.jsonl`), so a start before the first unlock is explained in kirizuku's log after it.
- **Strict verification & Nix dev shell:** Pinned toolchain via `flake.nix`, Kotlin/Java/Android lint set to warnings-as-errors, `detekt --all-rules`, `ktfmt`, and `./scripts/check.sh` gating releases.
