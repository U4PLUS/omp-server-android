<p align="center">
  <a href="README.md"><img src="https://img.shields.io/badge/%E4%B8%AD%E6%96%87-Switch%20language-ECE6F0?style=for-the-badge" alt="中文"></a>
  <a href="README.en.md"><img src="https://img.shields.io/badge/English-Current%20language-6750A4?style=for-the-badge" alt="English"></a>
</p>

# open.mp Server (Android) — Full Port

A complete open-source project for running an **open.mp 1.5.8** server on an **Android phone**: the open.mp core source, the Android app source (Kotlin), the Pawn compiler source, packaging scripts, and a UTF-8 nickname support patch.

## Features

- open.mp 1.5.8 server core (arm64, runs natively via exec, 22 official components)
- **UTF-8 nickname support**: server-side connection validation allows non-ASCII UTF-8 bytes (`open.mp/Server/Source/player_pool.hpp`)
- Automatic restart after crashes (can be toggled; distinguishes manual stops) and background keep-alive guidance (battery optimization whitelist)
- Server log: writes to `server_log.txt`, auto-follow scrolling, manual scroll lock, and content-change detection
- File interface (browse/create/upload/compile with pawncc via MT Manager) and built-in FTP (anonymous, PORT/EPSV)
- Add aarch64 SA-MP plugins freely to `plugins/` (`config.json` → `pawn.legacy_plugins`)
- **MySQL/MariaDB component**: omp-mysql 1.1.0, statically linked with MariaDB Connector/C + OpenSSL, TLS enforced (`components/`)
- **Add-ons page**: the app fetches `catalog.json` from a GitHub Release, with search and filters for “plugin / component / Pawn library”, plus online download/verification/install/uninstall; `.inc` files bundled with components and plugins are installed together, and plugins are automatically added to `legacy_plugins`; includes the **YSI 5.10.0006** header library
- Dark/light theme, uptime display, automatic log cleanup when the server stops

## Directory Structure

```
open.mp/                open.mp server core source (includes lib/pawn compiler source)
android-app/            Android app project (Kotlin source/manifest/resources/packaging scripts)
android-app/assets/server/   Server runtime assets (config.json, component list, pawncc/include, sample gamemode)
pawn-include/           Legacy SA-MP includes (a_*.inc, for reference only, not used in builds)
build/                  Standardized build scripts (toolchain-arm64.cmake, build-native.sh, build-apk.sh)
plugins/                Third-party plugin/component source (filemanager/mapandreas/pawn-requests/sampvoice/sscanf/streamer/mysql/colandreas)
tests/pawn/             Pawn smoke-test scripts (e.g. mysql_test.pwn, colandreas_test.pwn)
tests/colandreas/       ColAndreas synthetic collision library generation scripts and test data
.github/workflows/      CI (build.yml → Pre-Release; release.yml → official Release)
AirportSpawn.pwn        Sample gamemode (airport spawn + /c vehicle spawn)
```

## Build

GitHub Actions is recommended: pushing to `main` automatically builds everything from source and updates the
[Pre-Release](../../releases/tag/pre-release); official releases are published manually with `release.yml`.
For local builds see [BUILD.md](BUILD.md). Minimal steps:

```bash
# native: core + 22 components + pawncc + plugins → components-bundle/
export ANDROID_NDK_HOME=/path/to/android-ndk   # official NDK r25+
pip install "conan==2.*" ninja
./build/build-native.sh

# APK: consume components-bundle and package with standard x86_64 tools
export ANDROID_SDK_ROOT=/path/to/android-sdk   # build-tools 34 + platform android-34
export KOTLINC_HOME=/path/to/kotlinc
./build/build-apk.sh
# Output: android-app/build/omp-server-android.apk
```

> The legacy build flow based on box64 / pseudo-ndk / `/opt/armtc` wrappers has been deprecated and removed.
> You can still use `android-app/build-kotlin-apk.sh` (local arm64 proot environment); when `components-bundle/`
> is missing, it automatically downloads it from a Release.

## Release

Each release includes:
- `omp-server-android.apk` — installable server app
- `omp-app-src.zip` / `omp-lib-src.zip` — source snapshot archives

## License

This project's own code is MIT; third-party components retain their respective licenses (open.mp Apache-2.0, Pawn CompuPhase terms). See LICENSE for details.
