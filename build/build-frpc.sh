#!/usr/bin/env bash
# =============================================================================
# 从源码交叉编译 frp 客户端 (frpc)，目标 Android arm64
#
# frp 是纯 Go 程序，CGO_ENABLED=0 GOOS=android 即可交叉编译，
# 产物放到 tools/frpc，随后由 build-native.sh 收集为 bundle/libs/frpc，
# 打包 APK 时重命名为 libfrpc.so（Android 只允许从 nativeLibraryDir 执行）。
#
# 用法: ./build/build-frpc.sh [输出路径]
# 环境: FRP_VERSION=v0.61.1 可指定版本；默认取 GitHub latest release
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$ROOT/tools/frpc}"

log() { echo "==> [frpc] $*"; }

if [ -f "$OUT" ]; then
  log "已存在 $OUT，跳过"
  exit 0
fi

if ! command -v go >/dev/null 2>&1; then
  log "警告: 未找到 go，跳过 frpc 构建（APK 将不含 FRP 功能）"
  exit 0
fi

VER="${FRP_VERSION:-}"
if [ -z "$VER" ]; then
  VER=$(curl -fsSL --max-time 20 https://api.github.com/repos/fatedier/frp/releases/latest \
        | sed -n 's/.*"tag_name": *"\([^"]*\)".*/\1/p' | head -n1 || true)
fi
[ -n "$VER" ] || VER="v0.61.1"
log "frp 版本: $VER"

SRC="$ROOT/build/frpc-src"
rm -rf "$SRC"
mkdir -p "$SRC"
log "克隆 frp 源码..."
git clone --depth 1 --branch "$VER" https://github.com/fatedier/frp.git "$SRC" \
  || { log "警告: 克隆失败，跳过 frpc"; exit 0; }

log "交叉编译 frpc (android/arm64)..."
cd "$SRC"
# -tags noweb：新版 frp 的 web/frpc/embed.go 用 //go:embed dist 内嵌管理面板，
# 而 git 源码里的 dist 是构建时生成的（仓库中不存在），不跳过会报
# "pattern dist: no matching files found"。frpc 不需要面板，直接 noweb。
CGO_ENABLED=0 GOOS=android GOARCH=arm64 \
  go build -trimpath -tags noweb -ldflags "-s -w" -o "$OUT" ./cmd/frpc

chmod +x "$OUT" 2>/dev/null || true
log "完成: $OUT ($(stat -c%s "$OUT" 2>/dev/null || echo '?') bytes)"
