#!/usr/bin/env bash
# =============================================================================
# 构建 ColAndreas（碰撞检测插件，arm64-v8a）——GitHub Actions / Termux 里跑
#
# 上游：https://github.com/Pottus/ColAndreas（GPL-3.0）
#   官方只发 x86(i386) 的 ColAndreas.so / ColAndreas_static.so，Android bionic
#   无法加载；这里用 NDK 把插件 + Bullet 静态库一起从源码编成 arm64。
#
# 依赖（本脚本内自建，产物落在 plugins/colandreas/bullet/ 方便 CI 缓存）：
#   $OMP_TOOLCHAIN_FILE     NDK 工具链（build/toolchain-arm64.cmake）
#   Bullet $BULLET_VERSION  静态库（BulletDynamics/BulletCollision/LinearMath）
#
# 产物：
#   plugins/colandreas/colandreas.so   插件本体（Bullet 静态链入）
#   plugins/colandreas/colandreas.inc  Pawn 头文件
#
# 运行时数据：scriptfiles/colandreas/ColAndreas.cadb
#   由上游 Windows 版 Wizard 从 GTA:SA 地图生成（受版权限制，不能随包分发），
#   测试用的合成数据见 tests/colandreas/make_cadb.py。
# =============================================================================
set -euo pipefail

SRC="$(cd "$(dirname "$0")" && pwd)"
CA_VERSION="${COLANDREAS_VERSION:-1.5.0}"
BULLET_VERSION="${BULLET_VERSION:-2.89}"
REPO="$SRC/src"
BULLET="$SRC/bullet"
BUILD="$SRC/build-android"
JOBS="${COLANDREAS_JOBS:-4}"

log() { echo "==> [colandreas] $*"; }

[ -n "${OMP_TOOLCHAIN_FILE:-}" ] && [ -f "$OMP_TOOLCHAIN_FILE" ] \
  || { echo "错误: OMP_TOOLCHAIN_FILE 未设置" >&2; exit 1; }
NDK_BIN="${ANDROID_NDK_HOME:?ANDROID_NDK_HOME 未设置}/toolchains/llvm/prebuilt/linux-x86_64/bin"
CXX="$NDK_BIN/aarch64-linux-android26-clang++"
STRIP="$NDK_BIN/llvm-strip"
[ -x "$CXX" ] || { echo "错误: 找不到 $CXX" >&2; exit 1; }

MIRRORS=("https://gh-proxy.org/" "https://ghfast.top/" "")

# ---- 1) 上游源码（tag 1.5.0 = 最新 release）----
if [ ! -f "$REPO/src/ColAndreas.cpp" ]; then
  log "clone ColAndreas $CA_VERSION"
  rm -rf "$REPO"
  for m in "${MIRRORS[@]}"; do
    if GIT_TERMINAL_PROMPT=0 git clone --quiet --depth 1 --branch "$CA_VERSION" \
        "${m}https://github.com/Pottus/ColAndreas.git" "$REPO" 2>/dev/null; then
      break
    fi
  done
fi
[ -f "$REPO/src/ColAndreas.cpp" ] || { echo "错误: ColAndreas 源码拉取失败" >&2; exit 1; }

# ---- 1.5) 修补 sclinux.h：bionic 不提供 __BYTE_ORDER ----
SCLINUX="$REPO/src/SDK/amx/sclinux.h"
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

# ---- 2) Bullet 静态库（arm64）----
if [ ! -f "$BULLET/lib/libBulletDynamics.a" ]; then
  log "构建 Bullet $BULLET_VERSION（arm64, static）"
  rm -rf "$BUILD/bullet"
  mkdir -p "$BUILD/bullet"
  TAR="$BUILD/bullet/bullet.tar.gz"
  ok=0
  for m in "${MIRRORS[@]}"; do
    if curl -fsSL --max-time 300 -o "$TAR" \
        "${m}https://github.com/bulletphysics/bullet3/archive/refs/tags/${BULLET_VERSION}.tar.gz?t=$(date +%s)"; then
      ok=1; break
    fi
    echo "  下载失败: ${m:-direct}"
  done
  [ "$ok" = 1 ] || { echo "错误: Bullet 下载失败" >&2; exit 1; }
  tar -xzf "$TAR" -C "$BUILD/bullet"
  BSRC="$(find "$BUILD/bullet" -maxdepth 1 -mindepth 1 -type d -name 'bullet3-*' | head -1)"
  [ -d "$BSRC" ] || { echo "错误: Bullet 压缩包结构异常" >&2; exit 1; }

  cmake -S "$BSRC" -B "$BUILD/bullet/build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$OMP_TOOLCHAIN_FILE" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-26 \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_INSTALL_PREFIX="$BULLET" \
    -DCMAKE_INSTALL_LIBDIR=lib \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DINSTALL_LIBS=ON \
    -DBUILD_BULLET2_DEMOS=OFF \
    -DBUILD_CPU_DEMOS=OFF \
    -DBUILD_OPENGL3_DEMOS=OFF \
    -DBUILD_UNIT_TESTS=OFF \
    -DBUILD_EXTRAS=OFF \
    -DUSE_DOUBLE_PRECISION=OFF
  cmake --build "$BUILD/bullet/build" --parallel "$JOBS"
  cmake --install "$BUILD/bullet/build"
  rm -rf "$BUILD/bullet"
fi
if [ ! -f "$BULLET/lib/libBulletDynamics.a" ] && [ -f "$BULLET/lib64/libBulletDynamics.a" ]; then
  # 某些 CMake 版本在 x86_64 runner 上仍按 lib64 安装，统一搬回 lib
  mv "$BULLET/lib64"/* "$BULLET/lib/" 2>/dev/null || true
  rmdir "$BULLET/lib64" 2>/dev/null || true
fi
[ -f "$BULLET/lib/libBulletDynamics.a" ] || { echo "错误: Bullet 静态库未生成" >&2; exit 1; }

# Bullet 安装后的头文件根是 <prefix>/include/bullet（内部用 bullet/... 前缀互相包含），
# 不能只把 BulletDynamics 子目录加进 -I，否则 btBulletCollisionCommon.h 找不到。
BULLET_INC="$BULLET/include/bullet"
[ -f "$BULLET_INC/btBulletDynamicsCommon.h" ] || {
  # 兼容老版本 Bullet 把三个库的头平铺在 include/ 根下的布局
  BULLET_INC="$(dirname "$(find "$BULLET/include" -name btBulletDynamicsCommon.h | head -1)")"
}
[ -f "$BULLET_INC/btBulletDynamicsCommon.h" ] || { echo "错误: 找不到 Bullet 头文件（$BULLET/include）" >&2; exit 1; }

# ---- 3) 直接编译插件（上游 CMakeLists 硬编码 -m32，不适合 Android）----
log "编译 colandreas.so"
mkdir -p "$BUILD/ca"
"$CXX" -shared -fPIC -O2 -std=c++14 \
  -Wno-writable-strings -Wno-deprecated-declarations \
  -DCA_VERSION="\"v${CA_VERSION}\"" -DCA_DATABASE_VERSION=2 -DLINUX \
  -I"$REPO/src" -I"$REPO/src/SDK" -I"$REPO/src/SDK/amx" -I"$BULLET_INC" \
  "$REPO"/src/*.cpp "$REPO"/src/SDK/*.cpp \
  -L"$BULLET/lib" -lBulletDynamics -lBulletCollision -lLinearMath \
  -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-soname,colandreas.so \
  -o "$BUILD/ca/colandreas.so"

[ -f "$BUILD/ca/colandreas.so" ] || { echo "错误: 未生成 colandreas.so" >&2; exit 1; }

# ---- 4) 收集产物（先 strip 再复制，避免把未 strip 副本带进 bundle）----
if [ -x "$STRIP" ]; then
  "$STRIP" --strip-unneeded "$BUILD/ca/colandreas.so" || true
fi
cp "$BUILD/ca/colandreas.so" "$SRC/colandreas.so"
cp "$REPO/Server/include/colandreas.inc" "$SRC/colandreas.inc"

log "完成: $(ls -l "$SRC/colandreas.so" | awk '{print $5}') B ($("$NDK_BIN/llvm-readelf" -d "$SRC/colandreas.so" | grep -c NEEDED) 个 NEEDED)"
