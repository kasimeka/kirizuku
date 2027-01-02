<div align="center">

<img src="docs/logo.png" width="132" alt="kirizuku">

# kirizuku

A Shizuku manager for Android 11+, forked from [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next).
Keeps `moe.shizuku.privileged.api` and the Shizuku wire protocol, so existing Shizuku apps work as-is.

[![stars](https://img.shields.io/github/stars/kasimeka/kirizuku?style=for-the-badge)](https://github.com/kasimeka/kirizuku/stargazers)
[![release](https://img.shields.io/github/v/release/kasimeka/kirizuku?style=for-the-badge&label=release)](https://github.com/kasimeka/kirizuku/releases/latest)
[![issues](https://img.shields.io/github/issues/kasimeka/kirizuku?style=for-the-badge)](https://github.com/kasimeka/kirizuku/issues)

</div>

ADB-first: starts over Wireless debugging, Loopback or USB debugging, no root needed. A phone that has root can start it with root instead.

<p align="center">
  <img src="docs/screenshots/home.png" width="24%" alt="Home, with Shizuku running">
  <img src="docs/screenshots/extensions.png" width="24%" alt="Extensions, each with its own switch">
  <img src="docs/screenshots/app-manager.png" width="24%" alt="App manager, with what it can do to apps">
  <img src="docs/screenshots/performance.png" width="24%" alt="Performance and throttling, with Android's and MIUI's performance modes">
</p>

## Install

Requires Android 11+. Grab an APK from [Releases](https://github.com/kasimeka/kirizuku/releases).

> Signed with its own key, so it cannot be installed over official Shizuku, thedjchi's fork, or Shizuku-Next. Export your settings, uninstall the old manager, then install kirizuku. Any server started by the old manager stays running until stopped or rebooted.

## Extensions

kirizuku’s tools are sandboxed **Lua 5.4.9** modules powered by the standalone [kirizuku-extensions-api](https://github.com/kasimeka/kirizuku-extensions-api) library — separate from kirizuku itself, updated independently via GitHub Releases, and completely unloaded when disabled or removed.

| Repository | What it holds |
| --- | --- |
| [kirizuku-extensions](https://github.com/kasimeka/kirizuku-extensions) | The official extensions, most of them built in |
| [kiri-files](https://github.com/kasimeka/kiri-files) | The file manager, built in |
| [kiri-app-manager](https://github.com/kasimeka/kiri-app-manager) | Installs, freezes, limits and uninstalls apps, and changes what they may do, built in |
| [kiri-privacy-manager](https://github.com/kasimeka/kiri-privacy-manager) | Logs what your apps do, tests the ones you don't trust, and locks your phone before you hand it over, built in and off until you turn it on |
| [kiri-screenshot](https://github.com/kasimeka/kiri-screenshot) | Lossless PNG screenshots with the phone's own buttons, instead of MIUI's JPEGs |
| [kiri-work-profile](https://github.com/kasimeka/kiri-work-profile) | The work profile manager: creates, fills, pauses and deletes one, and chooses what crosses between it and your personal apps |

- **Work profiles without a device admin app:** [kiri-work-profile](https://github.com/kasimeka/kiri-work-profile) makes a work profile, or works with the one you have, whichever app made it. Personal apps can then pick work files and photos, and a page shows what work apps can reach. It isn't built in: get it from **Extensions → Manage extensions → Discover extensions**. The built-in Files opens the profile's storage too.
- **Contribute or browse official extensions:** Open a PR against **[kasimeka/kirizuku-extensions](https://github.com/kasimeka/kirizuku-extensions)** to contribute official or optional modules.
- **Publish your own:** Tag a GitHub repository with **`kirizuku-extensions`** (with a root `manifest.lua` or multi-module `index.json`, and `.zip` or `.lua` release assets) so users can discover and install it in-app from **Extensions → Manage extensions → Discover extensions**.
- **Docs & types:** See the [Lua Extension API guide](docs/lua-extensions.md) and [LuaLS type stubs](docs/lua-api/kiri.lua).

## Loopback & hiding

Wireless debugging normally stops serving when Wi-Fi disconnects, and most banking/payment apps check whether USB debugging is enabled.

**Loopback** is kirizuku's start method for running over ADB without Wi-Fi or USB debugging — an improvement over upstream's "Without Wi-Fi" method, which turns USB debugging on for every start. Loopback requests wireless debugging so Android brings up `adbd` before checking for a Wi-Fi network, then connects locally while leaving USB debugging off the whole time.

Losing Wi-Fi interrupts the server, and it recovers by itself. Android turns wireless debugging off when Wi-Fi disconnects or is switched off, which stops `adbd` and the server with it; Loopback then starts the server again within seconds, finding `adbd` on the ADB TCP port, which is why it requires TCP mode. If wireless debugging is stuck on while `adbd` is down, kirizuku cycles the toggle to recover. When Wi-Fi is connected, Loopback starts the same way as regular wireless debugging. Tested against apps like CIB Pay that refuse to run with USB debugging enabled.

**Starting before the unlock:** after a reboot, kirizuku starts Shizuku before you unlock the phone, so it's already running when you do. With the watchdog on, it also starts Shizuku again if it stops before the unlock.

Loopback, start on boot, the watchdog, turning USB debugging off after a start, and ADB without Developer options are on by default. Nothing starts on its own until Shizuku has started once, and Developer options are hidden only after that first start, so pairing still works.

**Hiding** temporarily disables the actual system feature (Developer options, USB debugging, wireless debugging, accessibility services, VPN, etc.) while a listed app is active (event-driven via `IActivityController`, with no idle polling), keeps them hidden across overlays like biometric prompts, and only restores keys it actually turned off. A listed app's signals also stay hidden for a grace after it leaves the screen (1 minute by default, off or up to 30 minutes, per app if you like), so a hop to a UPI app, the browser or a permission dialog doesn't expose debugging when you come back. Hiding has its own page in Settings, right below Wireless debugging, with an optional countdown notification offering "Restore now" and "+1 min".

**Temporary grants & online server upgrades:** The permission prompt offers Always allow, Allow once, Allow for 5m, Allow until… (native time picker, up to 24h), and Deny in a single dialog. Timed grants are enforced directly inside `shizuku_server` using monotonic `elapsedRealtime` and kernel `boot_id` (immune to clock rollback, invalidated on reboot, zero idle timers when none are active). Upgrading the kirizuku APK also replaces the running `shizuku_server` online automatically without needing ADB.

kirizuku tells you upfront what each change will do. The debugging switches on the home screen show the system's real settings, and turning one off asks first only when it would actually stop Shizuku or disconnect something from ADB, in one plain sentence. If the watchdog would turn that switch back on, the warning says so too. Settings that can't work with how Shizuku is running right now are greyed out with the reason, and choosing Loopback tells you it turns TCP mode on.

## `kish` and `kirizuku-api`

- **[kirizuku-api](https://github.com/kasimeka/kirizuku-api):** Kotlin rewrite of the Shizuku API, client, provider, and server. Wire-compatible with upstream Shizuku clients and user services (e.g. Material Files' `Android/data` access), with `newProcess` exposed publicly.
- **`kish`:** replaces `rish`. Works in any terminal app, returns real exit codes, runs single commands like `sudo` (`kish CMD`) or an interactive shell (`kish`), and ships a small `kish.dex` loader that locates kirizuku automatically.

On the app side, unused dependencies (`material-icons-extended`, `material-icons-core`, BouncyCastle, OkHttp, unused AndroidX/RikkaX libs) are stripped out in favor of vendored vector drawables and Android's built-in crypto/HTTP APIs.

## Building

A Nix dev shell pins the toolchain:

```sh
git clone https://github.com/kasimeka/kirizuku.git
cd kirizuku
nix develop -c gradle :manager:assembleRelease
```

The native code is Rust (`manager/src/main/rust`): the starter that `adb shell` runs, and wireless debugging pairing's natives. Both are `no_std` with no heap, on the nightly that `rust-toolchain.toml` pins, built for every ABI by the Android Gradle plugin's CMake build through Corrosion. Pairing calls BoringSSL's own SPAKE2, HKDF and AES-GCM, which its build script builds from the source `flake.nix` pins. Their logger is the `log` crate they share with `kish`, in kirizuku-api (`api/log/src/main/rust`).

Run `./scripts/check.sh` for formatting (`ktfmt`, `rustfmt`, `shfmt`, `shellharden`, `nixfmt`), `shellcheck`, clippy, the Rust host tests, `cargo deny`, `cargo machete`, `detekt`, Android lint, unit tests, and a check that the native code links nothing beyond Android's own libraries.

## Credits

- [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) — original Shizuku, server, and API
- [thedjchi/Shizuku](https://github.com/thedjchi/Shizuku) — fork and wiki
- [rushiranpise/Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) — upstream fork base
- [ShizuWall](https://github.com/AhmetCanArslan/ShizuWall), [KernelSU-Next](https://github.com/KernelSU-Next/KernelSU-Next), [MMRL](https://github.com/MMRLApp/MMRL)

## License

[GNU General Public License v3.0](LICENSE). Code inherited from Shizuku and Shizuku-Next retains its Apache License 2.0 notices in [NOTICE](NOTICE).
