<p align="center">
  <strong>English</strong> · <a href="README.ru.md">Русский</a>
</p>

<img src="icon.svg" width="84" alt="Chumpy" />

# Chumpy (custom-build)

Custom fork of **[ChumpyXray/Chumpy](https://github.com/ChumpyXray/Chumpy)** — an Xray VPN client for Android in Material Design 3 Expressive — maintained on the `custom-build` branch (based on upstream `c858a09`, 76 commits ahead of `v0.11.313`).

[![Release](https://img.shields.io/github/v/release/dizofdx/champy?style=flat-square&label=Release)](https://github.com/dizofdx/champy/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?style=flat-square)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF?style=flat-square)](https://kotlinlang.org/)
[![License](https://img.shields.io/github/license/dizofdx/champy?style=flat-square)](LICENSE)

> **Fork notice.** This repository ships custom signed builds with extra features on top of upstream Chumpy. For issues in upstream Chumpy itself, please report them at [ChumpyXray/Chumpy Issues](https://github.com/ChumpyXray/Chumpy/issues). Looking for a native Windows desktop companion? Check out [champy_pc](https://github.com/dizofdx/champy_pc).

<!-- Screenshots: add clean captures (no personal data, subscription URLs, or IPs) -->

## What's Added in `custom-build` (`v0.11.316-custom.1`)

- **Extended adaptive Android widgets (`2×1`, `4×1`, `4×2`):** rebuilt on native `RemoteViews` XML with `SizeF` breakpoints (tested with Smart Launcher), direct `PendingIntent.getForegroundService` launch with a transparent trampoline Activity for permissions/config sync, remaining days & traffic from `subscription-userinfo` (progress bar hidden on unlimited plans), ↓/↑ speed (single immutable snapshot shared across widgets, 2.5 s throttle while screen is on), and ping with manual refresh. The existing `OrbWidget` (`2×2`) is preserved.
- **Unmerged flat config list (`spec #DIR`):** toggle under *Settings → Connection* and in the server list header to display all configs from every subscription and group in a single flat list with source badges, parallel bulk-ping capped at 6 threads, and smooth scrolling.
- **Wi-Fi ↔ cellular auto-switch (`remix #expiemember`):** monitors only physical networks (`NET_CAPABILITY_NOT_VPN`) with 3 s debounce, selectable target servers (including *Do not change*), and safe reset when a selected slot is removed.
- **Quick Settings tile fixes:** crisp monochrome `24×24 dp` vector icons with no clipping, direct `ChumpyVpnService` start from `:core` without cross-process hop, and state sync via `TileService.requestListeningState()`.

## Download & Install

Grab the APK matching your device from [Releases](https://github.com/dizofdx/champy/releases/latest):

| File | Target | Size |
| :--- | :--- | :--- |
| `champy-v0.11.316-custom.1-arm64-v8a-release.apk` | Most modern Android phones & tablets | ~14.98 MB |
| `champy-v0.11.316-custom.1-armeabi-v7a-release.apk` | 32-bit ARM devices | ~15.56 MB |
| `champy-v0.11.316-custom.1-x86_64-release.apk` | Emulators & x86_64 devices | ~15.97 MB |

**Signing details (`v0.11.316-custom.1`)**
- `applicationId`: `slop.miho.chumpy` · `versionCode`: `316` · `minSdk`: `26` · `targetSdk`: `37`
- Signed with a dedicated RSA-4096 release key (v2 + v3), `android:debuggable=false`
- Certificate SHA-256: `96b747b9887248679d30007313680f82f496c19f58badb54d794b9d70abd944f`
- Uninstall official Chumpy or any prior debug build before installing this APK (different signing key).

## Requirements & Building

Requires **Android 8.0 (API 26)+**.

```shell
./gradlew :app:assembleRelease
```

Build numbers increment automatically from `build_number.properties`. Release signing reads `keystore.properties` at the repo root (not committed); without it, Gradle falls back to the debug key.

## Credits & License

- Upstream project: [ChumpyXray/Chumpy](https://github.com/ChumpyXray/Chumpy)
- [Xray-core](https://github.com/XTLS/Xray-core) + [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) — engine
- [v2rayNG](https://github.com/2dust/v2rayNG) — share-link parsers ported from `fmt/` (Apache-2.0)
- [zxing](https://github.com/zxing/zxing) — QR scanning
- [Material Symbols](https://fonts.google.com/material) — icons
- [Twemoji](https://github.com/jdecked/twemoji) — flags (CC-BY 4.0)

License: **MIT** — see [LICENSE](LICENSE).
