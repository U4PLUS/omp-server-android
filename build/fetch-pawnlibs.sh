#!/bin/bash
# 下载「根目录平铺」的纯 Pawn 头文件库到 <bundle>/pawnlibs/<id>/，
# 供 build/package-plugins.py 以 kind=library（flat 模式）打包。
# 用法: bash build/fetch-pawnlibs.sh [bundle 目录]   # 默认 components-bundle
#
# 这些库的 .inc 必须平铺在 pawncc/include/ 根下（Pawn 的 #include <x> 不递归子目录），
# 所以只取上游仓库根级 .inc，跳过 src/ test/ windows/ 等目录。
set -e
BUNDLE="${1:-components-bundle}"
MIRRORS=("https://gh-proxy.org/" "https://ghfast.top/" "")

# fetch_flat <id> <repo> <tag> [最少文件数]
fetch_flat() {
  local id="$1" repo="$2" tag="$3" min="${4:-1}"
  local dest="$BUNDLE/pawnlibs/$id"
  local have
  have=$(find "$dest" -maxdepth 1 -name '*.inc' 2>/dev/null | wc -l | tr -d ' ')
  if [ "${have:-0}" -ge "$min" ]; then
    echo "$id: 已存在（$have 个 .inc），跳过下载"
    return 0
  fi
  local url="https://github.com/${repo}/archive/refs/tags/${tag}.tar.gz"
  local tmp ok=0 m label
  tmp=$(mktemp -d)
  for m in "${MIRRORS[@]}"; do
    label="${m:-direct}"
    if curl -fsSL --max-time 240 -o "$tmp/p.tgz" "${m}${url}?t=$(date +%s)" 2>/dev/null; then
      echo "$id: 已从 $label 下载 $tag"
      ok=1
      break
    fi
    echo "  下载失败: $label"
  done
  if [ "$ok" != 1 ]; then
    echo "! $id: 取不到 ${repo}@${tag}，跳过"
    rm -rf "$tmp"
    return 1
  fi
  mkdir -p "$tmp/x"
  tar -xzf "$tmp/p.tgz" -C "$tmp/x"
  local src
  src=$(find "$tmp/x" -maxdepth 1 -mindepth 1 -type d | head -n1)
  if [ -z "$src" ] || [ ! -d "$src" ]; then
    echo "! $id: 压缩包结构异常，跳过"
    rm -rf "$tmp"
    return 1
  fi
  mkdir -p "$dest"
  find "$src" -maxdepth 1 -type f -name '*.inc' -exec cp -f {} "$dest/" \;
  local n
  n=$(find "$dest" -maxdepth 1 -name '*.inc' | wc -l | tr -d ' ')
  rm -rf "$tmp"
  if [ "$n" -lt "$min" ]; then
    echo "! $id: 头文件数量异常（$n < $min），清理后跳过"
    rm -rf "$dest"
    return 1
  fi
  echo "$id: $n 个 .inc -> $dest"
}

fetch_flat pawn-json   Southclaws/pawn-json    1.4.1  2 || true
fetch_flat pawn-errors Southclaws/pawn-errors  1.2.3  2 || true
fetch_flat amx-asm     pawn-lang/amx_assembly  v1.0   10 || true

echo "--- pawnlibs 汇总 ---"
find "$BUNDLE/pawnlibs" -maxdepth 2 -name '*.inc' 2>/dev/null | sed "s#^$BUNDLE/##" | sort | head -40 || true
