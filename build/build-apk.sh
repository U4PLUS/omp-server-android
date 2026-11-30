#!/usr/bin/env bash
# =============================================================================
# open.mp Android APK 打包脚本（标准 x86_64 工具链，GitHub Actions / 本机通用）
#
# 输入：components-bundle/（由 build/build-native.sh 产出，或从 Release 下载）
# 产物：android-app/build/omp-server-android.apk
#
# 依赖环境（全部可用环境变量覆盖，给出常见默认）：
#   ANDROID_SDK_ROOT / ANDROID_HOME   Android SDK 根目录
#   ANDROID_BUILD_TOOLS               build-tools 版本（默认 34.0.0）
#   ANDROID_PLATFORM                  platform 版本（默认 android-34）
#   KOTLINC_HOME                      kotlinc 根目录（含 lib/*.jar）
#   JAVA_HOME                         JDK 17+（d8/apksigner/keytool 需要）
#
# 用法：
#   ./build/build-apk.sh                        # 使用本地/已下载的 components-bundle
#   ./build/build-apk.sh --release-url=<url>    # bundle 缺失时从指定地址下载
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/android-app"
B="$APP/build"
BUNDLE_DIR="$ROOT/components-bundle"

RELEASE_URL=""
for arg in "$@"; do
  case "$arg" in
    --release-url=*) RELEASE_URL="${arg#*=}" ;;
    *) echo "未知参数: $arg" >&2; exit 1 ;;
  esac
done

log() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
die() { printf '\033[1;31m错误: %s\033[0m\n' "$*" >&2; exit 1; }

# ---- 工具链定位（标准 x86_64，不再依赖 box64/arm64 wrapper）----
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[ -n "$SDK" ] || die "未设置 ANDROID_SDK_ROOT / ANDROID_HOME"
BT_VER="${ANDROID_BUILD_TOOLS:-34.0.0}"
PLAT_VER="${ANDROID_PLATFORM:-android-34}"
BT="$SDK/build-tools/$BT_VER"
PLATFORM_JAR="$SDK/platforms/$PLAT_VER/android.jar"
KOTLINC="${KOTLINC_HOME:-$ROOT/build/kotlinc}"

[ -x "$BT/aapt2" ]    || die "缺失 aapt2: $BT/aapt2（请安装 build-tools $BT_VER）"
[ -x "$BT/d8" ]       || die "缺失 d8: $BT/d8"
[ -x "$BT/zipalign" ] || die "缺失 zipalign: $BT/zipalign"
[ -x "$BT/apksigner" ]|| die "缺失 apksigner: $BT/apksigner"
[ -f "$PLATFORM_JAR" ]|| die "缺失 platform jar: $PLATFORM_JAR（请安装 platform $PLAT_VER）"
[ -d "$KOTLINC" ]     || die "缺失 kotlinc: $KOTLINC（设 KOTLINC_HOME 指向 kotlinc 根目录）"

# ---- 组件包定位：本地 components-bundle/ 优先，缺失则下载 ----
if [ ! -f "$BUNDLE_DIR/server/omp-server" ]; then
  log "组件包缺失，下载 components-bundle"
  REPO="${GITHUB_REPOSITORY:-U4PLUS/omp-server-android}"
  TAG="${RELEASE_TAG:-v2.13.12}"
  if [ -z "$RELEASE_URL" ]; then
    RELEASE_URL="https://github.com/$REPO/releases/download/$TAG/components-bundle.zip"
    # 直连失败时可用加速站前缀 https://gh-proxy.org/
  fi
  echo "  下载: $RELEASE_URL"
  curl -fL --retry 3 -o "$ROOT/components-bundle.zip" "$RELEASE_URL"
  rm -rf "$BUNDLE_DIR"
  unzip -q -o "$ROOT/components-bundle.zip" -d "$ROOT"
fi

SRC="$BUNDLE_DIR/server"          # omp-server + components/
PAWNTOOLS="$BUNDLE_DIR/pawn-tools"
FRPC="$BUNDLE_DIR/frpc-bin/frpc"
CPPREST="$BUNDLE_DIR/cpprest/libcpprest.so.2.10"
LIBCXX="$BUNDLE_DIR/libcxx/libc++_shared.so"

mkdir -p "$B/dex"

# ---- [1/6] assets (components) ----
log "[1/6] 复制组件到 assets"
rm -rf "$APP/assets/server/components"
mkdir -p "$APP/assets/server/components"
cp "$SRC"/components/*.so "$APP/assets/server/components/"
for f in "$APP/assets/server/components/"*.so; do
  "$BT/llvm-strip" "$f" 2>/dev/null || true
done

# ---- [1b] native lib ----
log "[1/6] 复制内核与运行时库到 lib/arm64-v8a"
rm -rf "$APP/lib"; mkdir -p "$APP/lib/arm64-v8a"
cp "$SRC/omp-server" "$APP/lib/arm64-v8a/libompserver.so"
"$BT/llvm-strip" "$APP/lib/arm64-v8a/libompserver.so" 2>/dev/null || true
[ -f "$PAWNTOOLS/pawncc" ] && cp "$PAWNTOOLS/pawncc" "$APP/lib/arm64-v8a/libpawncc.so" || true
[ -f "$PAWNTOOLS/libpawnc.so" ] && cp "$PAWNTOOLS/libpawnc.so" "$APP/lib/arm64-v8a/libpawnc.so" || true
"$BT/llvm-strip" "$APP/lib/arm64-v8a/libpawncc.so" 2>/dev/null || true
[ -f "$CPPREST" ] && cp "$CPPREST" "$APP/lib/arm64-v8a/" || true
[ -f "$LIBCXX" ] && cp "$LIBCXX" "$APP/lib/arm64-v8a/" || true
[ -f "$FRPC" ] && cp "$FRPC" "$APP/lib/arm64-v8a/libfrpc.so" || true

# ---- [2/6] kotlinc ----
log "[2/6] 编译 Kotlin 源码 (kotlinc)"
rm -rf "$B/dex"/*
# kotlinc 官方 zip 布局是 kotlinc/lib/*.jar（kotlin-compiler.jar、kotlin-stdlib.jar…），
# 旧写法按扁平 compiler.jar/stdlib.jar 找会 ClassNotFoundException。
java -cp "$KOTLINC/lib/*" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -classpath "$KOTLINC/lib/kotlin-stdlib.jar:$PLATFORM_JAR" \
  -d "$B/app.jar" "$APP"/kt/src/*.kt

# ---- [3/6] d8 ----
log "[3/6] dex 化 (d8)"
"$BT/d8" --release --min-api 26 --output "$B/dex" "$B/app.jar" "$KOTLINC/lib/kotlin-stdlib.jar"

# ---- [4/6] aapt2 ----
log "[4/6] 资源编译与链接 (aapt2, x86_64)"
rm -f "$B/app.unaligned.apk" "$B/res.zip"
"$BT/aapt2" compile --dir "$APP/res" -o "$B/res.zip"
"$BT/aapt2" link -o "$B/app.unaligned.apk" \
  --manifest "$APP/AndroidManifest.xml" \
  -I "$PLATFORM_JAR" -A "$APP/assets" -R "$B/res.zip" \
  --auto-add-overlay

# ---- [5/6] dex + native lib + zipalign ----
log "[5/6] 打包 dex + native lib 并 zipalign"
( cd "$B/dex" && zip -q -j "$B/app.unaligned.apk" classes.dex )
( cd "$APP" && zip -q -r "$B/app.unaligned.apk" lib )
"$BT/zipalign" -f 4 "$B/app.unaligned.apk" "$B/app.aligned.apk"

# ---- [6/6] sign ----
log "[6/6] 签名 (apksigner)"
KS="$B/debug.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
  -storepass android -keypass android -dname "CN=Debug,O=Debug,C=US" \
  -keyalg RSA -keysize 2048 -validity 10000
"$BT/apksigner" sign --ks "$KS" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android \
  --out "$B/omp-server-android.apk" "$B/app.aligned.apk"
"$BT/apksigner" verify "$B/omp-server-android.apk"

echo
echo "APK READY: $B/omp-server-android.apk"
