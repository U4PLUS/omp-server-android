#!/usr/bin/env bash
# FileManager Android arm64 构建脚本
# 环境变量（均可在调用前覆盖，未设置时用 NDK 官方 clang++ 默认值）：
#   CXX / CLANGPP   C++ 交叉编译器（默认取 NDK 的 aarch64-linux-android* clang++）
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"

# NDK 定位（复用标准 ANDROID_NDK_HOME；也可由外部直接给 CXX）
NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$CXX" ] && [ -z "$CLANGPP" ]; then
  if [ -n "$NDK" ]; then
    HOST_TAG="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
    # NDK 统一用 prebuilt/linux-x86_64（即便宿主 arm64，只要有可运行 clang）
    for tag in "$HOST_TAG" linux-x86_64; do
      if [ -x "$NDK/toolchains/llvm/prebuilt/$tag/bin/clang++" ]; then
        CLANGPP="$NDK/toolchains/llvm/prebuilt/$tag/bin/clang++"
        break
      fi
    done
  fi
fi
CLANGPP="${CLANGPP:-$CXX}"
[ -n "$CLANGPP" ] || { echo "错误: 无法定位 clang++，请设置 ANDROID_NDK_HOME 或 CXX/CLANGPP" >&2; exit 1; }

OUT="$SRC/filemanager.so"

echo "=== 编译 FileManager (arm64) ===  clang++=$CLANGPP"
"$CLANGPP" \
    -std=c++11 \
    -O2 \
    -fPIC \
    -fvisibility=hidden \
    -target aarch64-linux-android26 \
    -DLINUX \
    -DAARCH64 \
    -DHAVE_STDINT_H \
    -D__BYTE_ORDER=__ORDER_LITTLE_ENDIAN__ \
    -D__LITTLE_ENDIAN=__ORDER_LITTLE_ENDIAN__ \
    -D__BIG_ENDIAN=__ORDER_BIG_ENDIAN__ \
    -DFILEMANAGER_VERSION='"1.4-arm64"' \
    -I"$SRC" \
    "$SRC/FileManager/filemanager.cpp" \
    "$SRC/SDK/amxplugin.cpp" \
    -shared \
    -o "$OUT"

echo "输出: $OUT"
ls -lh "$OUT" | awk '{print "大小:", $5}'
