#!/usr/bin/env bash
# =============================================================================
# 为 pawn-requests 插件交叉编译 Android arm64 依赖（GitHub Actions 里跑）：
#   zlib 静态 + openssl 3.0.13 静态 + boost 1.78.0 静态 + cpprestsdk 2.10.x 动态
#
# 产出目录（默认 $ROOT/build/pawnreq-deps）布局严格匹配
# plugins/pawn-requests/CMakeLists-android.txt 的硬编码路径：
#   $DEPS/boost_1_78_0/{boost 头, stage/lib/*.a}
#   $DEPS/openssl/{include, libssl.a, libcrypto.a}   ← lib 直接放根目录
#   $DEPS/zlib-install/{include, lib/libz.a}
#   $DEPS/cpprestsdk/{Release/libs/websocketpp, ...}
#   $DEPS/cpprestsdk-install/{include, lib/libcpprest.so.2.10}
#
# 用法：./build/build-pawnreq-deps.sh
#   环境：ANDROID_NDK_HOME 必须指向 NDK（r26+）。结果路径写到 stdout 供上层 export。
# 说明：任何一步失败都会以非 0 退出，调用方应视作"依赖不可用→跳过 pawn-requests"，
#       不阻塞其余产物。
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEPS="${OMP_PLUGIN_DEPS:-$ROOT/build/pawnreq-deps}"
SRC_DIR="$DEPS/src"
JOBS="$(nproc 2>/dev/null || echo 4)"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "错误: ANDROID_NDK_HOME 未设置或不存在" >&2; exit 1; }
HOST_TAG="linux-x86_64"
TC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
CROSS="$TC/bin/aarch64-linux-android26-"
SYSROOT="$TC/sysroot"
API=26
TARGET_TRIPLE="aarch64-linux-android26"
# CMake 通用工具链文件（仓库内）
OMP_TOOLCHAIN="$ROOT/build/toolchain-arm64.cmake"

log()  { echo "==> [pawnreq-deps] $*"; }
fail() { echo "错误: $*" >&2; exit 1; }

mkdir -p "$DEPS" "$SRC_DIR"
cd "$SRC_DIR"

# ---- 下载工具 ----
GH_MIRROR="https://ghfast.top/"
fetch() { # fetch <url> <outfile>
  local url="$1" out="$2" attempt=1 max_attempts=5
  [ -f "$out" ] && { log "已存在 $(basename "$out")，跳过下载"; return 0; }
  # GitHub 直连不稳，走镜像
  case "$url" in
    https://github.com/*) url="$GH_MIRROR$url" ;;
    https://archives.boost.io/*) url="$GH_MIRROR$url" ;;
    https://sourceforge.net/*) ;;  # sourceforge 直接用原 URL，不加前缀
  esac
  while [ $attempt -le $max_attempts ]; do
    log "下载 $url (尝试 $attempt/$max_attempts)"
    if curl -fL --retry 2 --retry-delay 5 -o "$out" "$url"; then
      return 0
    fi
    attempt=$((attempt + 1))
    sleep 3
  done
  return 1
}

# =============================================================================
# 1) zlib 1.3.1（静态）
# =============================================================================
if [ ! -f "$DEPS/zlib-install/lib/libz.a" ]; then
  log "构建 zlib 1.3.1 (static) [第 1/4 步]"
  fetch "https://github.com/madler/zlib/releases/download/v1.3.1/zlib-1.3.1.tar.gz" zlib.tar.gz \
    || fail "zlib 下载失败"
  rm -rf zlib-1.3.1 && tar xf zlib.tar.gz
  cmake -S zlib-1.3.1 -B zlib-build -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$OMP_TOOLCHAIN" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DCMAKE_INSTALL_PREFIX="$DEPS/zlib-install" \
    -DZLIB_BUILD_EXAMPLES=OFF
  cmake --build zlib-build -j "$JOBS"
  cmake --install zlib-build
  log "zlib 完成"
else
  log "zlib 已完成，跳过"
fi

# =============================================================================
# 2) openssl 3.0.13（静态，lib 放到 $DEPS/openssl 根目录，匹配 OPENSSL_LIB=$OPENSSL_ROOT）
# =============================================================================
if [ ! -f "$DEPS/openssl/libssl.a" ]; then
  log "构建 openssl 3.0.13 (static, android-arm64) [第 2/4 步]"
  fetch "https://github.com/openssl/openssl/releases/download/openssl-3.0.13/openssl-3.0.13.tar.gz" openssl.tar.gz \
    || fail "openssl 下载失败"
  rm -rf openssl-3.0.13 && tar xf openssl.tar.gz
  (
    cd openssl-3.0.13
    export ANDROID_NDK_ROOT="$NDK"
    export PATH="$TC/bin:$PATH"
    export CC="${CROSS}clang" CXX="${CROSS}clang++" AR="${CROSS}ar" RANLIB="${CROSS}ranlib"
    ./Configure android-arm64 -D__ANDROID_API__=$API \
      no-shared no-tests no-async no-ui-console \
      --prefix="$DEPS/openssl-prefix" \
      -I"$SYSROOT/usr/include"
    log "OpenSSL configure 完成，开始编译 (jobs=2 避免内存不足)..."
    make -j 2
    log "OpenSSL 编译完成，安装..."
    make install_sw
  )
  # 把静态库与头文件摆到 CMakeLists 期望的位置
  mkdir -p "$DEPS/openssl"
  cp "$DEPS/openssl-prefix/lib/libssl.a" "$DEPS/openssl/libssl.a"
  cp "$DEPS/openssl-prefix/lib/libcrypto.a" "$DEPS/openssl/libcrypto.a"
  cp -r "$DEPS/openssl-prefix/include" "$DEPS/openssl/include"
  log "OpenSSL 完成"
else
  log "openssl 已完成，跳过"
fi

# 只构建 zlib + openssl 供其它组件（如 mysql）使用时提前退出，跳过 boost/cpprest
if [ "${PAWNREQ_ONLY_OPENSSL:-0}" = "1" ]; then
  [ -f "$DEPS/zlib-install/lib/libz.a" ] && [ -f "$DEPS/openssl/libssl.a" ] \
    || fail "PAWNREQ_ONLY_OPENSSL=1 但 zlib/openssl 尚未就绪"
  log "PAWNREQ_ONLY_OPENSSL=1：仅需 zlib + openssl，跳过 boost/cpprestsdk"
  echo "OMP_PLUGIN_DEPS=$DEPS"
  echo "OMP_PLUGIN_OPENSSL=$DEPS/openssl"
  exit 0
fi

# =============================================================================
# 3) boost 1.78.0（静态：system/thread/chrono/filesystem/atomic/random/date_time/regex）
#    直接在 $DEPS/boost_1_78_0 原地构建，产物落到 $DEPS/boost_1_78_0/stage/lib，
#    头文件即 $DEPS/boost_1_78_0/boost —— 与 pawn-requests CMakeLists 硬编码路径完全一致。
# =============================================================================
if [ ! -f "$DEPS/boost_1_78_0/stage/lib/libboost_system.a" ]; then
  log "构建 boost 1.78.0 (static, android arm64) [第 3/4 步]"
  # 官方归档 archives.boost.io 通过 ghfast.top 代理（稳定），sourceforge 作为备选
  if ! fetch "https://archives.boost.io/release/1.78.0/source/boost_1_78_0.tar.bz2" boost.tar.bz2; then
    log "archives.boost.io 失败，尝试 sourceforge..."
    fetch "https://sourceforge.net/projects/boost/files/boost/1.78.0/boost_1_78_0.tar.bz2/download" boost.tar.bz2 \
      || fail "boost 下载失败 (archives.boost.io + sourceforge 均不可用)"
  fi
  rm -rf "$DEPS/boost_1_78_0" && mkdir -p "$DEPS" && tar -xf boost.tar.bz2 -C "$DEPS"
  (
    cd "$DEPS/boost_1_78_0"
    log "Boost: bootstrap..."
    ./bootstrap.sh --with-toolset=clang >/dev/null
    cat > user-config.jam <<EOF
using clang : android
  : $TC/bin/clang++
  : <cxxflags>"--target=$TARGET_TRIPLE --sysroot=$SYSROOT -fPIC -D_LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION"
    <linkflags>"--target=$TARGET_TRIPLE --sysroot=$SYSROOT"
  ;
EOF
    log "Boost: 编译 8 个必需库 (jobs=$JOBS)..."
    ./b2 -j "$JOBS" \
      --user-config=./user-config.jam \
      toolset=clang-android \
      target-os=android \
      threading=multi \
      link=static runtime-link=static \
      address-model=64 architecture=arm \
      variant=release \
      --with-system --with-thread --with-chrono --with-filesystem \
      --with-atomic --with-random --with-date_time --with-regex \
      --stagedir=stage \
      stage || echo "  b2 返回非 0（个别目标失败，下面校验必需库）" >&2
    # b2 偶发对某个非必需目标报 fail 导致整体退出码非 0；只要 8 个必需
    # 静态库都在即可继续（缺失才真正失败）。
    miss=""
    for l in system thread chrono filesystem atomic random date_time regex; do
      [ -f "stage/lib/libboost_$l.a" ] || miss="$miss $l"
    done
    [ -z "$miss" ] || { echo "  boost 缺少必需库:$miss" >&2; exit 1; }
    log "Boost 完成"
  )
else
  log "boost 已完成，跳过"
fi

# =============================================================================
# 4) cpprestsdk 2.10.19（动态，SONAME libcpprest.so.2.10）
#    clone 带子模块（Release/libs/websocketpp 头文件在 CMakeLists 里被引用）。
# =============================================================================
if [ ! -f "$DEPS/cpprestsdk-install/lib/libcpprest.so.2.10" ]; then
  log "构建 cpprestsdk 2.10.19 (shared) [第 4/4 步]"
  if [ ! -d "$DEPS/cpprestsdk/.git" ]; then
    git clone --depth 1 --recurse-submodules --shallow-submodules \
      --branch v2.10.19 https://github.com/microsoft/cpprestsdk.git "$DEPS/cpprestsdk" \
      || fail "cpprestsdk clone 失败"
  fi
  # cpprestsdk 2.10.19 的 cmake/cpprest_find_boost.cmake 在 ANDROID 分支里把
  # BOOST_ROOT/BOOST_LIBRARYDIR/Boost_ARCHITECTURE 用 CACHE INTERNAL 强制指向
  # Boost-for-Android/build/out/x86（x86!），覆盖我们传入的 arm64 路径 → 找不到
  # Boost。这里把该 ANDROID 分支替换为：直接用命令行传入的 BOOST_ROOT/
  # BOOST_LIBRARYDIR + 不带架构后缀的库名。
  python3 - "$DEPS/cpprestsdk/Release/cmake/cpprest_find_boost.cmake" <<'PYEOF'
import sys
p = sys.argv[1]
s = open(p).read()
# 1) 替换 ANDROID 分支：去掉硬编码路径，直接用传入的 BOOST_ROOT 等
start = s.find('  elseif(ANDROID)')
end = s.find('  elseif(UNIX)')
assert start != -1 and end != -1 and start < end, '未找到 ANDROID 分支标记'
repl = ('  elseif(ANDROID)\n'
        '    # 直接使用命令行传入的路径，不再覆盖\n'
        '    set(Boost_INCLUDE_DIR "${BOOST_INCLUDEDIR}" CACHE INTERNAL "")\n'
        '    set(Boost_INCLUDE_DIRS "${BOOST_INCLUDEDIR}" CACHE INTERNAL "")\n'
        '    set(Boost_LIBRARY_DIR "${BOOST_LIBRARYDIR}" CACHE INTERNAL "")\n'
        '    set(Boost_LIBRARY_DIRS "${BOOST_LIBRARYDIR}" CACHE INTERNAL "")\n'
        '    set(Boost_LIBRARIES\n'
        '      "${Boost_LIBRARY_DIR}/libboost_random.a"\n'
        '      "${Boost_LIBRARY_DIR}/libboost_system.a"\n'
        '      "${Boost_LIBRARY_DIR}/libboost_thread.a"\n'
        '      "${Boost_LIBRARY_DIR}/libboost_filesystem.a"\n'
        '      "${Boost_LIBRARY_DIR}/libboost_chrono.a"\n'
        '      "${Boost_LIBRARY_DIR}/libboost_atomic.a"\n'
        '    )\n'
        '    set(Boost_VERSION "1.78.0" CACHE INTERNAL "")\n'
        '    set(Boost_VERSION_STRING "1.78.0" CACHE INTERNAL "")\n'
        '    # cpprestsdk 期望的内部 interface 目标\n'
        '    if(NOT TARGET cpprestsdk_boost_internal)\n'
        '      add_library(cpprestsdk_boost_internal INTERFACE)\n'
        '      target_include_directories(cpprestsdk_boost_internal INTERFACE "${Boost_INCLUDE_DIR}")\n'
        '      target_link_libraries(cpprestsdk_boost_internal INTERFACE ${Boost_LIBRARIES})\n'
        '    endif()\n    return()\n')
s = s[:start] + repl + s[end:]
# 2) 替换 cpprestsdk_find_boost_android_package macro：去掉 find_package 调用
macro_start = s.find('macro(cpprestsdk_find_boost_android_package)')
if macro_start != -1:
    macro_end = s.find('endmacro()', macro_start)
    assert macro_end != -1, '未找到 endmacro'
    macro_repl = ('macro(cpprestsdk_find_boost_android_package)\n'
                  '  set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE NEVER)\n'
                  '  set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY NEVER)\n'
                  '  set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)\n'
                  '  if(CMAKE_HOST_WIN32)\n'
                  '    set(WIN32 1)\n'
                  '    set(UNIX)\n'
                  '  elseif(CMAKE_HOST_APPLE)\n'
                  '    set(APPLE 1)\n'
                  '    set(UNIX)\n'
                  '  endif()\n'
                  '  # 直接使用上层设置的 Boost_* 变量，不再调用 find_package（CMake 4.5 已移除）\n'
                  '  set(APPLE)\n'
                  '  set(WIN32)\n'
                  '  set(UNIX 1)\n'
                  '  set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)\n'
                  '  set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)\n'
                  '  set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM ONLY)\n'
                  'endmacro()')
    s = s[:macro_start] + macro_repl + s[macro_end + len('endmacro()'):]
open(p, 'w').write(s)
print('  已修补 cpprest_find_boost.cmake：ANDROID 分支 + macro 均改为直接用传入路径并创建内部目标')
PYEOF

  # 同理补丁 cpprest_find_openssl.cmake：ANDROID 分支硬编码 x86/armeabi-v7a 路径
  python3 - "$DEPS/cpprestsdk/Release/cmake/cpprest_find_openssl.cmake" <<'PYEOF'
import sys
p = sys.argv[1]
s = open(p).read()
start = s.find('  elseif(ANDROID)')
# 外层 else 后面紧跟 if(APPLE)；内层 else 缩进 4 空格，不会误匹配
end = s.find('  else()\n    if(APPLE)')
assert start != -1 and end != -1 and start < end, '未找到 ANDROID 分支边界'
repl = ('  elseif(ANDROID)\n'
        '    # 直接用命令行传入的 OPENSSL_INCLUDE_DIR / OPENSSL_SSL_LIBRARY / OPENSSL_CRYPTO_LIBRARY\n'
        '    set(OPENSSL_INCLUDE_DIR "${OPENSSL_INCLUDE_DIR}" CACHE INTERNAL "")\n'
        '    set(OPENSSL_LIBRARIES\n'
        '      "${OPENSSL_CRYPTO_LIBRARY}"\n'
        '      "${OPENSSL_SSL_LIBRARY}"\n'
        '      CACHE INTERNAL ""\n'
        '      )\n'
        '    set(_SSL_LEAK_SUPPRESS_AVAILABLE ON CACHE INTERNAL "")\n'
        '  else()')
s = s[:start] + repl + s[end + len('  else()'):]
open(p, 'w').write(s)
print('  已修补 cpprest_find_openssl.cmake：ANDROID 分支改为直接用传入路径')
PYEOF
  rm -rf cpprest-build
  log "cpprestsdk: CMake configure..."
  cmake -S "$DEPS/cpprestsdk/Release" -B cpprest-build -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$OMP_TOOLCHAIN" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=ON \
    -DBUILD_TESTS=OFF -DBUILD_SAMPLES=OFF \
    -DCPPREST_EXCLUDE_WEBSOCKETS=OFF \
    -DBOOST_ROOT="$DEPS/boost_1_78_0" \
    -DBOOST_INCLUDEDIR="$DEPS/boost_1_78_0" \
    -DBOOST_LIBRARYDIR="$DEPS/boost_1_78_0/stage/lib" \
    -DBoost_NO_SYSTEM_PATHS=ON \
    -DOPENSSL_ROOT_DIR="$DEPS/openssl" \
    -DOPENSSL_INCLUDE_DIR="$DEPS/openssl/include" \
    -DOPENSSL_SSL_LIBRARY="$DEPS/openssl/libssl.a" \
    -DOPENSSL_CRYPTO_LIBRARY="$DEPS/openssl/libcrypto.a" \
    -DZLIB_ROOT="$DEPS/zlib-install" \
    -DWEBSOCKETPP_INCLUDE_DIR="$DEPS/cpprestsdk/Release/libs/websocketpp" \
    -DCMAKE_INSTALL_PREFIX="$DEPS/cpprestsdk-install" \
    -DCMAKE_CXX_FLAGS="-Wno-deprecated-declarations -Wno-deprecated-builtins -Wno-enum-constexpr-conversion" \
    -DCMAKE_C_FLAGS="-Wno-deprecated-declarations -Wno-deprecated-builtins -Wno-enum-constexpr-conversion" \
    -DCMAKE_SHARED_LINKER_FLAGS="-llog"
  log "cpprestsdk: 编译 (jobs=$JOBS)..."
  cmake --build cpprest-build -j "$JOBS"
  log "cpprestsdk: 安装..."
  cmake --install cpprest-build
  # 关键瘦身：boost/openssl 静态库自带 -g 调试信息，全部被链进 libcpprest.so，
  # 未 strip 时约 76MB（其中 ~64MB 是 .debug_*/.symtab），strip 后约 9.8MB。
  # 只删调试符号，保留 .dynsym，requests.so 仍可正常链接。
  STRIP_BIN="$TC/bin/llvm-strip"
  [ -x "$STRIP_BIN" ] || STRIP_BIN="$(command -v llvm-strip || true)"
  if [ -n "$STRIP_BIN" ]; then
    for f in "$DEPS/cpprestsdk-install/lib/libcpprest.so" "$DEPS/cpprestsdk-install/lib/libcpprest.so.2.10"; do
      [ -f "$f" ] && "$STRIP_BIN" --strip-unneeded "$f" && log "已 strip $(basename "$f"): $(du -h "$f" | cut -f1)"
    done
  else
    log "警告: 未找到 llvm-strip，libcpprest 将保留调试符号"
  fi
  # cpprestsdk cmake 默认 SOVERSION=2.10 但安装时只生成 libcpprest.so
  # 手动创建 soname 软链接，满足 pawn-requests CMakeLists 的查找
  ln -sf libcpprest.so "$DEPS/cpprestsdk-install/lib/libcpprest.so.2.10"
  log "cpprestsdk 完成"
else
  log "cpprestsdk 已完成，跳过"
fi

# ---- 校验关键产物 ----
log "校验所有依赖产物..."
for f in \
  "$DEPS/zlib-install/lib/libz.a" \
  "$DEPS/openssl/libssl.a" "$DEPS/openssl/libcrypto.a" \
  "$DEPS/boost_1_78_0/stage/lib/libboost_system.a" \
  "$DEPS/cpprestsdk-install/lib/libcpprest.so.2.10" \
  "$DEPS/cpprestsdk/Release/libs/websocketpp"; do
  [ -e "$f" ] || fail "缺少产物: $f"
done
log "全部依赖就绪: $DEPS"
echo "OMP_PLUGIN_DEPS=$DEPS"
echo "OMP_PLUGIN_OPENSSL=$DEPS/openssl"
