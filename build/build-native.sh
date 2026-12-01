#!/usr/bin/env bash
# =============================================================================
# 从源码构建 open.mp Android arm64 全部 native 产物，汇总成 components-bundle/
#
# 产物（与旧 Release 的 components-bundle.zip 布局一致）：
#   components-bundle/server/omp-server          内核可执行（打包时改名为 libompserver.so）
#   components-bundle/server/components/*.so     全部组件（22 个）
#   components-bundle/pawn-tools/pawncc          Pawn 编译器（arm64，设备上跑）
#   components-bundle/pawn-tools/libpawnc.so     Pawn 编译器运行时库
#   components-bundle/libcxx/libc++_shared.so    从 NDK 拷贝
#   components-bundle/frpc-bin/frpc              FRP 客户端（若 tools/frpc 已备好，可选）
#   components-bundle/cpprest/libcpprest.so.2.10 cpprest（若已备好，可选）
#
# 依赖环境：
#   ANDROID_NDK_HOME  指向官方 Android NDK (r25+)   —— 必需
#   conan             Conan 2.x（pip install conan）  —— 必需
#   cmake / ninja     构建系统                        —— 必需
#
# 用法：
#   ./build/build-native.sh                 # 从源码全量构建
#   ./build/build-native.sh --skip-existing # 若 bundle 已存在则跳过（混合模式复用）
# =============================================================================
set -euo pipefail

# ---- 路径 ----
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OMP_SRC="$ROOT/open.mp"
BUNDLE="$ROOT/components-bundle"
BUILD_DIR="$ROOT/build/native"
TOOLCHAIN="$ROOT/build/toolchain-arm64.cmake"
PLUGINS_DIR="$ROOT/plugins"

SKIP_EXISTING=0
for arg in "$@"; do
  case "$arg" in
    --skip-existing) SKIP_EXISTING=1 ;;
    *) echo "未知参数: $arg" >&2; exit 1 ;;
  esac
done

# ---- 环境检查 ----
log() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
die() { printf '\033[1;31m错误: %s\033[0m\n' "$*" >&2; exit 1; }

[ -n "${ANDROID_NDK_HOME:-}" ] || die "ANDROID_NDK_HOME 未设置，请指向官方 Android NDK 根目录"
[ -d "$ANDROID_NDK_HOME" ] || die "ANDROID_NDK_HOME 不是有效目录: $ANDROID_NDK_HOME"
[ -f "$TOOLCHAIN" ] || die "找不到工具链文件: $TOOLCHAIN"
command -v cmake >/dev/null || die "缺少 cmake"
command -v conan >/dev/null || die "缺少 conan (pip install 'conan<2' 或 conan 2.x，见 BUILD.md)"
command -v ninja >/dev/null || die "缺少 ninja-build"

# 供插件脚本与 cmake 复用
export ANDROID_NDK_HOME
export OMP_TOOLCHAIN_FILE="$TOOLCHAIN"

# ---- 混合模式：bundle 已存在则跳过 ----
if [ "$SKIP_EXISTING" -eq 1 ] && [ -f "$BUNDLE/server/omp-server" ]; then
  log "bundle 已存在 ($BUNDLE/server/omp-server)，--skip-existing 跳过构建"
  exit 0
fi

log "清理旧构建目录与 bundle"
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR" "$BUNDLE/server/components" "$BUNDLE/pawn-tools" "$BUNDLE/libcxx"

# =============================================================================
# [1/4] 内核 + 组件（conan 依赖在 configure 阶段自动 install --build=missing）
# =============================================================================
log "[1/4] 配置 open.mp 内核 + 组件 (CMake + Conan + NDK)"
# TARGET_BUILD_ARCH 传空：根 CMakeLists 的 Linux 分支会把该 cache 默认成 x86，
# 导致 -m32 与 -march=x86 混进 aarch64 编译命令（clang 直接报错）。
# 空值 → root 不加 -m32、SDK 不加 -march；conan-omp.cmake 会按 ANDROID_ABI
# 在自己作用域内检测出 armv8（Conan profile 走的是 ANDROID_ABI 分支，不受影响）。
cmake -S "$OMP_SRC" -B "$BUILD_DIR/omp" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DTARGET_BUILD_ARCH= \
  -DANDROID_ABI=arm64-v8a \
  -DBUILD_SERVER=ON \
  -DBUILD_PAWN_COMPONENT=ON \
  -DBUILD_LEGACY_COMPONENTS=ON \
  -DBUILD_SQLITE_COMPONENT=ON \
  -DBUILD_UNICODE_COMPONENT=OFF \
  -DBUILD_TEST_COMPONENTS=OFF \
  -DBUILD_FIXES_COMPONENT=OFF

log "[1/4] 编译内核 (Server → omp-server)"
cmake --build "$BUILD_DIR/omp" --target Server -j "$(nproc 2>/dev/null || echo 4)"

log "[1/4] 编译全部组件"
# 组件目标名 = 目录名（如 Pawn, Vehicles, ...），逐个构建；产出 <name>.so
COMPONENTS=(Pawn Vehicles Classes Checkpoints GangZones Menus Objects Pickups
            TextDraws TextLabels Timers Variables Actors Console CustomModels
            Databases Dialogs LegacyConfig LegacyNetwork NPCs Recordings)
for comp in "${COMPONENTS[@]}"; do
  cmake --build "$BUILD_DIR/omp" --target "$comp" -j "$(nproc 2>/dev/null || echo 4)"
done

log "[1/4] 汇总内核与组件到 bundle"
# open.mp 的 Server/CMakeLists.txt 把输出统一重定向到 Output/<Config>/Server/
# （内核 omp-server 直接放那，组件 .so 放其 components/ 子目录，PREFIX=""）。
cp "$BUILD_DIR/omp/Output/Release/Server/omp-server" "$BUNDLE/server/omp-server"
find "$BUILD_DIR/omp/Output/Release/Server/components" -name '*.so' \
  -exec cp {} "$BUNDLE/server/components/" \;
echo "components: $(ls "$BUNDLE/server/components" | wc -l) 个 .so"

# =============================================================================
# [2/4] Pawn 编译器 pawncc（独立 CMake 子项目，arm64，设备上运行）
# =============================================================================
log "[2/4] 配置 Pawn 编译器 (pawncc)"
PAWN_CC_SRC="$OMP_SRC/lib/pawn/source/compiler"
cmake -S "$PAWN_CC_SRC" -B "$BUILD_DIR/pawncc" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DANDROID_ABI=arm64-v8a

log "[2/4] 编译 pawncc + libpawnc"
cmake --build "$BUILD_DIR/pawncc" --target pawncc -j "$(nproc 2>/dev/null || echo 4)"

cp "$BUILD_DIR/pawncc/pawncc" "$BUNDLE/pawn-tools/pawncc"
# libpawnc 在本 CMake 里是静态库 (libpawnc.a)，不产出 .so；
# 打包阶段若存在 libpawnc.so（来自预编译 bundle）会另行附带，这里不强求。
find "$BUILD_DIR/pawncc" -name 'libpawnc.so*' -exec cp {} "$BUNDLE/pawn-tools/" \; 2>/dev/null || true

# =============================================================================
# [3/4] 第三方插件（复用各自的 build-android.sh，已改造为读环境变量）
#   轻依赖插件（filemanager/mapandreas/sscanf）CI 可源码构建；
#   重依赖插件（sampvoice/streamer/pawn-requests）依赖缺失时脚本自行跳过并警告，
#   不阻塞 bundle 构建（符合混合来源策略）。
# =============================================================================
log "[3/4] 构建第三方插件"
PLUGIN_OUT="$BUNDLE/server/components"
mkdir -p "$PLUGIN_OUT"
export OMP_TOOLCHAIN_FILE="$TOOLCHAIN"
export OMP_SDK="$OMP_SRC"

# pawn-requests 需要预编译好的 cpprestsdk/boost/openssl/zlib。CI 里现场为
# Android arm64 交叉编译这些依赖（源码构建，无需主机预装）。失败仅警告，
# pawn-requests 的 build-android.sh 会因依赖缺失自行跳过。
if [ -x "$ROOT/build/build-pawnreq-deps.sh" ] || [ -f "$ROOT/build/build-pawnreq-deps.sh" ]; then
  if [ -f "$ROOT/build/build-pawnreq-deps.sh" ] && [ -d "$PLUGINS_DIR/pawn-requests" ]; then
    log "  预构建 pawn-requests 依赖 (cpprestsdk/boost/openssl/zlib)"
    DEP_LOG="$BUILD_DIR/pawnreq-deps.log"
    if bash "$ROOT/build/build-pawnreq-deps.sh" 2>&1 | tee "$DEP_LOG"; then
      _pdeps="$(sed -n 's/^OMP_PLUGIN_DEPS=//p' "$DEP_LOG" | tail -1)"
      _popenssl="$(sed -n 's/^OMP_PLUGIN_OPENSSL=//p' "$DEP_LOG" | tail -1)"
      [ -n "$_pdeps" ] && export OMP_PLUGIN_DEPS="$_pdeps"
      [ -n "$_popenssl" ] && export OMP_PLUGIN_OPENSSL="$_popenssl"
      echo "  OMP_PLUGIN_DEPS=$OMP_PLUGIN_DEPS"
      echo "  OMP_PLUGIN_OPENSSL=$OMP_PLUGIN_OPENSSL"
    else
      echo "  警告: pawn-requests 依赖构建失败，跳过该插件（不影响其余产物）" >&2
      tail -40 "$DEP_LOG" >&2 || true
    fi
  fi
fi

for pdir in "$PLUGINS_DIR"/*/; do
  pname="$(basename "$pdir")"
  script="$pdir/build-android.sh"
  [ -f "$script" ] || { echo "  跳过 $pname（无 build-android.sh）"; continue; }
  log "  构建插件: $pname"
  if ! bash "$script"; then
    echo "  警告: 插件 $pname 构建未成功（依赖缺失或出错），已跳过，不影响其余产物" >&2
    continue
  fi
  # 收集该插件产出的 .so 到 bundle/components（各插件 .so 落在各自目录/build 子目录）
  find "$pdir" -maxdepth 3 -name '*.so' -newermt '-10 minutes' \
    -exec cp {} "$PLUGIN_OUT/" \; 2>/dev/null || true
done

# 如果 pawn-requests 依赖构建成功，把 libcpprest.so.2.10 拷到 bundle/cpprest/
# 供 APK 打包时随 libc++_shared.so 一起放入 native libs
if [ -n "${OMP_PLUGIN_DEPS:-}" ] && [ -f "$OMP_PLUGIN_DEPS/cpprestsdk-install/lib/libcpprest.so.2.10" ]; then
  mkdir -p "$BUNDLE/cpprest"
  cp "$OMP_PLUGIN_DEPS/cpprestsdk-install/lib/libcpprest.so.2.10" "$BUNDLE/cpprest/libcpprest.so.2.10"
  echo "  已附带 libcpprest.so.2.10 (来自 pawn-requests 依赖构建)"
fi

# =============================================================================
# [4/4] 运行时库与可选预编译件
# =============================================================================
log "[4/4] 附带 libc++_shared.so (来自 NDK)"
LIBCXX_SRC="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"
[ -f "$LIBCXX_SRC" ] || LIBCXX_SRC="$(find "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt" \
  -path '*aarch64-linux-android/libc++_shared.so' 2>/dev/null | head -n1)"
[ -n "$LIBCXX_SRC" ] && [ -f "$LIBCXX_SRC" ] \
  && cp "$LIBCXX_SRC" "$BUNDLE/libcxx/libc++_shared.so" \
  || echo "  警告: 未找到 NDK libc++_shared.so，打包阶段需另行提供"

# frpc / libcpprest 为上游预编译件，非本脚本职责；若本地 tools/ 已备好则拷入
for pair in "tools/frpc:frpc-bin/frpc" "tools/libcpprest.so.2.10:cpprest/libcpprest.so.2.10"; do
  src="$ROOT/${pair%%:*}"; dst="$BUNDLE/${pair##*:}"
  if [ -f "$src" ]; then
    mkdir -p "$(dirname "$dst")"; cp "$src" "$dst"; echo "  已附带 $(basename "$dst")"
  else
    echo "  提示: 未找到预编译件 $src（frpc/cpprest 由打包或上游 Release 提供）"
  fi
done

# =============================================================================
# 汇总
# =============================================================================
log "native 构建完成，bundle 内容:"
find "$BUNDLE" -type f | sort | sed 's/^/  /'
echo
echo "components-bundle 就绪: $BUNDLE"
echo "下一步: ./build/build-apk.sh 或 ./android-app/build-kotlin-apk.sh 打包 APK"
