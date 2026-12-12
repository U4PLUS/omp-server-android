#!/usr/bin/env bash
# =============================================================================
# 构建 samp-cef open.mp 组件（arm64-v8a）——GitHub Actions 里跑
#
# 上游：https://github.com/zottce/samp-cef（GPL-3.0）
#   上游只编 i686 的服务器插件/组件，没有 arm64 目标；这里用 NDK + Rust
#   aarch64-linux-android 交叉编译，产出可直接放进 components/ 的 cef.so。
#
# 只用服务端：客户端 cef.asi（Windows x86）不在本脚本范围内。
#
# 依赖：
#   $OPEN_MP_ROOT          open.mp 源码（含 SDK 子模块与 lib/pawn）
#   $OMP_TOOLCHAIN_FILE    NDK 工具链（build/toolchain-arm64.cmake）
#   $ANDROID_NDK_HOME      NDK 根目录
#   rustup target aarch64-linux-android + cargo
#
# 产物：
#   plugins/samp-cef/cef.so    组件（open.mp components/）
#   plugins/samp-cef/cef.inc   Pawn 头文件
# =============================================================================
set -euo pipefail

SRC="$(cd "$(dirname "$0")" && pwd)"
REF="${SAMPCEF_REF:-f14fe4fa7f0d036edf445ba02b4bddd4cccac377}"
REPO="$SRC/src"
BUILD="$SRC/build-android"
JOBS="${SAMPCEF_JOBS:-4}"
API=26

log() { echo "==> [samp-cef] $*"; }

[ -n "${OMP_TOOLCHAIN_FILE:-}" ] && [ -f "$OMP_TOOLCHAIN_FILE" ] \
  || { echo "错误: OMP_TOOLCHAIN_FILE 未设置" >&2; exit 1; }
OPEN_MP_ROOT="${OPEN_MP_ROOT:-$(cd "$SRC/../../open.mp" && pwd)}"
[ -f "$OPEN_MP_ROOT/SDK/CMakeLists.txt" ] \
  || { echo "错误: OPEN_MP_ROOT 不是 open.mp 源码（$OPEN_MP_ROOT）" >&2; exit 1; }

NDK_BIN="${ANDROID_NDK_HOME:?ANDROID_NDK_HOME 未设置}/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC_TARGET="$NDK_BIN/aarch64-linux-android${API}-clang"
CXX_TARGET="$NDK_BIN/aarch64-linux-android${API}-clang++"
STRIP="$NDK_BIN/llvm-strip"
[ -x "$CC_TARGET" ] || { echo "错误: 找不到 $CC_TARGET" >&2; exit 1; }

MIRRORS=("https://gh-proxy.org/" "")

# ---- 1) 拉源码（固定 commit，避免协议漂移） ----
if [ ! -d "$REPO/.git" ]; then
  log "clone samp-cef $REF"
  rm -rf "$REPO"
  ok=0
  for m in "${MIRRORS[@]}"; do
    if git clone --filter=blob:none --no-checkout "${m}https://github.com/zottce/samp-cef.git" "$REPO" 2>/dev/null; then
      git -C "$REPO" checkout -q "$REF" && ok=1 && break
    fi
  done
  [ "$ok" = 1 ] || { echo "错误: samp-cef 克隆失败" >&2; exit 1; }
else
  log "源码已存在，跳过 clone"
fi

# ---- 1.5) 打本地补丁（幂等；上游固定 commit，补丁可直接 apply） ----
for p in "$SRC"/patches/*.patch; do
  [ -f "$p" ] || continue
  if git -C "$REPO" apply --check "$p" 2>/dev/null; then
    log "apply $(basename "$p")"
    git -C "$REPO" apply "$p"
  elif git -C "$REPO" apply --reverse --check "$p" 2>/dev/null; then
    log "补丁已存在: $(basename "$p")"
  else
    echo "错误: 补丁无法应用（源码已变？）: $p" >&2
    exit 1
  fi
done

# ---- 2) 版本宏对齐当前内核（仅影响组件自报版本，加载只查主版本号） ----
CML="$REPO/openmp-component/component/CMakeLists.txt"
if grep -q "OMP_VERSION_MINOR=5" "$CML"; then
  log "patch OMP_VERSION 1.5.8 -> 1.6.7"
  sed -i 's/OMP_VERSION_MINOR=5/OMP_VERSION_MINOR=6/; s/OMP_VERSION_PATCH=8/OMP_VERSION_PATCH=7/' "$CML"
fi

# ---- 2.5) 修补 cxxbridge 头文件查找 ----
# 实测（cargo 1.9x + cxx-build 1.0.194）落点是
#   <target>/<triple>/release/build/cef-openmp/<hash>/out/cxxbridge/include/cef-openmp/src/lib.rs.h
# 即多了一层 <hash> 目录；上游脚本写死 build/cef-openmp-*/out/... 因而找不到。
CXXCM="$REPO/openmp-component/component/copy_cxxbridge_header.cmake"
if ! grep -q OMP_ANDROID_CXXBRIDGE "$CXXCM"; then
  log "patch copy_cxxbridge_header.cmake（兼容 cef-openmp/<hash>/out 布局）"
  cat > "$CXXCM" <<'EOF'
# OMP_ANDROID_CXXBRIDGE: 兼容新旧两种 cargo 构建脚本输出布局。
file(GLOB CXXBRIDGE_HEADERS
	"${RUST_LIB_DIR}/build/cef-openmp/*/out/cxxbridge/include/cef-openmp/src/lib.rs.h"
	"${RUST_LIB_DIR}/build/cef-openmp-*/out/cxxbridge/include/cef-openmp/src/lib.rs.h"
	"${RUST_LIB_DIR}/../cxxbridge/cef-openmp/src/lib.rs.h"
)
list(LENGTH CXXBRIDGE_HEADERS CXXBRIDGE_HEADER_COUNT)
if(CXXBRIDGE_HEADER_COUNT EQUAL 0)
	file(GLOB_RECURSE CXXBRIDGE_HEADERS "${RUST_LIB_DIR}/build/cef-openmp/*/out/cxxbridge/include/*/src/*.h")
endif()
list(LENGTH CXXBRIDGE_HEADERS CXXBRIDGE_HEADER_COUNT)
if(CXXBRIDGE_HEADER_COUNT EQUAL 0)
	file(GLOB_RECURSE OMP_ALL_HEADERS "${RUST_LIB_DIR}/build/**/*.h")
	message(FATAL_ERROR "Could not find generated cxxbridge header under ${RUST_LIB_DIR}/build; candidates: ${OMP_ALL_HEADERS}")
endif()
list(SORT CXXBRIDGE_HEADERS)
list(GET CXXBRIDGE_HEADERS -1 CXXBRIDGE_HEADER)
file(MAKE_DIRECTORY "${GENERATED_INCLUDE_DIR}/cef-openmp/src")
file(COPY_FILE "${CXXBRIDGE_HEADER}" "${GENERATED_INCLUDE_DIR}/cef-openmp/src/lib.rs.h" ONLY_IF_DIFFERENT)
EOF
fi

# ---- 3) Rust 交叉编译环境（cc/ring/cxx-build 都读这些变量） ----
export CC_aarch64_linux_android="$CC_TARGET"
export CXX_aarch64_linux_android="$CXX_TARGET"
export AR_aarch64_linux_android="$NDK_BIN/llvm-ar"
export RANLIB_aarch64_linux_android="$NDK_BIN/llvm-ranlib"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_TARGET"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$SRC/cargo-target}"

rustup target add aarch64-linux-android >/dev/null 2>&1 || true
command -v cargo >/dev/null || { echo "错误: 缺少 cargo" >&2; exit 1; }

# ---- 3.5) 诊断模式：只编 Rust，打印 cxxbridge 头文件实际落点 ----
if [ "${1:-}" = "--setup-only" ]; then
  log "diagnose: cargo build"
  ( cd "$REPO" && cargo build --release \
      --manifest-path "$REPO/openmp-component/Cargo.toml" \
      --target aarch64-linux-android ) || true
  log "target dirs"
  ls "$CARGO_TARGET_DIR/aarch64-linux-android/release" 2>/dev/null | head
  log "build script out dirs"
  ls "$CARGO_TARGET_DIR/aarch64-linux-android/release/build" 2>/dev/null | head -20
  log "headers under target"
  find "$CARGO_TARGET_DIR" -name '*.h' 2>/dev/null | head -20
  log "cxxbridge dirs"
  find "$CARGO_TARGET_DIR" -type d -name 'cxxbridge*' 2>/dev/null | head -20
  exit 0
fi

# ---- 4) CMake 配置 + 构建（gRPC 扩展关闭） ----
log "cmake configure"
rm -rf "$BUILD"
cmake -S "$REPO/openmp-component/component" -B "$BUILD" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$OMP_TOOLCHAIN_FILE" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM="android-${API}" \
  -DANDROID_STL=c++_shared \
  -DCMAKE_BUILD_TYPE=Release \
  -DOPEN_MP_ROOT="$OPEN_MP_ROOT" \
  -DSAMP_CEF_RUST_TARGET=aarch64-linux-android \
  -DSAMP_CEF_ENABLE_GRPC_EXT=OFF

log "cmake build (jobs=$JOBS)"
cmake --build "$BUILD" --target cef --parallel "$JOBS"

SO="$BUILD/cef.so"
[ -f "$SO" ] || { echo "错误: 未找到 cef.so" >&2; exit 1; }
[ -x "$STRIP" ] && "$STRIP" --strip-unneeded "$SO" || true
cp "$SO" "$SRC/cef.so"
cp "$REPO/server/cef.inc" "$SRC/cef.inc"

log "完成: $(ls -l "$SRC/cef.so" | awk '{print $5}') B"
