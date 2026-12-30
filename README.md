<p align="center">
  <a href="README.md"><img src="https://img.shields.io/badge/%E4%B8%AD%E6%96%87-%E5%BD%93%E5%89%8D%E8%AF%AD%E8%A8%80-6750A4?style=for-the-badge" alt="中文"></a>
  <a href="README.en.md"><img src="https://img.shields.io/badge/English-Switch%20language-ECE6F0?style=for-the-badge" alt="English"></a>
</p>

# open.mp Server (Android) — 完整移植工程

在**安卓手机**上运行 **open.mp 1.5.8** 服务器的完整开源工程：open.mp 内核源码、
安卓 APP 端源码（Kotlin）、pawn 编译器源码、打包脚本，以及中文 UTF-8 昵称支持补丁。

## 特性

- open.mp 1.5.8 服务器内核（arm64，exec 方式原生运行，22 个官方组件）
- **中文昵称支持**：服务端连接校验放行 UTF-8 非 ASCII 字节（`open.mp/Server/Source/player_pool.hpp`）
- 崩溃自动重启（可开关，区分人为停止）、后台保活引导（电池优化白名单）
- 服务器日志：落盘 server_log.txt + 自动跟随滚动/手动固定/内容变化检测
- 文件接口（MT 管理器可浏览/新建/上传/编译 pawncc）、内置 FTP（匿名，PORT/EPSV）
- `plugins/` 目录自由添加 aarch64 SA-MP 插件（`config.json` → `pawn.legacy_plugins`）
- **MySQL/MariaDB 组件**：omp-mysql 1.1.0，静态链接 MariaDB Connector/C + OpenSSL，强制 TLS（`components/`）
- **资源页（Add-ons）**：APP 内从 GitHub Release 拉取 `catalog.json`，搜索 + 按「插件 / 组件 / Pawn库」筛选，在线下载/校验/安装/卸载；组件与插件附带的 `.inc` 一并安装，插件自动写入 `legacy_plugins`；内置 **YSI 5.10.0006** 头文件库
- 深色/浅色主题、运行时长、服务器关闭自动清日志

## 目录结构

```
open.mp/                open.mp 服务器内核源码（含 lib/pawn 编译器源码）
android-app/            安卓 APP 工程（Kotlin 源码/清单/资源/打包脚本）
android-app/assets/server/   服务器运行时资源（config.json、组件清单、pawncc/include、gamemode 样例）
pawn-include/           旧版 SA-MP include（a_*.inc，参考用，不参与构建）
build/                  标准化构建脚本（toolchain-arm64.cmake、build-native.sh、build-apk.sh）
plugins/                第三方插件/组件源码（filemanager/mapandreas/pawn-requests/sampvoice/sscanf/streamer/mysql/colandreas）
tests/pawn/             Pawn 冒烟测试脚本（如 mysql_test.pwn、colandreas_test.pwn）
tests/colandreas/       ColAndreas 合成碰撞库生成脚本与测试数据
.github/workflows/      CI（build.yml → Pre-Release；release.yml → 正式 Release）
AirportSpawn.pwn        示例游戏模式（机场出生 + /c 刷车）
```

## 构建

推荐走 **GitHub Actions**：push 到 `main` 自动从源码全量构建并更新
[Pre-Release](../../releases/tag/pre-release)；正式版用 `release.yml` 手动发布。
本地构建见 [BUILD.md](BUILD.md)。最简流程：

```bash
# native：内核 + 22 组件 + pawncc + 插件 → components-bundle/
export ANDROID_NDK_HOME=/path/to/android-ndk   # 官方 NDK r25+
pip install "conan==2.*" ninja
./build/build-native.sh

# APK：吃 components-bundle，用标准 x86_64 工具打包
export ANDROID_SDK_ROOT=/path/to/android-sdk   # build-tools 34 + platform android-34
export KOTLINC_HOME=/path/to/kotlinc
./build/build-apk.sh
# 产物: android-app/build/omp-server-android.apk
```

> 旧版依赖 box64 / pseudo-ndk / `/opt/armtc` wrapper 的构建方式已废弃移除；
> 也可继续用 `android-app/build-kotlin-apk.sh`（arm64 proot 本地环境），
> 它在 `components-bundle/` 缺失时会自动从 Release 下载。

## Release

每个版本附带：
- `omp-server-android.apk` 可直接安装的服务器 APP
- `omp-app-src.zip` / `omp-lib-src.zip` 源码快照包

## 许可

本项目自身代码 MIT；第三方组件保留各自许可（open.mp Apache-2.0、Pawn CompuPhase 条款），详见 LICENSE。
