<div align="center">

<img src="docs/logo.png" width="132" alt="kirizuku">

# kirizuku

A Shizuku manager for Android 11+, forked from [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next).
Keeps `moe.shizuku.privileged.api` and the Shizuku wire protocol, so existing Shizuku apps work as-is.

[![stars](https://img.shields.io/github/stars/kasimeka/kirizuku?style=for-the-badge)](https://github.com/kasimeka/kirizuku/stargazers)
[![release](https://img.shields.io/github/v/release/kasimeka/kirizuku?style=for-the-badge&label=release)](https://github.com/kasimeka/kirizuku/releases/latest)
[![issues](https://img.shields.io/github/issues/kasimeka/kirizuku?style=for-the-badge)](https://github.com/kasimeka/kirizuku/issues)

</div>

Starts via ADB only (Wireless debugging, Loopback, or USB debugging) — no root/system start paths. See [differences from Shizuku-Next](docs/differences-from-shizuku-next.md) for the full list of changes.

## Install

Requires Android 11+. Grab an APK from [Releases](https://github.com/kasimeka/kirizuku/releases).

> Signed with its own key, so it cannot be installed over official Shizuku, thedjchi's fork, or Shizuku-Next. Export your settings, uninstall the old manager, then install kirizuku. Any server started by the old manager stays running until stopped or rebooted.

## Loopback & hiding

Wireless debugging normally stops serving when Wi-Fi disconnects, and most banking/payment apps check whether USB debugging is enabled.

**Loopback** is kirizuku's start method for running over ADB without Wi-Fi or USB debugging — an improvement over upstream's "Without Wi-Fi" method, which turns USB debugging on for every start. Loopback requests wireless debugging so Android brings up `adbd` before checking for a Wi-Fi network, then connects locally while leaving USB debugging off the whole time.

The server is recoverable after Wi-Fi drops. Android turns wireless debugging off when the network goes, which stops `adbd` and the server with it, and Loopback starts the server again by itself, finding `adbd` on the ADB TCP port; that is why it requires TCP mode. That restart works with Wi-Fi switched on but not connected to any network; with Wi-Fi switched off it does not, so leave Wi-Fi on. If wireless debugging is stuck on while `adbd` is down, kirizuku cycles the toggle to recover. When Wi-Fi is connected, Loopback starts the same way as regular wireless debugging. Tested against apps like CIB Pay that refuse to run with USB debugging enabled.

**Hiding** turns off Developer options, USB debugging, wireless debugging, and other configured signals right as a listed app launches (event-driven via `IActivityController`, with no idle polling), keeps them hidden across overlays like biometric prompts, and only restores keys it actually hid.

The debugging toggles on the home screen mirror system settings and warn before an action would kill a running server or close the ADB TCP port.

## `kish` and `kirizuku-api`

- **[kirizuku-api](https://github.com/kasimeka/kirizuku-api):** Kotlin rewrite of the Shizuku API, client, provider, and server. Wire-compatible with upstream Shizuku clients and user services (e.g. Material Files' `Android/data` access), with `newProcess` exposed publicly.
- **`kish`:** replaces `rish`. Works in any terminal app, returns real exit codes, runs single commands like `sudo` (`kish CMD`) or an interactive shell (`kish`), and ships a small `kish.dex` loader that locates kirizuku automatically.

On the app side, unused dependencies (`material-icons-extended`, `material-icons-core`, BouncyCastle, OkHttp, unused AndroidX/RikkaX libs) are stripped out in favor of vendored vector drawables and Android's built-in crypto/HTTP APIs.

## Building

A Nix dev shell pins the toolchain:

```sh
git clone --recurse-submodules https://github.com/kasimeka/kirizuku.git
cd kirizuku
nix develop -c gradle :manager:assembleRelease
```

Run `./scripts/check.sh` for formatting (`ktfmt`, `shfmt`, `shellharden`, `nixfmt`), `shellcheck`, `detekt`, Android lint, unit tests, and the release build.

## Credits

- [RikkaApps/Shizuku](https://github.com/RikkaApps/Shizuku) — original Shizuku, server, and API
- [thedjchi/Shizuku](https://github.com/thedjchi/Shizuku) — fork and wiki
- [rushiranpise/Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) — upstream fork base
- [Shevery](https://github.com/HmnDev-Tech/shevery) & [Nightzuku](https://github.com/kerneldroid/Nightzuku) — ADB module API, WebUI bridge, and catalog
- [ShizuWall](https://github.com/AhmetCanArslan/ShizuWall), [KernelSU-Next](https://github.com/KernelSU-Next/KernelSU-Next), [MMRL](https://github.com/MMRLApp/MMRL)

## License

[GNU General Public License v3.0](LICENSE). Code inherited from Shizuku and Shizuku-Next retains its Apache License 2.0 notices in [NOTICE](NOTICE).
