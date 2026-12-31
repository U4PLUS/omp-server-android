# 构建指南 (open.mp Android)

本仓库（主仓库）产出：**核心 native 服务器二进制**（open.mp 内核 + 22 个官方组件 + pawncc）
与**安卓 APP**。第三方插件/组件的源码、构建与资源包发布位于独立仓库
[U4PLUS/omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons)；
open.mp 内核作为 git submodule 引用 [U4PLUS/open.mp](https://github.com/U4PLUS/open.mp)（`android` 分支）。

## 仓库关系

- `open.mp/` — submodule，指向 `U4PLUS/open.mp` android 分支（上游 open.mp + Android 构建适配 + UTF-8 昵称支持）
- 本仓库 — Android APP（Kotlin）+ 核心 native 构建/打包脚本 + CI
- `omp-server-android-addons` — 插件/组件源码、Pawn 库、插件构建/发布 workflow、资源市场 `packages` Release

克隆时需拉取子模块：

```bash
git clone --recurse-submodules https://github.com/U4PLUS/omp-server-android.git
# 已有仓库：
git submodule update --init --recursive
```

## 构建路径

| 场景 | 方式 |
|------|------|
| 自动（推荐） | push 到 `main` 触发 `.github/workflows/build.yml`，从源码构建核心并更新 **Pre-Release** |
| 正式发布 | 手动触发 `.github/workflows/release.yml`，输入 tag → 构建并发布正式 Release |
| 本地构建 | 下方「本地构建」章节 |

## 依赖环境

**native 构建**（`build/build-native.sh`）：
- Android NDK r25+（`export ANDROID_NDK_HOME=<ndk>`）
- Conan 2.x（`pip install "conan==2.*"`）
- CMake + Ninja
- 已初始化的 `open.mp/` 子模块（含其嵌套子模块 SDK、lib/pawn 等）

**APK 打包**（`build/build-apk.sh`）：
- Android SDK（build-tools 34.0.0 + platform android-34）
- kotlinc（`KOTLINC_HOME` 指向 kotlinc 根目录）
- JDK 17（d8/apksigner/keytool）

## 本地构建

```bash
# 0. 拉取子模块
git submodule update --init --recursive

# 1. native：从源码构建 open.mp 内核 + 22 组件 + pawncc → components-bundle/
export ANDROID_NDK_HOME=/path/to/android-ndk
pip install "conan==2.*" ninja
./build/build-native.sh
# 产物: components-bundle/ (server/ libs/ pawn-tools/)

# 2. APK：吃 components-bundle 打包（标准 x86_64 工具）
export ANDROID_SDK_ROOT=/path/to/android-sdk
export KOTLINC_HOME=/path/to/kotlinc
./build/build-apk.sh                       # 仅核心组件（不含第三方插件）
./build/build-apk.sh --plugins=all         # 可选：从附加组件仓库 packages Release 下载并打入指定插件
./build/build-apk.sh --plugins=streamer,sscanf
# 产物: android-app/build/omp-server-android.apk
```

`build/build-native.sh --skip-existing`：若 `components-bundle/` 已存在则跳过
（混合模式，复用上次构建/下载的 bundle，只重跑打包）。

`build/build-apk.sh` 在 `components-bundle/` 缺失时从本仓库 Pre-Release 下载
`components-bundle-core.zip`；可选插件（`--plugins=...`）从附加组件仓库
`U4PLUS/omp-server-android-addons` 的 `packages` Release（`catalog.json`）按需下载。

## 核心 native 产物与内置规则

- **内核 + 22 组件 + pawncc**：CI 每次从源码构建（`build/build-native.sh`），同时验证代码可用性。
- **官方组件随 App 升级自动替换**：构建时生成 `server/components.manifest`
  （文件名 + sha256），APK 打到 `assets/server/components.manifest`；服务每次启动按清单
  **强制覆盖**这些内置组件，清单之外的文件（用户自加）保持不动。
- **官方 Pawn include 同样随 App 覆盖**：`assets/server/pawncc/include/` 是当前内核
  （open.mp 1.6.7）发布包里的官方 include（36 个 `.inc`，另含 `omp-mysql.inc`）。
  服务每次启动会把它们覆盖写回 `server/pawncc/include/`；YSI、插件自带的 `.inc` 不会被删除或改动。
- **运行时库**：libc++_shared 取自 NDK；frpc 从 Go 源码构建（`build/build-frpc.sh`）；
  APK 里统一放 `assets/server/libs/`。第三方插件依赖库（如 pawn-requests 需要的
  `libcpprest.so`）随对应插件资源包分发。

### 第三方插件/资源

插件/组件源码（filemanager、mapandreas、pawn-requests、sampvoice、sscanf、streamer、
mysql、colandreas）、测试脚本、冒烟测试与构建工作流都在
[U4PLUS/omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons)。

设备上安装插件（也可用资源页或 MCP 的 `fs_upload`）：
- **open.mp 组件**（sscanf、sampvoice、streamer、mysql）→ `server/components/`
- **传统 SA-MP 插件**（filemanager、mapandreas、pawn-requests、colandreas）→ `server/plugins/`，
  并把文件名加入 `config.json` 的 `pawn.legacy_plugins`
  （如 `["mapandreas.so","requests.so","filemanager.so"]`）。
  注意：filemanager 虽然源码目录看起来像组件，但它用 samp-plugin-sdk 构建，
  实际是传统插件，放进 `components/` 会报 `it is a SA-MP plugin`。
- 运行时依赖库（如 `libcpprest.so`、`libc++_shared.so`）→ `server/libs/`，
  服务启动时已把该目录加入 `LD_LIBRARY_PATH`（**不要**放进 `components/`）。

## 关键环境变量

| 变量 | 用途 |
|------|------|
| `ANDROID_NDK_HOME` | NDK 根目录（native 构建必需） |
| `ANDROID_SDK_ROOT` | SDK 根目录（APK 打包必需） |
| `KOTLINC_HOME` | kotlinc 根目录（APK 打包必需） |
| `OMP_TOOLCHAIN_FILE` | 覆盖工具链（默认 `build/toolchain-arm64.cmake`） |
| `OMP_CONAN_USER_TOOLCHAIN` / `OMP_CONAN_COMPILER_C(XX)` | arm64 宿主下覆盖 Conan 依赖构建工具链 |
| `ADDONS_REPO` / `ADDONS_TAG` | 可选 `--plugins` 下载来源（默认 `U4PLUS/omp-server-android-addons` / `packages`） |

## Release 资产

**主仓库 Release**（Pre-Release 与正式版）：
- `omp-server-android.apk` —— 核心成品（内核、pawncc、内置组件、依赖库），装即用，不含第三方插件
- `components-bundle-core.zip` —— 服务端核心包（`server/` + `libs/` + `pawn-tools/`；Pre-Release）
- `components-bundle.zip` —— 完整核心构建目录（正式发布资产）
- `version.json` —— 版本信息与 APK 校验

**附加组件仓库** `U4PLUS/omp-server-android-addons` 的滚动 tag `packages`：
- `catalog.json` —— 资源市场索引
- `components/<id>-<version>.zip`、`plugins/<id>-<version>.zip`、`pawncc/include/<id>-<version>.zip`

> 正式 Release 仅由 `release.yml` 手动发布；日常 push 只更新 Pre-Release。

## 下载加速

从 GitHub 下载（Release 资产 / 源码）直连失败时，可在原始链接前加加速站前缀
`https://gh-proxy.org/`，例如：
`https://gh-proxy.org/https://github.com/U4PLUS/omp-server-android/releases/download/...`

## MCP 服务端（AI 客户端接入）

App 内置 MCP（Model Context Protocol）服务端，局域网内的 AI 客户端可直接管理服务器。

- 位置：设置页 →「MCP 服务端」；启用后显示 `http://<手机局域网 IP>:<端口>/mcp` 与访问密钥
- 传输：`POST /mcp`（Streamable HTTP，JSON 或 SSE）、`/sse` + `/messages`（旧版 HTTP+SSE）
- 鉴权：`Authorization: Bearer <token>`（兼容 `X-API-Key`）；`GET /health` 免鉴权，可用于连通性探测
- 工具（20 个）：
  - 只读：`server_status`、`logs_tail`、`fs_list`、`fs_read`、`fs_stat`、`fs_search`、`plugins_list`、`config_get`、`frp_status`
  - 需 `confirm: true`：`server_start` / `server_stop` / `server_restart`、`fs_write`、`fs_upload`（base64 分块，用于上传 .so/.zip 二进制）、`fs_delete`、`fs_move`、`fs_mkdir`、`pawn_compile`、`config_set`、`config_restore`、`frp_control`
- 安全：所有路径限制在 `server/` 目录内；密钥 32 字节强随机，仅手动轮换；同一 IP 连续 5 次鉴权失败封禁 5 分钟；请求体上限 32MB
- `config_set` 写入前自动备份 `config.json.bak.<时间戳>`（保留最近 5 份），`config_restore` 可回滚
- 修改 `config.json` / 插件后需重启服务器生效

客户端配置示例（Claude Desktop / Cursor 等支持 HTTP MCP 的客户端）：

```json
{
  "mcpServers": {
    "omp-server": {
      "url": "http://192.168.1.10:8765/mcp",
      "headers": { "Authorization": "Bearer <设置页里的密钥>" }
    }
  }
}
```

## 版本检查与更新（version.json）

每次构建（`build.yml` / `release.yml`）都会生成并随 Release 上传 `version.json`：

```json
{
  "versionCode": 1000000080,
  "versionName": "2026.12.3-dev.80",
  "tag": "pre-release",
  "commit": "…",
  "apkUrl": "https://github.com/U4PLUS/omp-server-android/releases/download/pre-release/omp-server-android.apk",
  "apkSize": 23191498,
  "sha256": "…",
  "notes": "…",
  "publishedAt": "2026-12-03T08:22:59Z"
}
```

- 版本号采用**日历序列**：正式版 `2026.12.3`（tag `v2026.12.3`），日常构建 `2026.12.3-dev.<构建号>`。
- `versionCode` = `1000000000 + 自 2020-01-01 起的秒数`（build.yml 与 release.yml 共用同一公式，跨 workflow 单调递增），高于旧的 2.13.x，可直接覆盖升级；`build-apk.sh` 用 `OMP_VERSION_CODE` / `OMP_VERSION_NAME` 覆盖清单里的版本号（写临时清单，不改仓库文件）。
- App 检查顺序：`releases/latest/download/version.json`（正式 Release）→ 失败则回退 `releases/download/pre-release/version.json`，均优先经 `gh-proxy.org` 加速（备选 `ghfast.top`、最后直连）。
- 有新版且 `versionCode` 更大时弹出 Material 风格面板，提供四个选项：**加速站下载 / GitHub 下载 / 暂不更新 / 忽略此版本**（忽略后同版本不再提示）。
- 下载完成后校验 `sha256`，再用 `PackageInstaller` 交给系统安装器（`REQUEST_INSTALL_PACKAGES`，无需 FileProvider）。
- 设置页「版本更新」卡片可手动检查；启动时每 24 小时静默检查一次。
- 正式发布：`Actions → release → Run workflow`，填入日历版本 tag（如 `v2026.12.3`）；会全量构建 native 并发布为非预发布 Release，`make_latest: true`。
- 常规 push 仍更新 `pre-release` / `pre-release-dev` 预发布。

## 资源包格式（附加组件仓库）

资源市场数据由附加组件仓库的 `packages` Release 提供；其源码、构建脚本与 CI 均在该仓库维护。
格式与 App 消费方式如下：

```
packages/
  catalog.json                        # 市场索引
  components/<id>-<version>.zip       # open.mp 原生组件
  plugins/<id>-<version>.zip          # 传统 SA-MP 插件
  pawncc/include/<id>-<version>.zip   # 纯 Pawn 头文件库（如 YSI）
```

三类资源由 `kind` 区分，安装位置各不相同：

| kind | 安装目录 | 额外动作 |
|---|---|---|
| `component` | `server/components/` | 无 |
| `plugin` | `server/plugins/` | 写入 `config.json` 的 `pawn.legacy_plugins` |
| `library` | `server/pawncc/include/` | 无（纯头文件，保留子目录） |

每个 zip 内是**服务器目录结构**，解压到 `server/` 即完成安装：

```
components/<binary>.so        # 组件
plugins/<binary>.so           # 传统插件
pawncc/include/<name>.inc     # 组件/插件附带的头文件（可多个）
pawncc/include/YSI_Coding/... # Pawn 库（保留原目录层级）
```

`catalog.json` 中每条包含 `id / name / version / kind / description / url / file / path /
installTo / binary / includes / legacyPluginsEntry / files / size / sha256 / binarySha256` 等字段；
`url` 指向附加组件仓库 `packages` Release
（`https://github.com/U4PLUS/omp-server-android-addons/releases/download/packages/...`）。
App 端 `android-app/kt/src/Resources.kt` 的 `REPO` 已指向该附加组件仓库。

资源包构建/发布、插件冒烟测试（MySQL / ColAndreas 等）以及加载 `open.mp` SDK 的脚本见
[omp-server-android-addons](https://github.com/U4PLUS/omp-server-android-addons)。
