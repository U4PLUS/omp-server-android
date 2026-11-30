#!/usr/bin/env bash
# SampVoice Android arm64 构建脚本
# 环境变量：
#   TOOLCHAIN / OMP_TOOLCHAIN_FILE  CMake 工具链文件（默认 build/toolchain-arm64.cmake）
#   OMP_SDK                         open.mp SDK 根目录（默认 <repo>/open.mp）
# 注意：本插件依赖 lib/omp-net（未 vendored）。若缺失则跳过并警告，不阻塞整体构建。
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SRC/../.." && pwd)"
TOOLCHAIN="${OMP_TOOLCHAIN_FILE:-${TOOLCHAIN:-$REPO_ROOT/build/toolchain-arm64.cmake}}"
OMP_SDK="${OMP_SDK:-$REPO_ROOT/open.mp}"

# omp-net 缺失则无法构建（submodule 未 vendored 到仓库）
if [ ! -d "$SRC/lib/omp-net" ]; then
  echo "跳过 sampvoice: 缺少 lib/omp-net（重型依赖未 vendored，CI 无法源码构建）。" \
       "如需构建请先填充 $SRC/lib/{omp-sdk,omp-net}。" >&2
  exit 0
fi

# 1. 用本地 open.mp SDK 补 omp-sdk 头与 header-only 库
if [ -d "$OMP_SDK/SDK/include" ]; then
  rm -rf "$SRC/lib/omp-sdk/include.vendored"
  if [ -d "$SRC/lib/omp-sdk/include" ] && [ ! -L "$SRC/lib/omp-sdk/include" ]; then
    mv "$SRC/lib/omp-sdk/include" "$SRC/lib/omp-sdk/include.vendored" 2>/dev/null || true
  fi
  rm -rf "$SRC/lib/omp-sdk/include"
  cp -r "$OMP_SDK/SDK/include" "$SRC/lib/omp-sdk/include"
fi
for d in glm robin-hood-hashing span-lite string-view-lite; do
  if [ ! -f "$SRC/lib/omp-sdk/lib/$d/CMakeLists.txt" ] && [ -d "$OMP_SDK/SDK/lib/$d" ]; then
    rm -rf "$SRC/lib/omp-sdk/lib/$d"
    cp -r "$OMP_SDK/SDK/lib/$d" "$SRC/lib/omp-sdk/lib/$d"
  fi
done

# 2. CMake 配置 + 构建
rm -rf "$SRC/android-build"
cmake -S "$SRC" -B "$SRC/android-build" \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DCMAKE_BUILD_TYPE=Release \
  -DANDROID_ABI=arm64-v8a \
  -DBUILD_CLIENT=OFF \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_CXX_FLAGS="-D__BYTE_ORDER=__ORDER_LITTLE_ENDIAN__ -D__LITTLE_ENDIAN=__ORDER_LITTLE_ENDIAN__ -D__BIG_ENDIAN=__ORDER_BIG_ENDIAN__ -Wno-format-security -Wno-error=format-security -Wno-format"
cmake --build "$SRC/android-build" -j2
echo "输出: $SRC/android-build/server/sampvoice.so"
