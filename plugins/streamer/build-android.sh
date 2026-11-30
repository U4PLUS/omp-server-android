#!/usr/bin/env bash
# Streamer Android arm64 构建脚本
# 环境变量：
#   TOOLCHAIN / OMP_TOOLCHAIN_FILE  CMake 工具链文件（默认 build/toolchain-arm64.cmake）
# 注意：本插件依赖 lib/eigen、lib/boost、lib/omp-gdk、lib/omp-network、
#       lib/samp-plugin-sdk、lib/omp-sdk（均未 vendored）。缺失时跳过并警告。
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SRC/../.." && pwd)"
TOOLCHAIN="${OMP_TOOLCHAIN_FILE:-${TOOLCHAIN:-$REPO_ROOT/build/toolchain-arm64.cmake}}"

# 检查必需的 vendored 依赖（submodule 未提交进仓库）
missing=0
for d in lib/eigen lib/boost lib/omp-gdk lib/omp-network lib/samp-plugin-sdk lib/omp-sdk; do
  if [ ! -d "$SRC/$d" ]; then
    echo "缺少依赖: $SRC/$d" >&2; missing=1
  fi
done
if [ "$missing" -eq 1 ]; then
  echo "跳过 streamer: 重型依赖 (eigen/boost/omp-gdk/omp-network/samp-plugin-sdk/omp-sdk) 未 vendored，" \
       "CI 无法源码构建。如需构建请先填充上述 lib/ 目录。" >&2
  exit 0
fi

rm -rf "$SRC/android-build"
cmake -S "$SRC" -B "$SRC/android-build" \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DCMAKE_BUILD_TYPE=Release \
  -DANDROID_ABI=arm64-v8a \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_C_FLAGS="-DLINUX=1 -DHAVE_STDINT_H=1" \
  -DCMAKE_CXX_FLAGS="-DLINUX=1 -DHAVE_STDINT_H=1 -DGLM_FORCE_PURE -D_LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION -Wno-enum-constexpr-conversion -include $SRC/omp_android_fix.h"
cmake --build "$SRC/android-build" -j2 --verbose
echo "输出: $SRC/android-build/bin/streamer.so"
