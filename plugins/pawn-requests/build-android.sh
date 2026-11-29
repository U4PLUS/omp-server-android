#!/usr/bin/env bash
# pawn-requests Android arm64 构建脚本
# 依赖（重型，需预编译产物）：cpprestsdk、boost、openssl、zlib。
# 这些未 vendored，默认走本地布局 /home/dsh/... 或 /tmp/openssl。
# 环境变量：
#   TOOLCHAIN / OMP_TOOLCHAIN_FILE  CMake 工具链文件（默认 build/toolchain-arm64.cmake）
#   OMP_PLUGIN_DEPS                 依赖根（默认 /home/dsh/omp-server-android/plugins）
#   OMP_PLUGIN_OPENSSL              openssl 根（默认 /tmp/openssl-3.0.13）
# 依赖缺失时跳过并警告，不阻塞整体构建。
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SRC/../.." && pwd)"
TOOLCHAIN="${OMP_TOOLCHAIN_FILE:-${TOOLCHAIN:-$REPO_ROOT/build/toolchain-arm64.cmake}}"
DEPS="${OMP_PLUGIN_DEPS:-/home/dsh/omp-server-android/plugins}"

CPPREST="$DEPS/cpprestsdk-install/lib/libcpprest.so.2.10"
BOOST="$DEPS/boost_1_78_0/stage/lib/libboost_system.a"
if [ ! -f "$CPPREST" ] || [ ! -f "$BOOST" ]; then
  echo "跳过 pawn-requests: 缺少重型依赖 (cpprestsdk/boost)。预期 $DEPS 下有" \
       "cpprestsdk-install/、boost_1_78_0/ 等。如需构建请先准备并设置 OMP_PLUGIN_DEPS。" >&2
  exit 0
fi

rm -rf "$SRC/android-build"
cmake -S "$SRC" -B "$SRC/android-build" \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DCMAKE_BUILD_TYPE=Release \
  -DANDROID_ABI=arm64-v8a
cmake --build "$SRC/android-build" -j2
echo "输出: $SRC/android-build/requests.so"
