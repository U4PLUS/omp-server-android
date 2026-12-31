<p align="center">
  <a href="README.md"><img src="https://img.shields.io/badge/%E4%B8%AD%E6%96%87-%E5%BD%93%E5%89%8D%E8%AF%AD%E8%A8%80-6750A4?style=for-the-badge" alt="中文"></a>
  <a href="README.en.md"><img src="https://img.shields.io/badge/English-Switch%20language-ECE6F0?style=for-the-badge" alt="English"></a>
</p>

# open.mp Server (Android)

在**安卓手机**上运行 **open.mp 1.6.7** 服务器的开源工程。本仓库是**主仓库**，包含
安卓 APP 端源码（Kotlin）与核心 server 的构建/打包脚本；open.mp 内核与第三方附加组件分别维护在独立仓库。

## 三个仓库

| 仓库 | 内容 |
|------|------|
| **U4PLUS/omp-server-android**（本仓库） | Android APP 源码、核心 server 构建/打包脚本、CI（Pre-Release / 正式 Release） |
| [U4PLUS/open.mp](https://github.com/U4PLUS/open.mp)（`android` 分支） | 真正的上游 open.mp fork，仅包含 Android 适配与中文 UTF-8 昵称补丁；本仓库以 **git submodule** 引用 |
| [U4PLUS/omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons) | 第三方插件/组件源码、Pawn 库、构建工作流与资源市场 `packages` Release（`catalog.json` + 资源包） |

## 特性

- open.mp 1.6.7 服务器内核（arm64，exec 方式原生运行，22 个官方组件，由 `open.mp` 子模块构建）
- **中文昵称支持**：fork 允许 UTF-8 非 ASCII 字节（`Server/Source/player_pool.hpp`）
- 崩溃自动重启（可开关，区分人为停止）、后台保活引导（电池优化白名单）
- 服务器日志：落盘 + 自动跟随滚动/右侧可拖动滑块/内容变化检测
- 文件接口（MT 管理器可浏览/新建/上传/编译 pawncc）、内置 FTP（匿名，PORT/EPSV）
- `plugins/` 目录自由添加 aarch64 SA-MP 插件（`config.json` → `pawn.legacy_plugins`）
- **MySQL/MariaDB 组件**：omp-mysql 1.1.0，静态链接 MariaDB Connector/C + OpenSSL，强制 TLS（`components/`）
- **资源页（Add-ons）**：APP 从附加组件仓库 `packages` Release 拉取 `catalog.json`，搜索 + 按「插件 / 组件 / Pawn库」筛选，在线下载/校验/安装/卸载；组件与插件附带的 `.inc` 一并安装，插件自动写入 `legacy_plugins`；包含 **YSI 5.10.0006** 头文件库
- 深色/浅色主题、运行时长、服务器关闭自动清日志

## 目录结构

```
open.mp/                git submodule → U4PLUS/open.mp (android 分支)
android-app/            安卓 APP 工程（Kotlin 源码/清单/资源/打包脚本）
android-app/assets/server/   服务器运行时资源（config.json、组件清单、pawncc/include、gamemode 样例）
pawn-include/           旧版 SA-MP include（a_*.inc，参考用，不参与构建）
build/                  核心构建脚本（toolchain-arm64.cmake、build-native.sh、build-apk.sh、build-frpc.sh）
.github/workflows/      CI（build.yml → Pre-Release；release.yml → 正式 Release）
AirportSpawn.pwn        示例游戏模式（机场出生 + /c 刷车）
```

第三方插件/资源源码（filemanager、mapandreas、pawn-requests、sampvoice、sscanf、streamer、mysql、colandreas 等）
与测试脚本已迁至 [omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons)。

## 构建

推荐走 **GitHub Actions**：push 到 `main` 自动从源码构建核心并更新
[Pre-Release](../../releases/tag/pre-release)；正式版用 `release.yml` 手动发布。
克隆本仓库时需要拉取子模块：

```bash
git clone --recurse-submodules https://github.com/U4PLUS/omp-server-android.git
# 已有仓库：
git submodule update --init --recursive
```

本地构建见 [BUILD.md](BUILD.md)。最简流程：

```bash
# native：open.mp 内核 + 22 组件 + pawncc → components-bundle/
export ANDROID_NDK_HOME=/path/to/android-ndk   # 官方 NDK r25+
pip install "conan==2.*" ninja
./build/build-native.sh

# APK：吃 components-bundle，用标准 x86_64 工具打包
export ANDROID_SDK_ROOT=/path/to/android-sdk   # build-tools 34 + platform android-34
export KOTLINC_HOME=/path/to/kotlinc
./build/build-apk.sh
# 产物: android-app/build/omp-server-android.apk
```

> 旧版依赖 box64 / pseudo-ndk / `/opt/armtc` wrapper 的构建方式已废弃移除。

## Release

**主仓库**的 Release（Pre-Release 与正式版）附带：
- `omp-server-android.apk` — 可直接安装的服务器 APP（仅内置核心组件，不含第三方插件）
- `components-bundle-core.zip` — 服务端核心包（`server/` + `libs/` + `pawn-tools/`）
- `version.json` — 版本信息与更新校验

**第三方插件/组件/Pawn 库**的源码与资源包 Release 位于附加组件仓库：
[U4PLUS/omp-server-android-addons → packages](https://github.com/U4PLUS/omp-server-android-addons/releases/tag/packages)。

## 许可

本项目自身代码 MIT；第三方组件保留各自许可（open.mp Apache-2.0、Pawn CompuPhase 条款），详见 LICENSE。
