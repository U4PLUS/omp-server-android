#!/usr/bin/env bash
# =============================================================================
# 构建 omp-mysql（open.mp 原生 MySQL 组件，arm64-v8a）——GitHub Actions 里跑
#
# 上游：https://github.com/Mac-Andreas/omp-MySQL（MIT）
#   官方只发 Linux glibc 产物（NEEDED libssl.so.3/libc.so.6 + GLIBC_2.34），
#   Android bionic 无法加载，因此这里用 NDK 从源码重编。
#
# 依赖（由 build/build-pawnreq-deps.sh 预构建，环境变量给出）：
#   $OMP_PLUGIN_DEPS/openssl/{include, libssl.a, libcrypto.a}   OpenSSL 3.0.13 静态
#   $OMP_TOOLCHAIN_FILE                                          NDK 工具链
#
# 产物：
#   plugins/mysql/omp-mysql.so    组件本体（MariaDB Connector/C + OpenSSL 静态链入）
#   plugins/mysql/omp-mysql.inc   Pawn 头文件（随包/内置 include 一起分发）
# =============================================================================
set -euo pipefail

SRC="$(cd "$(dirname "$0")" && pwd)"
VERSION="${MYSQL_VERSION:-v1.1.0}"
REPO="$SRC/src"
BUILD="$SRC/build-android"
JOBS="${MYSQL_JOBS:-2}"

log() { echo "==> [mysql] $*"; }

DEPS="${OMP_PLUGIN_DEPS:-}"
[ -n "$DEPS" ] && [ -f "$DEPS/openssl/libssl.a" ] \
  || { echo "错误: 缺少 OpenSSL 静态库（OMP_PLUGIN_DEPS=$DEPS）" >&2; exit 1; }
[ -n "${OMP_TOOLCHAIN_FILE:-}" ] && [ -f "$OMP_TOOLCHAIN_FILE" ] \
  || { echo "错误: OMP_TOOLCHAIN_FILE 未设置" >&2; exit 1; }

# ---- 1) 拉源码（含子模块：open.mp-sdk / pawn / pawn-natives / argon2 / mariadb） ----
if [ ! -d "$REPO/libs/mariadb-connector-c" ] || [ ! -d "$REPO/sdk" ] || [ ! -d "$REPO/pawn-natives" ]; then
  log "clone omp-MySQL $VERSION（含子模块）"
  rm -rf "$REPO"
  git clone --depth 1 --branch "$VERSION" \
    --recurse-submodules --shallow-submodules --jobs 4 \
    https://github.com/Mac-Andreas/omp-MySQL.git "$REPO"
else
  log "源码已存在，跳过 clone"
fi

# ---- 1.5) 修补 Pawn 的 sclinux.h：bionic 不提供 __BYTE_ORDER ----
SCLINUX="$REPO/pawn/source/linux/sclinux.h"
if [ -f "$SCLINUX" ] && ! grep -q OMP_ANDROID_BYTE_ORDER "$SCLINUX"; then
  log "patch sclinux.h：补 __BYTE_ORDER/__LITTLE_ENDIAN"
  _tmp="$SCLINUX.omptmp"
  {
    echo '/* OMP_ANDROID_BYTE_ORDER: bionic 不定义 __BYTE_ORDER，显式补小端 */'
    echo '#if defined(__ANDROID__)'
    echo '#  if !defined(__BYTE_ORDER)'
    echo '#    define __BYTE_ORDER 1234'
    echo '#  endif'
    echo '#  if !defined(__LITTLE_ENDIAN)'
    echo '#    define __LITTLE_ENDIAN 1234'
    echo '#  endif'
    echo '#  if !defined(__BIG_ENDIAN)'
    echo '#    define __BIG_ENDIAN 4321'
    echo '#  endif'
    echo '#endif'
    cat "$SCLINUX"
  } > "$_tmp" && mv "$_tmp" "$SCLINUX"
fi

# ---- 2) CMake 配置（NDK 工具链 + 静态 OpenSSL） ----
# 注意：上游 CMakeLists 会强制 WITH_SSL=OPENSSL / WITH_CURL=OFF / ZSTD=OFF，
# 并把 MariaDB Connector/C 静态链入，因此产物除 libc++_shared 外自包含。
log "cmake configure"
rm -rf "$BUILD"
cmake -S "$REPO" -B "$BUILD" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$OMP_TOOLCHAIN_FILE" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-26 \
  -DANDROID_STL=c++_shared \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DOPENSSL_ROOT_DIR="$DEPS/openssl" \
  -DOPENSSL_INCLUDE_DIR="$DEPS/openssl/include" \
  -DOPENSSL_SSL_LIBRARY="$DEPS/openssl/libssl.a" \
  -DOPENSSL_CRYPTO_LIBRARY="$DEPS/openssl/libcrypto.a" \
  -DCMAKE_SHARED_LINKER_FLAGS="-Wl,--exclude-libs,ALL -Wl,--gc-sections"

log "cmake build (jobs=$JOBS)"
cmake --build "$BUILD" --parallel "$JOBS"

# ---- 3) 收集产物 ----
SO="$BUILD/omp-mysql.so"
[ -f "$SO" ] || SO="$(find "$BUILD" -maxdepth 3 -name 'omp-mysql.so' | head -1)"
[ -f "$SO" ] || { echo "错误: 未找到 omp-mysql.so" >&2; exit 1; }

STRIP="${ANDROID_NDK_HOME:-}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
# 先在构建树里 strip，再复制：build-native.sh 会按 maxdepth 3 收集 *.so，
# 若构建树里的未 strip 副本留在原地，会覆盖掉同名成品（曾导致 12.6MB 的包）。
if [ -x "$STRIP" ]; then
  "$STRIP" --strip-unneeded "$SO" || true
fi
cp "$SO" "$SRC/omp-mysql.so"

if [ -f "$REPO/include/omp-mysql.inc" ]; then
  cp "$REPO/include/omp-mysql.inc" "$SRC/omp-mysql.inc"
fi

log "完成: $(ls -l "$SRC/omp-mysql.so" | awk '{print $5}') B"
