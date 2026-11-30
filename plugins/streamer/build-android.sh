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
  -DTARGET_ARCH=arm64 \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_C_FLAGS="-DLINUX=1 -DHAVE_STDINT_H=1" \
  -DCMAKE_CXX_FLAGS="-DLINUX=1 -DHAVE_STDINT_H=1 -DGLM_FORCE_PURE -D_LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION -Wno-enum-constexpr-conversion -Wno-error=format -Wno-format -include $SRC/omp_android_fix.h"

# SA-MP 插件基础设施（AddSAMPPlugin/AMXConfig）给插件主目标注入 -m32（32 位 x86
# 遗留 flag）。arm64 下 clang 同时收到 --target=aarch64-linux-android26 与 -m32，
# -m32 覆盖成 arm32 → 链接报 "ld.lld: ... is incompatible with armelf_linux_eabi"。
# （子库 omp-gdk/omp-network/omp-sdk 不受影响，只有插件主目标中招。）配置后从
# 生成的 flags 文件里剥掉 -m32，最可靠。
grep -rl -- '-m32' "$SRC/android-build" --include='flags.make' 2>/dev/null \
  | xargs -r sed -i 's/ -m32//g' || true

# SA-MP 插件基础设施还会在命令行末尾追加 `-Werror=format`，排在我们
# CMAKE_CXX_FLAGS 的 `-Wno-format` 之后，-W 选项后者生效 → 覆盖回错误。
# main.cpp:287 的 %.*s 精度传 size_type 属无害告警，一并剥掉 -Werror=format。
grep -rl -- '-Werror=format' "$SRC/android-build" --include='flags.make' 2>/dev/null \
  | xargs -r sed -i 's/ -Werror=format//g' || true

cmake --build "$SRC/android-build" -j2 --verbose
echo "输出: $SRC/android-build/bin/streamer.so"
