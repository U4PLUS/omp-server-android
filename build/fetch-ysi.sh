#!/bin/bash
# 下载 YSI-Includes 头文件库到 <bundle>/pawnlibs/ysi/<tree>，
# 供 build/package-plugins.py 打包成 Pawn 库资源（kind=library）。
#
# 用法: bash build/fetch-ysi.sh [bundle 目录]   # 默认 components-bundle
#
# 只保留实际需要的 11 个目录（YSI 各模块 + amx），跳过 .git/.github/文档/测试。
set -e

BUNDLE="${1:-components-bundle}"
YSI_VERSION="${YSI_VERSION:-v5.10.0006}"
YSI_TREES="${YSI_TREES:-YSI YSI_Coding YSI_Core YSI_Data YSI_Extra YSI_Game YSI_Players YSI_Server YSI_Storage YSI_Visual amx}"
DEST="$BUNDLE/pawnlibs/ysi"

if [ -d "$DEST/YSI_Coding" ]; then
  echo "YSI 已存在，跳过下载: $DEST"
  exit 0
fi

URL="https://github.com/pawn-lang/YSI-Includes/releases/download/${YSI_VERSION}/YSI-Includes.zip"
MIRRORS=("https://gh-proxy.org/" "https://ghfast.top/" "")

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
ZIP="$TMP/ysi.zip"

ok=0
for m in "${MIRRORS[@]}"; do
  label="${m:-direct}"
  if curl -fsSL --max-time 300 -o "$ZIP" "${m}${URL}?t=$(date +%s)" 2>/dev/null; then
    echo "已从 $label 下载 YSI $YSI_VERSION ($(stat -c%s "$ZIP" 2>/dev/null || wc -c < "$ZIP") B)"
    ok=1
    break
  fi
  echo "  下载失败: $label"
done
if [ "$ok" != 1 ]; then
  echo "! 取不到 YSI，跳过（catalog 将不含 Pawn 库条目）"
  exit 0
fi

unzip -q "$ZIP" -d "$TMP/x"
SRC="$TMP/x/YSI-Includes"
if [ ! -d "$SRC" ]; then
  echo "! YSI 压缩包结构异常（缺少 YSI-Includes/），跳过"
  exit 0
fi

mkdir -p "$DEST"
for t in $YSI_TREES; do
  if [ -d "$SRC/$t" ]; then
    cp -r "$SRC/$t" "$DEST/"
  fi
done

n=$(find "$DEST" -name '*.inc' | wc -l | tr -d ' ')
if [ "$n" -lt 100 ]; then
  echo "! YSI 头文件数量异常 ($n)，清理后跳过"
  rm -rf "$DEST"
  exit 0
fi
echo "YSI 已就绪: $DEST ($n 个 .inc，$(du -sh "$DEST" | cut -f1))"
