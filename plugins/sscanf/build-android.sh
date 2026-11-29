#!/usr/bin/env bash
# sscanf Android arm64 构建脚本（作为 open.mp COMPONENT 构建）
# 依赖：subhook (vendored)、amx (vendored)、以及 header-only 库
#       glm / robin-hood-hashing / span-lite / string-view-lite / open.mp include，
#       这些全部取自 open.mp/SDK（CI 可用，无需 vendoring）。
# 环境变量：
#   TOOLCHAIN / OMP_TOOLCHAIN_FILE  CMake 工具链文件（默认 build/toolchain-arm64.cmake）
#   OMP_SDK                         open.mp SDK 根目录（默认 <repo>/open.mp）
set -e
SRC="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SRC/../.." && pwd)"
TOOLCHAIN="${OMP_TOOLCHAIN_FILE:-${TOOLCHAIN:-$REPO_ROOT/build/toolchain-arm64.cmake}}"
OMP_SDK="${OMP_SDK:-$REPO_ROOT/open.mp}"
SDK_INC="$OMP_SDK/SDK/include"
SDK_LIB="$OMP_SDK/SDK/lib"

[ -d "$SDK_INC" ] || { echo "错误: 找不到 open.mp SDK include ($SDK_INC)，请设置 OMP_SDK" >&2; exit 1; }

# 补齐 CMakeLists-android.txt 期望的相对 include 路径（软链到 SDK 的 header-only 库）
link_hdr() { # $1=目标相对名 $2=SDK 库目录名
  local dest="$SRC/$1" srcd="$SDK_LIB/$2"
  [ -d "$srcd" ] || { echo "错误: SDK 缺少 header-only 库 $srcd" >&2; exit 1; }
  if [ ! -e "$dest" ]; then ln -s "$srcd" "$dest"; fi
}
link_hdr glm glm
link_hdr robin-hood-hashing robin-hood-hashing
link_hdr span-lite span-lite
link_hdr string-view-lite string-view-lite
[ -e "$SRC/open.mp" ] || ln -s "$SDK_INC" "$SRC/open.mp"

rm -rf "$SRC/android-build"
cmake -S "$SRC" -B "$SRC/android-build" \
  -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
  -DCMAKE_BUILD_TYPE=Release \
  -DANDROID_ABI=arm64-v8a
cmake --build "$SRC/android-build" -j2
echo "输出: $SRC/android-build/sscanf.so"
