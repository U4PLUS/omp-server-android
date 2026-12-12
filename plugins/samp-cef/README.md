# samp-cef（open.mp 组件，arm64）

上游：<https://github.com/zottce/samp-cef>（GPL-3.0），固定 commit
`f14fe4fa7f0d036edf445ba02b4bddd4cccac377`（2026-07-14）。

只移植**服务端**：上游的客户端 `cef.asi` 是 Windows x86 的 GTA:SA 注入模块，
Android 玩家端无对应实现，因此本组件只能让 PC 玩家使用 CEF 界面。

## 构建

CI：`.github/workflows/plugin-samp-cef.yml`（workflow_dispatch，产物
`samp-cef-arm64`：`cef.so` + `cef.inc`）。

脚本 `build-android.sh` 用 NDK + Rust `aarch64-linux-android` 交叉编译：

```sh
export ANDROID_NDK_HOME=/path/to/ndk
export OMP_TOOLCHAIN_FILE=$PWD/build/toolchain-arm64.cmake
export OPEN_MP_ROOT=$PWD/open.mp
bash plugins/samp-cef/build-android.sh
```

脚本会做的四处适配：

1. 克隆后重写 `openmp-component/component/copy_cxxbridge_header.cmake`：
   cargo 1.9x + cxx-build 1.0.x 把 cxxbridge 头文件放在
   `build/cef-openmp/<hash>/out/cxxbridge/...`（多一层 hash 目录），
   上游的 `cef-openmp-*` glob 匹配不到。脚本依次尝试新布局、旧布局、
   `<CARGO_TARGET_DIR>/cxxbridge/...`，最后 GLOB_RECURSE 兜底。
2. `OMP_VERSION_MINOR/PATCH` 从 1.5.8 改为 1.6.7，与当前内核一致。
3. 应用 `patches/*.patch`（当前只有一个）：
   `bind-retry.patch` 把 `server-core/src/server.rs` 的端口绑定改成
   200ms 起步、上限 1s、共 8 次（约 5.4 秒）的退避重试，
   解决 App 快速重启时旧进程仍占用 7779/UDP 导致组件加载失败的问题。
   每次重试都会打 `warn` 日志，成功后有 `after N attempt(s)` 提示。
4. `CARGO_TARGET_DIR` 固定在 `plugins/samp-cef/cargo-target`，方便 CI 缓存。

`--setup-only` 参数只编 Rust 并打印 cxxbridge 头文件落点，用于排查构建失败。

## 安装

- `cef.so` → `components/`（原生 open.mp 组件，不需要写进 config）
- `cef.inc` → `pawncc/include/`

配置项（首次加载时写入默认值）：

```json
{ "cef": { "port_offset": 2 } }
```

监听地址取 `network.bind`（空则 `0.0.0.0`），端口为
`network.port + cef.port_offset`（默认 7777 + 2 = **7779/UDP**，QUIC）。
公网联机时这个 UDP 端口也要转发。

## 实测（本机 App 服务器，open.mp 1.6.7 / arm64）

构建：CI run `48919872102` 成功，`cef.so` 8,522,280 B（未 strip），
ELF `e_machine=0xB7`（aarch64），NEEDED 仅 `libc++_shared.so`、
`libc.so`、`libdl.so`、`libm.so`。

运行：

```
Loading component cef.so
	Successfully loaded component CEF (1.6.7.0) with UID cef5a17cefc0ffee
Loaded 26 component(s) from .../components
INFO cef_openmp: server logging initialized level=info
[CEF] Bound CEF server on 0.0.0.0:7779
```

Pawn 侧（`cef_selftest.pwn`，pawncc 3.10.11 编译，无错误）：

```
[selftest] OnGameModeInit start
[selftest] cef_subscribe -> 1
[selftest] cef_player_has_plugin(0) -> 0
[selftest] OnGameModeInit done
[selftest] timer tick, server alive with cef loaded
```

## 已知问题

- **绑定重试（已实测）**：早期版本组件只在 `onLoad` 绑定一次，
  `server_restart` 几秒内重启时旧进程仍占着 7779/UDP，日志出现
  `[CEF] failed to bind CEF server on 0.0.0.0:7779: Address already in use (os error 98)`。
  现由 `patches/bind-retry.patch` 加约 5.4 秒退避重试，实测（用本地 UDP 占位复现）：

  ```
  WARN [CEF] bind attempt 1/8 on 0.0.0.0:7779 failed: Address already in use (os error 98); retrying in 200ms
  WARN [CEF] bind attempt 2/8 on 0.0.0.0:7779 failed: Address already in use (os error 98); retrying in 400ms
  WARN [CEF] bound CEF server on 0.0.0.0:7779 after 3 attempt(s)
  ```

  注意：Android 后台调度可能把进程冻结，退避的实际间隔会被拉长
  （实测出现过 9~15 秒的间隔），但端口释放后仍能成功绑定。
- 服务端日志中的 `[Error] Invalid index parameter (bad entry point)`
  与 CEF 无关：移除 `cef.so` 后同样出现（疑似 mapandreas 旧插件）。
- 客户端只能跑 Windows：真机端到端（浏览器创建/渲染）无法在 Android 上验证，
  只能验证到"组件加载 + 端口绑定 + native 可调用"。
- 许可证 GPL-3.0：只能以独立 `.so` 聚合分发，且需随包提供对应源码。
