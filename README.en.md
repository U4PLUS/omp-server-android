<p align="center">
  <a href="README.md"><img src="https://img.shields.io/badge/%E4%B8%AD%E6%96%87-Switch%20language-ECE6F0?style=for-the-badge" alt="中文"></a>
  <a href="README.en.md"><img src="https://img.shields.io/badge/English-Current%20language-6750A4?style=for-the-badge" alt="English"></a>
</p>

# open.mp Server (Android)

An open-source project for running an **open.mp 1.6.7** server on an **Android phone**. This is the **main repository** containing the Android app source (Kotlin) and the core server build/packaging scripts. The open.mp core and third-party add-ons live in separate repositories.

## Three repositories

| Repository | Contents |
|------------|----------|
| **U4PLUS/omp-server-android** (this repo) | Android app source, core server build/packaging scripts, CI (Pre-Release / official Release) |
| [U4PLUS/open.mp](https://github.com/U4PLUS/open.mp) (`android` branch) | A true fork of upstream open.mp with Android build support and UTF-8 nickname support; referenced here as a **git submodule** |
| [U4PLUS/omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons) | Third-party plugin/component source, Pawn libraries, build workflows, and the `packages` Release (`catalog.json` + resource zips) used by the in-app resources page |

## Features

- open.mp 1.6.7 server core (arm64, runs natively via exec, 22 official components built from the `open.mp` submodule)
- **UTF-8 nickname support**: the fork allows non-ASCII UTF-8 bytes (`Server/Source/player_pool.hpp`)
- Automatic restart after crashes (can be toggled; distinguishes manual stops) and background keep-alive guidance
- Server log: auto-follow scrolling, draggable scrollbar, and content-change detection
- File interface (browse/create/upload/compile with pawncc via MT Manager) and built-in FTP (anonymous, PORT/EPSV)
- Add aarch64 SA-MP plugins freely to `plugins/` (`config.json` → `pawn.legacy_plugins`)
- **MySQL/MariaDB component**: omp-mysql 1.1.0, statically linked with MariaDB Connector/C + OpenSSL, TLS enforced (`components/`)
- **Add-ons page**: the app fetches `catalog.json` from the add-ons repository's `packages` Release, with search and filters for “plugin / component / Pawn library”, plus online download/verification/install/uninstall; `.inc` files bundled with components and plugins are installed together, and plugins are automatically added to `legacy_plugins`; includes the **YSI 5.10.0006** header library
- Dark/light theme, uptime display, automatic log cleanup when the server stops

## Directory Structure

```
open.mp/                git submodule → U4PLUS/open.mp (android branch)
android-app/            Android app project (Kotlin source/manifest/resources/packaging scripts)
android-app/assets/server/   Server runtime assets (config.json, component list, pawncc/include, sample gamemode)
pawn-include/           Legacy SA-MP includes (a_*.inc, for reference only, not used in builds)
build/                  Core build scripts (toolchain-arm64.cmake, build-native.sh, build-apk.sh, build-frpc.sh)
.github/workflows/      CI (build.yml → Pre-Release; release.yml → official Release)
AirportSpawn.pwn        Sample gamemode (airport spawn + /c vehicle spawn)
```

Third-party plugin/resource sources (filemanager, mapandreas, pawn-requests, sampvoice, sscanf, streamer, mysql, colandreas, etc.) and test scripts moved to [omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons).

## Build

GitHub Actions is recommended: pushing to `main` builds the core from source and updates the
[Pre-Release](../../releases/tag/pre-release); official releases are published manually with `release.yml`.
Clone with submodules:

```bash
git clone --recurse-submodules https://github.com/U4PLUS/omp-server-android.git
# Existing checkout:
git submodule update --init --recursive
```

For local builds see [BUILD.md](BUILD.md). Minimal steps:

```bash
# native: open.mp core + 22 components + pawncc → components-bundle/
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

## Release

Releases in **this repository** (Pre-Release and official) include:
- `omp-server-android.apk` — installable server app (core components only, no third-party plugins)
- `components-bundle-core.zip` — core server bundle (`server/` + `libs/` + `pawn-tools/`)
- `version.json` — version information and update verification

Third-party plugin/component/Pawn library sources and resource packages are published in the add-ons repository:
[U4PLUS/omp-server-android-addons → packages](https://github.com/U4PLUS/omp-server-android-addons/releases/tag/packages).

## License

This project's own code is MIT; third-party components retain their respective licenses (open.mp Apache-2.0, Pawn CompuPhase terms). See LICENSE for details.
