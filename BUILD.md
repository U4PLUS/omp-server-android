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
./build/build-apk.sh
# 产物: android-app/build/omp-server-android.apk
```

`build/build-native.sh --skip-existing`：若 `components-bundle/` 已存在则跳过
（混合模式，复用上次构建/下载的 bundle，只重跑打包）。

## 混合来源策略

- **内核 + 22 组件 + pawncc**：CI 上**每次从源码构建**（`build/build-native.sh`），同时验证代码可用性。
- **第三方插件**：
  - 轻依赖（filemanager、mapandreas、sscanf）：从源码构建，接入 bundle。
  - 重依赖（sampvoice、streamer、pawn-requests）：依赖未 vendored 的第三方库
    （omp-net / omp-gdk / eigen / boost / cpprestsdk），依赖缺失时**自动跳过并警告**，不阻塞整体构建。
    如需本地构建，先填充各自 `lib/` 目录或设置对应环境变量（见插件脚本注释）。
- **frpc / libcpprest / libc++_shared**：上游预编译件 / NDK 自带，不参与源码构建。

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

- `omp-server-android.apk` —— 完整成品（含 FRPC、pawncc、全部组件），装即用
- `components-bundle.zip` —— 源码构建产物，供混合模式 / 本地打包复用

## 下载加速

从 GitHub 下载（Release 资产 / 源码）直连失败时，可在原始链接前加加速站前缀
`https://gh-proxy.org/`，例如：
`https://gh-proxy.org/https://github.com/U4PLUS/omp-server-android/releases/download/...`
