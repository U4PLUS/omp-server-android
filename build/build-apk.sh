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
#   ./build/build-apk.sh                          # 仅核心组件（不含第三方插件）
#   ./build/build-apk.sh --plugins=streamer,sscanf # 额外内置指定插件
#   ./build/build-apk.sh --plugins=all            # 内置全部可用插件（从附加组件仓库 packages Release 下载）
#   ./build/build-apk.sh --release-url=<url>      # bundle 缺失时从指定地址下载
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/android-app"
B="$APP/build"
BUNDLE_DIR="$ROOT/components-bundle"

RELEASE_URL=""
PLUGINS_TO_INCLUDE=""  # 逗号分隔的插件名列表，空=不含任何插件
for arg in "$@"; do
  case "$arg" in
    --release-url=*) RELEASE_URL="${arg#*=}" ;;
    --plugins=*) PLUGINS_TO_INCLUDE="${arg#*=}" ;;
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
  log "组件包缺失，下载核心包 + 插件包"
  REPO="${GITHUB_REPOSITORY:-U4PLUS/omp-server-android}"
  TAG="${RELEASE_TAG:-pre-release}"
  BASE_URL="https://github.com/$REPO/releases/download/$TAG"
  if [ -n "$RELEASE_URL" ]; then
    BASE_URL="$RELEASE_URL"
  fi
  # 下载核心包
  CORE_URL="${BASE_URL}/components-bundle-core.zip"
  echo "  下载核心包: $CORE_URL"
  curl -fL --retry 3 -o "$ROOT/components-bundle-core.zip" "$CORE_URL"
  rm -rf "$BUNDLE_DIR"
  unzip -q -o "$ROOT/components-bundle-core.zip" -d "$ROOT"
  # 下载插件包（仅在明确请求插件时；核心 APK 不需要插件）
  # 资源包由附加组件仓库的 `packages` Release 提供（catalog.json 索引）。
  if [ -n "$PLUGINS_TO_INCLUDE" ] && [ ! -d "$BUNDLE_DIR/plugins" ]; then
    ADDONS_REPO="${ADDONS_REPO:-U4PLUS/omp-server-android-addons}"
    ADDONS_TAG="${ADDONS_TAG:-packages}"
    CATALOG_URL="https://github.com/$ADDONS_REPO/releases/download/$ADDONS_TAG/catalog.json"
    echo "  下载资源目录: $CATALOG_URL"
    if curl -fL --retry 3 -o "$ROOT/packages-catalog.json" "$CATALOG_URL"; then
      if [ "$PLUGINS_TO_INCLUDE" = "all" ]; then
        PLUGIN_DL="filemanager mapandreas sscanf sampvoice streamer pawn-requests mysql colandreas"
      else
        PLUGIN_DL="$(echo "$PLUGINS_TO_INCLUDE" | tr ',' ' ')"
      fi
      for plugin in $PLUGIN_DL; do
        PID="$plugin"; [ "$PID" = "requests" ] && PID="pawn-requests"
        PLUGIN_URL="$(python3 -c 'import json,sys
try:
    cat=json.load(open(sys.argv[1],encoding="utf-8"))
    for p in cat.get("packages",[]):
        if p.get("id")==sys.argv[2]:
            print(p.get("url") or ""); break
except Exception:
    pass' "$ROOT/packages-catalog.json" "$PID")"
        if [ -z "$PLUGIN_URL" ]; then
          echo "    (资源目录中没有 $PID，跳过)"
          continue
        fi
        echo "  下载插件包: $PLUGIN_URL"
        TMP_PLUGIN="$(mktemp -d)"
        if curl -fL --retry 3 -o "$ROOT/plugin-${plugin}.zip" "$PLUGIN_URL" 2>/dev/null \
            && unzip -q -o "$ROOT/plugin-${plugin}.zip" -d "$TMP_PLUGIN"; then
          mkdir -p "$BUNDLE_DIR/plugins/$plugin"
          find "$TMP_PLUGIN" -maxdepth 2 -name '*.so' -type f -exec cp {} "$BUNDLE_DIR/plugins/$plugin/" \; 2>/dev/null || true
        else
          echo "    (插件 $plugin 下载失败，跳过)"
        fi
        rm -rf "$TMP_PLUGIN"
      done
    fi
  fi
fi

SRC="$BUNDLE_DIR/server"          # omp-server + components/
PAWNTOOLS="$BUNDLE_DIR/pawn-tools"
LIBS_DIR="$BUNDLE_DIR/libs"        # libc++_shared.so, libcpprest.so.2.10, frpc
PLUGINS_DIR="$BUNDLE_DIR/plugins"  # 每个插件单独目录

mkdir -p "$B/dex"

# ---- [1/6] assets (components) ----
log "[1/6] 复制核心组件到 assets"
rm -rf "$APP/assets/server/components"
mkdir -p "$APP/assets/server/components"
cp "$SRC"/components/*.so "$APP/assets/server/components/"
for f in "$APP/assets/server/components/"*.so; do
  "$BT/llvm-strip" "$f" 2>/dev/null || true
done
# 官方组件清单（含 sha256）：服务启动时据此强制替换被更新的内置组件
if [ -f "$SRC/components.manifest" ]; then
  cp "$SRC/components.manifest" "$APP/assets/server/components.manifest"
  log "已复制官方组件清单 ($(wc -l < "$SRC/components.manifest") 项)"
else
  log "警告：缺少 components.manifest，升级时将回退为仅补缺失文件"
fi

# ---- [1b] 可选插件：按 --plugins 参数或 PLUGINS 环境变量选择 ----
if [ -n "$PLUGINS_TO_INCLUDE" ] && [ -d "$PLUGINS_DIR" ]; then
  if [ "$PLUGINS_TO_INCLUDE" = "all" ]; then
    PLUGIN_LIST=()
    for p in "$PLUGINS_DIR"/*/; do
      [ -d "$p" ] && PLUGIN_LIST+=("$(basename "$p")")
    done
  else
    IFS=',' read -ra PLUGIN_LIST <<< "$PLUGINS_TO_INCLUDE"
  fi
  log "[1b] 复制选定插件到 assets: ${PLUGIN_LIST[*]}"
  mkdir -p "$APP/assets/server/plugins"
  for pname in "${PLUGIN_LIST[@]}"; do
    pdir="$PLUGINS_DIR/$pname"
    if [ -d "$pdir" ]; then
      # 传统 SA-MP 插件（mapandreas / pawn-requests）必须放 plugins/，
      # open.mp 原生组件的移植插件放 components/。
      case "$pname" in
        mapandreas|pawn-requests|filemanager) dest="$APP/assets/server/plugins" ;;
        *) dest="$APP/assets/server/components" ;;
      esac
      for so in "$pdir"/*.so; do
        [ -f "$so" ] || continue
        cp "$so" "$dest/"
        "$BT/llvm-strip" "$dest/$(basename "$so")" 2>/dev/null || true
        echo "    + $(basename "$so") ($pname -> $(basename "$dest")/)"
      done
    fi
  done
else
  log "[1b] 未指定 --plugins，APK 仅含核心组件（插件请单独安装）"
fi

# ---- [1c] native lib ----
log "[1c] 复制内核与运行时库到 lib/arm64-v8a"
rm -rf "$APP/lib"; mkdir -p "$APP/lib/arm64-v8a"
cp "$SRC/omp-server" "$APP/lib/arm64-v8a/libompserver.so"
"$BT/llvm-strip" "$APP/lib/arm64-v8a/libompserver.so" 2>/dev/null || true
[ -f "$PAWNTOOLS/pawncc" ] && cp "$PAWNTOOLS/pawncc" "$APP/lib/arm64-v8a/libpawncc.so" || true
[ -f "$PAWNTOOLS/libpawnc.so" ] && cp "$PAWNTOOLS/libpawnc.so" "$APP/lib/arm64-v8a/libpawnc.so" || true
"$BT/llvm-strip" "$APP/lib/arm64-v8a/libpawncc.so" 2>/dev/null || true
# 运行时库：放到 assets/server/libs/，由服务进程用 LD_LIBRARY_PATH 加载。
# 不同版本的 requests.so 的 DT_NEEDED 可能是 "libcpprest.so"（本项目构建）
# 或 "libcpprest.so.2.10"（旧版/第三方构建），两个名字都要提供。
mkdir -p "$APP/assets/server/libs"
if [ -f "$LIBS_DIR/libcpprest.so.2.10" ]; then
  # 只放一份实体文件；旧版 requests.so 需要的 libcpprest.so.2.10 由 App
  # 启动时在 server/libs 内用硬链接/复制物化，避免 APK 里重复塞 9.8MB。
  cp "$LIBS_DIR/libcpprest.so.2.10" "$APP/assets/server/libs/libcpprest.so"
  # 兜底 strip：即使 bundle 里的库未瘦身，也不让调试符号进入 APK
  "$BT/llvm-strip" --strip-unneeded "$APP/assets/server/libs/libcpprest.so" 2>/dev/null || true
fi
# libc++ 只放 lib/arm64-v8a/：安装时解压到 nativeLibraryDir，服务启动时再物化到
# server/libs（见 OmpServerService.materializeRuntimeLibs），APK 内不再存第二份。
if [ -f "$LIBS_DIR/libc++_shared.so" ]; then
  cp "$LIBS_DIR/libc++_shared.so" "$APP/lib/arm64-v8a/" || true
fi
[ -f "$LIBS_DIR/frpc" ] && cp "$LIBS_DIR/frpc" "$APP/lib/arm64-v8a/libfrpc.so" || true
# NDK r27 的 libc++_shared.so 带 DT_AARCH64_BTI_PLT (0x70000001)，
# bionic 不认识会打印 "unused DT entry ... (ignoring)"；该标签仅描述 PLT 的
# BTI 属性，bionic 本就忽略，移除后行为不变。
python3 "$ROOT/build/patch-elf-dynamic.py" \
  "$APP/assets/server/libs/"*.so "$APP/lib/arm64-v8a/"*.so 2>/dev/null || true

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
MANIFEST="$APP/AndroidManifest.xml"
# CI 可用 OMP_VERSION_CODE / OMP_VERSION_NAME 覆盖版本号（写临时清单，不改仓库文件）
if [ -n "${OMP_VERSION_CODE:-}" ] || [ -n "${OMP_VERSION_NAME:-}" ]; then
  MANIFEST="$B/AndroidManifest.xml"
  cp "$APP/AndroidManifest.xml" "$MANIFEST"
  [ -n "${OMP_VERSION_CODE:-}" ] && sed -i -E \
    "s/android:versionCode=\"[0-9]+\"/android:versionCode=\"${OMP_VERSION_CODE}\"/" "$MANIFEST"
  [ -n "${OMP_VERSION_NAME:-}" ] && sed -i -E \
    "s/android:versionName=\"[^\"]*\"/android:versionName=\"${OMP_VERSION_NAME}\"/" "$MANIFEST"
  echo "  版本覆盖: code=${OMP_VERSION_CODE:-默认} name=${OMP_VERSION_NAME:-默认}"
fi
"$BT/aapt2" compile --dir "$APP/res" -o "$B/res.zip"
"$BT/aapt2" link -o "$B/app.unaligned.apk" \
  --manifest "$MANIFEST" \
  -I "$PLATFORM_JAR" -A "$APP/assets" -R "$B/res.zip" \
  --auto-add-overlay

# ---- [5/6] dex + native lib + zipalign ----
log "[5/6] 打包 dex + native lib 并 zipalign"
( cd "$B/dex" && zip -q -j "$B/app.unaligned.apk" classes.dex )
( cd "$APP" && zip -q -r "$B/app.unaligned.apk" lib )
"$BT/zipalign" -f 4 "$B/app.unaligned.apk" "$B/app.aligned.apk"

# ---- [6/6] sign ----
# 固定签名：优先用仓库内 android-app/keystore/release.jks，
# 使 main/dev 及历次构建的 APK 签名一致，可直接覆盖安装升级。
log "[6/6] 签名 (apksigner)"
KS="$APP/keystore/release.jks"
KS_ALIAS="omp"
KS_PASS="${OMP_KS_PASS:-}"
PROPS="$APP/keystore/keystore.properties"
if [ -f "$PROPS" ]; then
  # 属性文件：storeFile / alias / storePassword / keyPassword
  while IFS='=' read -r k v; do
    case "$k" in
      storeFile) KS="$APP/keystore/$v" ;;
      alias) KS_ALIAS="$v" ;;
      storePassword) KS_PASS="$v" ;;
      keyPassword) KP_PASS="$v" ;;
    esac
  done < "$PROPS"
fi
[ -n "${KP_PASS:-}" ] || KP_PASS="$KS_PASS"
if [ -f "$KS" ] && [ -n "$KS_PASS" ]; then
  echo "  使用固定签名: $KS (alias=$KS_ALIAS)"
else
  echo "  警告: 未找到固定签名，回退为临时 debug 签名（每次构建指纹都会变化）"
  KS="$B/debug.keystore"
  KS_ALIAS=androiddebugkey
  KS_PASS=android
  KP_PASS=android
  [ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias androiddebugkey \
    -storepass android -keypass android -dname "CN=Debug,O=Debug,C=US" \
    -keyalg RSA -keysize 2048 -validity 10000
fi
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KS_ALIAS" \
  --ks-pass pass:"$KS_PASS" --key-pass pass:"$KP_PASS" \
  --out "$B/omp-server-android.apk" "$B/app.aligned.apk"
"$BT/apksigner" verify "$B/omp-server-android.apk"

echo
echo "APK READY: $B/omp-server-android.apk"
