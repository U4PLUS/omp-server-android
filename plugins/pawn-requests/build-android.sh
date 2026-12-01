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
  -DANDROID_ABI=arm64-v8a \
  -DTARGET_ARCH=arm64 \
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
  -DCMAKE_CXX_FLAGS="-Wno-error=format -Wno-format -D__BYTE_ORDER=__ORDER_LITTLE_ENDIAN__ -D__LITTLE_ENDIAN=__ORDER_LITTLE_ENDIAN__ -D__BIG_ENDIAN=__ORDER_BIG_ENDIAN__"

# 与 streamer 相同的清理：SA-MP 插件基础设施可能注入 -m32（32 位 x86 遗留）和
# -Werror=format，在 arm64 下会破坏链接 / 把无害警告升级为错误。configure 后
# 从生成的 flags 文件里剥掉（不存在时无操作）。
grep -rl -- '-m32' "$SRC/android-build" --include='flags.make' 2>/dev/null \
  | xargs -r sed -i 's/ -m32//g' || true
grep -rl -- '-Werror=format' "$SRC/android-build" --include='flags.make' 2>/dev/null \
  | xargs -r sed -i 's/ -Werror=format//g' || true

cmake --build "$SRC/android-build" -j2
echo "输出: $SRC/android-build/requests.so"
