# 构建指南 (open.mp Android)

本工程支持两种产物：**native 服务器二进制**（内核 + 组件 + pawncc）与**安卓 APP**。
现代构建完全标准化：官方 Android NDK + Conan + CMake + 标准 x86_64 打包工具，
不再依赖任何本地私货路径（旧版用的 box64 / pseudo-ndk / `/opt/armtc` wrapper 已全部移除）。

## 两条构建路径

| 场景 | 方式 |
|------|------|
| 自动（推荐） | push 到 `main` 触发 `.github/workflows/build.yml`，从源码全量构建 → 更新 **Pre-Release** |
| 正式发布 | 手动触发 `.github/workflows/release.yml`，输入 tag → 构建并发布正式 Release |
| 本地构建 | 下方「本地构建」章节 |

## 依赖环境

**native 构建**（`build/build-native.sh`）：
- Android NDK r25+（`export ANDROID_NDK_HOME=<ndk>`）
- Conan 2.x（`pip install "conan==2.*"`）
- CMake + Ninja

**APK 打包**（`build/build-apk.sh`）：
- Android SDK（build-tools 34.0.0 + platform android-34）
- kotlinc（`KOTLINC_HOME` 指向 kotlinc 根目录）
- JDK 17（d8/apksigner/keytool）

## 本地构建

```bash
# 1. native：从源码构建内核 + 22 组件 + pawncc + 插件 → components-bundle/
export ANDROID_NDK_HOME=/path/to/android-ndk
pip install "conan==2.*" ninja
./build/build-native.sh
# 产物: components-bundle/

# 2. APK：吃 components-bundle 打包（标准 x86_64 工具）
export ANDROID_SDK_ROOT=/path/to/android-sdk
export KOTLINC_HOME=/path/to/kotlinc
./build/build-apk.sh                       # 仅核心组件（不含第三方插件）
./build/build-apk.sh --plugins=all         # 可选：把全部插件一起打进 assets
./build/build-apk.sh --plugins=streamer,sscanf  # 可选：只打指定插件
# 产物: android-app/build/omp-server-android.apk
```

`build/build-native.sh --skip-existing`：若 `components-bundle/` 已存在则跳过
（混合模式，复用上次构建/下载的 bundle，只重跑打包）。

## 混合来源策略

- **内核 + 22 组件 + pawncc**：CI 上**每次从源码构建**（`build/build-native.sh`），同时验证代码可用性。
- **第三方插件**：
  - 轻依赖（filemanager、mapandreas、sscanf）：从源码构建。
  - 重依赖（sampvoice、streamer、pawn-requests、colandreas）：依赖未 vendored 的第三方库
    （omp-net / omp-gdk / eigen / boost / cpprestsdk / Bullet），依赖缺失时**自动跳过并警告**，不阻塞整体构建。
    colandreas 的 Bullet 2.89 由插件脚本自行下载并静态编译（CI 缓存 `plugins/colandreas/bullet`）。
    如需本地构建，先填充各自 `lib/` 目录或设置对应环境变量（见插件脚本注释）。
  - **插件与核心分离**：每个插件输出到 `components-bundle/plugins/<name>/`，CI 打成独立
    `plugin-<name>.zip`；**APK 默认只含内置组件，不含第三方插件**。
  - 设备上安装插件（也可用 MCP 的 `fs_upload` 传 base64）：
    - **open.mp 组件**（sscanf、sampvoice、streamer）→ `server/components/`
    - **传统 SA-MP 插件**（filemanager、mapandreas、pawn-requests、colandreas）→ `server/plugins/`，
      并把文件名加入 `config.json` 的 `pawn.legacy_plugins`
      （如 `["mapandreas.so","requests.so","filemanager.so"]`）。
      注意：filemanager 虽然源码在 `plugins/` 且看着像组件，但它用 samp-plugin-sdk 构建，
      实际是传统插件，放进 components/ 会报 `it is a SA-MP plugin`。
    - 运行时依赖库（libcpprest.so、libc++_shared.so）→ `server/libs/`，
      服务启动时已把该目录加入 `LD_LIBRARY_PATH`（**不要**放进 `components/`，
      否则会被当成组件扫描并报错）
  - **官方组件随 App 升级自动替换**：构建时生成 `server/components.manifest`
    （文件名 + sha256），APK 打到 `assets/server/components.manifest`；服务每次启动会按清单
    **强制覆盖**这些内置组件（同步上游 open.mp 修复），清单之外的文件（用户自加）保持不动。
    旧包没有清单时退回“只补缺失文件”的行为。
  - **官方 Pawn include 同样随 App 覆盖**：`assets/server/pawncc/include/` 是当前内核
    （open.mp 1.6.7）发布包里的 `qawno/include` 原文（36 个 `.inc`，另含我们的 `omp-mysql.inc`）。
    服务每次启动会把它们**覆盖写回** `server/pawncc/include/`，保证脚本头文件与内核原生函数一致；
    只覆盖这些官方文件，YSI、插件自带的 `.inc` 不会被删除或改动。
    升级内核时须同步更新这个目录（源：open.mp release 的 `Server/qawno/include/`）。
- **frpc / libcpprest / libc++_shared**：frpc 从 Go 源码构建，libcpprest 由 pawn-requests
  依赖链编译并 strip，libc++_shared 取自 NDK；APK 里统一放 `assets/server/libs/`。

## 关键环境变量

| 变量 | 用途 |
|------|------|
| `ANDROID_NDK_HOME` | NDK 根目录（native 构建必需） |
| `ANDROID_SDK_ROOT` | SDK 根目录（APK 打包必需） |
| `KOTLINC_HOME` | kotlinc 根目录（APK 打包必需） |
| `OMP_TOOLCHAIN_FILE` | 覆盖工具链（默认 `build/toolchain-arm64.cmake`） |
| `OMP_CONAN_USER_TOOLCHAIN` / `OMP_CONAN_COMPILER_C(XX)` | arm64 宿主下覆盖 Conan 依赖构建工具链 |
| `OMP_PLUGIN_DEPS` / `OMP_PLUGIN_OPENSSL` | pawn-requests 依赖根 / openssl 根 |
| `SAMPSDK_DIR` | mapandreas 的 SA-MP SDK（默认复用 pawn-requests 自带） |

## Release 资产

- `omp-server-android.apk` —— 核心成品（内核、pawncc、内置组件、依赖库），装即用，不含第三方插件
- `components-bundle-core.zip` —— 服务端核心包（`server/` + `libs/` + `pawn-tools/`）
- `plugin-<name>.zip` —— 各插件单独包（按需安装，不混入 APK）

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
- `versionCode` = `1000000000 + 自 2020-01-01 起的秒数`（build.yml 与 release.yml 共用同一公式，跨 workflow 单调递增，避免两者各自的 `run_number` 互相倒挂），高于旧的 2.13.x（约 2.18 亿），可直接覆盖升级；`build-apk.sh` 用 `OMP_VERSION_CODE` / `OMP_VERSION_NAME` 覆盖清单里的版本号（写临时清单，不改仓库文件）。
- App 检查顺序：`releases/latest/download/version.json`（正式 Release）→ 失败则回退 `releases/download/pre-release/version.json`，均优先经 `gh-proxy.org` 加速（备选 `ghfast.top`、最后直连）。
- 有新版且 `versionCode` 更大时弹出 Material 风格面板，提供四个选项：**加速站下载 / GitHub 下载 / 暂不更新 / 忽略此版本**（忽略后同版本不再提示）。
- 下载完成后校验 `sha256`，再用 `PackageInstaller` 交给系统安装器（`REQUEST_INSTALL_PACKAGES`，无需 FileProvider）。
- 设置页「版本更新」卡片可手动检查；启动时每 24 小时静默检查一次。
- 正式发布：`Actions → release → Run workflow`，填入日历版本 tag（如 `v2026.12.3`）；会全量构建 native 并发布为非预发布 Release，`make_latest: true`。
- 常规 push 仍更新 `pre-release` / `pre-release-dev` 预发布。

## MySQL 组件（omp-mysql）

第三方组件 [`Mac-Andreas/omp-MySQL`](https://github.com/Mac-Andreas/omp-MySQL) v1.1.0（MIT）。
上游源码不进本仓库，构建时克隆，产物随资源包与 APK 内置 include 一起分发。

```bash
export ANDROID_NDK_HOME=/path/to/android-ndk
bash plugins/mysql/build-android.sh      # 产物：plugins/mysql/omp-mysql.so + omp-mysql.inc
```

- **依赖**：zlib + OpenSSL 3.0.13 静态库，由 `build/build-pawnreq-deps.sh` 预构建
  （`PAWNREQ_ONLY_OPENSSL=1` 只构建 zlib/openssl 两个；CI 把结果缓存在 `build/mysql-deps`）。
  MariaDB Connector/C 3.4.8 作为子模块在构建脚本里就地编译。
- **链接**：`-Wl,--exclude-libs,ALL -Wl,--gc-sections` 收敛静态库符号。strip 后约 4.8 MB，
  `NEEDED` 只有 `libdl/libm/libc++_shared/libc`（OpenSSL、MariaDB 均已静态链入）。
  这样可以避免与同样静态链接 OpenSSL 的 `requests.so` 互相覆盖符号。
- **安装**：`omp-mysql.so` → `components/`（open.mp 原生组件，**不是** `plugins/`，
  也不写入 `pawn.legacy_plugins`）；`omp-mysql.inc` → `pawncc/include/` 或随资源包 `include` 字段分发。
- **TLS 强制开启**：没有“关闭 SSL”的开关，只有校验收紧程度
  （`SSL_MODE_REQUIRED` 加密不验证 / `VERIFY_CA` / `VERIFY_IDENTITY`）。

### 冒烟测试

`tests/pawn/mysql_test.pwn` 是 filterscript：连接测试库 → 删旧表 → 建表 → 插入 3 行 →
查询校验并打印 `[PASS]`。全程使用同步接口 `mysql_execute_sync`，结果确定。

1. 编译：`plugin-mysql` 工作流会自动用官方 pawncc 3.10.11 编译并放进 artifact；
   手动编译时 `-i`/`-o` **必须紧贴路径**：
   `pawncc tests/pawn/mysql_test.pwn -i<include 目录> -o<输出>.amx`
2. 部署：`.amx` → `filterscripts/`，在 `config.json` 的 `pawn.side_scripts` 加入 `filterscripts/mysql_test`。
3. 重启服务器，日志应依次出现：
   `[MySQL] connected (TLS TLS_AES_256_GCM_SHA384)` → `[ok] 建表完成` → `[ok] 插入 3 行`
   → `[ok] 查询返回 3 行` → `[PASS] 读回 3 行，数据链路正常`。

> 脚本内含测试库明文凭据，仅供测试环境使用；测试完请从 `side_scripts` 移除，否则每次启动都会执行。

## ColAndreas 插件（碰撞检测）

上游 [`Pottus/ColAndreas`](https://github.com/Pottus/ColAndreas) v1.5.0（GPL-3.0）。
官方只发 x86 的 `ColAndreas.so`，Android bionic 无法加载；这里用 NDK 重编，并把
Bullet 2.89 静态链入，`NEEDED` 只剩 `libc++_shared/libm/libdl/libc`。

```bash
export ANDROID_NDK_HOME=/path/to/android-ndk
bash plugins/colandreas/build-android.sh
# 产物：plugins/colandreas/colandreas.so + colandreas.inc
```

- **源码补丁**：上游 `src/SDK/amx/sclinux.h` 依赖 glibc 的 `__BYTE_ORDER`，
  bionic 不提供；脚本在构建时自动补一段 `__ANDROID__` 分支（不动仓库里的上游源码）。
- **构建方式**：上游 `CMakeLists.txt` 硬编码 `-m32`，不能直接用于 Android；
  脚本直接用 NDK clang++ 编译 `src/*.cpp` + `src/SDK/*.cpp`，并链接自建的
  Bullet `BulletDynamics/BulletCollision/LinearMath` 静态库。
- **安装**：`colandreas.so` → `plugins/`（传统插件，写入 `pawn.legacy_plugins`）；
  `colandreas.inc` → `pawncc/include/`。
- **运行时数据**：需要 `scriptfiles/colandreas/ColAndreas.cadb`。
  正式地图数据由上游 Windows 版 **Wizard** 从 GTA:SA 提取生成（受版权限制，
  **不随资源包分发**）；资源页安装后只含插件本体与头文件，cadb 需用户自备。

### 冒烟测试

`tests/colandreas/make_cadb.py` 生成一个 74 字节的合成碰撞库（模型 3000，
盒体中心 `(0,0,495)`、半长 `(200,200,5)`，顶面 `z=500`），
`tests/pawn/colandreas_test.pwn` 依次验证：`CA_Init` → 射线命中/未命中 →
包围盒 → 欧拉角/四元数互转 → 法线射线 → 接触检测 → 动态对象增删 → 多射线接口。

1. 生成并部署数据：`python3 tests/colandreas/make_cadb.py` →
   `scriptfiles/colandreas/ColAndreas.cadb`
2. 编译：`plugin-colandreas` 工作流会自动用官方 pawncc 3.10.11 编译测试脚本；
   手动编译：`pawncc tests/pawn/colandreas_test.pwn -i<include 目录> -iplugins/colandreas -o<输出>.amx`
3. 部署：`.amx` → `filterscripts/`，`pawn.side_scripts` 加 `filterscripts/colandreas_test`；
   `colandreas.so` → `plugins/` 并加入 `pawn.legacy_plugins`。
4. 重启服务器，日志应出现 `ColAndreas Loaded` / `Loaded collision data.`，
   随后是逐项 `[PASS]` 与 `结果: 全部通过`。

## 资源包格式（面向资源市场）

CI 在构建 native 后会额外产出统一格式的资源包，并发布到滚动 tag `packages`：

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

例：`mysql-1.1.0.zip` → `components/omp-mysql.so` + `pawncc/include/omp-mysql.inc`；
`pawn-requests-0.8.7.zip` → `plugins/requests.so` + 4 个头文件；
`ysi-5.10.0006.zip` → `pawncc/include/YSI*/**.inc`（445 个文件，保留目录层级）；
平铺库（`pawn-json`、`pawn-errors`、`amx-asm`）→ 直接落 `pawncc/include/<name>.inc`，
catalog 的 `files` 是逐个文件路径，卸载时不会误删整个 `pawncc/include/`。

zip 里不放 `manifest.json`，所有元数据统一在 `catalog.json`，避免解压后在
服务器目录留下无用文件。

`catalog.json` 结构（资源市场直接消费）：

```json
{
  "schema": 1,
  "generatedAt": "2026-12-08T00:00:00Z",
  "coreVersion": "1.6.7",
  "abi": "arm64-v8a",
  "commit": "<git sha>",
  "count": 11,
  "packages": [
    {
      "id": "mysql",
      "name": "omp-MySQL 数据库",
      "version": "1.1.0",
      "kind": "component",
      "description": "现代 MySQL/MariaDB 组件：强制 TLS、预处理语句……",
      "url": "https://github.com/U4PLUS/omp-server-android/releases/download/packages/mysql-1.1.0.zip",
      "file": "mysql-1.1.0.zip",
      "path": "components/mysql-1.1.0.zip",
      "installTo": "components",
      "binary": "omp-mysql.so",
      "include": "omp-mysql.inc",
      "includes": ["omp-mysql.inc"],
      "legacyPluginsEntry": false,
      "files": ["components/omp-mysql.so", "pawncc/include/omp-mysql.inc"],
      "requires": ["libc++_shared.so"],
      "size": 1909788,
      "sha256": "<zip sha256>",
      "binarySha256": "<二进制 sha256>"
    },
    {
      "id": "ysi",
      "name": "YSI 工具库",
      "version": "5.10.0006",
      "kind": "library",
      "installTo": "pawncc/include",
      "binary": "",
      "files": ["pawncc/include/YSI_Coding", "pawncc/include/YSI_Core", "..."],
      "size": 1340332
    },
    {
      "id": "pawn-json",
      "name": "pawn-json JSON 库",
      "version": "1.4.1",
      "kind": "library",
      "installTo": "pawncc/include",
      "binary": "",
      "files": ["pawncc/include/json.inc", "pawncc/include/pawn_json_version.inc"],
      "size": 2935
    }
  ]
}
```

字段用途：
- `name` / `description` — 资源页展示（名称、介绍，取自上游 README）
- `kind` — `component` / `plugin` / `library`，决定安装目录与是否写 `legacy_plugins`
- `url` — 下载链接（APP 会先套加速镜像）
- `files` — zip 内的相对路径（库为目录），安装/卸载据此落盘与清理
- `includes` — 全部随包头文件；`include` 保留首个，兼容旧版 APP
- `sha256` — zip 校验；`binarySha256` — 二进制校验

元数据来源：`build/packages.json`；打包脚本：`build/package-plugins.py`；校验脚本：`build/verify-packages.py`。
