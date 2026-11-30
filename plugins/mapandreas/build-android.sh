#!/usr/bin/env bash
# MapAndreas Android arm64 构建脚本
# 环境变量（均可在调用前覆盖）：
#   CXX / CLANGPP     C++ 交叉编译器（默认取 NDK clang++）
#   SAMPSDK_DIR       SA-MP plugin SDK 根目录（含 amx/、amxplugin.cpp）
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"

# SDK 默认复用 pawn-requests 自带的 samp-plugin-sdk（同仓库内，CI 可用）
SDK="${SAMPSDK_DIR:-$(cd "$SRC/../pawn-requests/lib/samp-plugin-sdk" && pwd)}"
[ -f "$SDK/amxplugin.cpp" ] || { echo "错误: 找不到 samp-plugin-sdk ($SDK/amxplugin.cpp)，请设置 SAMPSDK_DIR" >&2; exit 1; }

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$CXX" ] && [ -z "$CLANGPP" ]; then
  if [ -n "$NDK" ]; then
    for tag in "$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)" linux-x86_64; do
      if [ -x "$NDK/toolchains/llvm/prebuilt/$tag/bin/clang++" ]; then
        CLANGPP="$NDK/toolchains/llvm/prebuilt/$tag/bin/clang++"; break
      fi
    done
  fi
fi
CLANGPP="${CLANGPP:-$CXX}"
[ -n "$CLANGPP" ] || { echo "错误: 无法定位 clang++，请设置 ANDROID_NDK_HOME 或 CXX/CLANGPP" >&2; exit 1; }

echo "=== 编译 MapAndreas (arm64) ===  clang++=$CLANGPP  SDK=$SDK"
"$CLANGPP" -std=c++17 -fPIC -shared \
  -target aarch64-linux-android26 \
  -DLINUX=1 -DHAVE_STDINT_H=1 -include alloca.h \
  -D__BYTE_ORDER=__ORDER_LITTLE_ENDIAN__ \
  -D__LITTLE_ENDIAN=__ORDER_LITTLE_ENDIAN__ \
  -D__BIG_ENDIAN=__ORDER_BIG_ENDIAN__ \
  -I "$SRC/src" -I "$SDK" -I "$SDK/amx" \
  "$SRC/src/MapAndreas.cpp" "$SRC/src/natives.cpp" "$SRC/src/plugin.cpp" \
  "$SDK/amxplugin.cpp" \
  -o "$SRC/mapandreas.so"
echo "输出: $SRC/mapandreas.so"
