#!/usr/bin/env bash
# CI 用：拉取重型插件的缺失依赖到各插件 lib/ 目录。
# 这些依赖体积大、不适合 vendored 进仓库；脚本在 runner 上浅克隆（depth 1）。
# 全部 clone 失败只警告不退出——对应插件会自动跳过，不阻塞 bundle。
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
clone() { # clone <url> <branch> <dest>
  local url="$1" branch="$2" dest="$3"
  if [ -d "$dest/.git" ] || [ -d "$dest" ] && [ -n "$(ls -A "$dest" 2>/dev/null)" ]; then
    echo "  已存在: $dest（跳过）"; return 0
  fi
  echo "  clone $url ($branch) -> ${dest#$ROOT/}"
  git clone --depth 1 --recurse-submodules --shallow-submodules --branch "$branch" "$url" "$dest" 2>&1 | sed 's/^/    /' || {
    # 无该分支则退回默认分支
    git clone --depth 1 --recurse-submodules --shallow-submodules "$url" "$dest" 2>&1 | sed 's/^/    /' || {
      echo "  警告: $dest 克隆失败，对应插件将跳过" >&2; return 0; }
  }
}

SV="$ROOT/plugins/sampvoice/lib"
ST="$ROOT/plugins/streamer/lib"

echo "==> sampvoice 依赖 (omp-sdk, omp-net)"
mkdir -p "$SV"
clone "https://github.com/openmultiplayer/open.mp-sdk.git"    master "$SV/omp-sdk"
clone "https://github.com/openmultiplayer/open.mp-network.git" master "$SV/omp-net"

echo "==> streamer 依赖 (eigen/boost/omp-sdk/omp-gdk/omp-network/samp-plugin-sdk/cmake-modules)"
mkdir -p "$ST"
clone "https://github.com/eigenteam/eigen-git-mirror.git"  3.4 "$ST/eigen"
clone "https://github.com/scipy/boost-headers-only.git"    ""  "$ST/boost"
clone "https://github.com/openmultiplayer/open.mp-sdk.git"    master "$ST/omp-sdk"
clone "https://github.com/openmultiplayer/open.mp-gdk.git"    master "$ST/omp-gdk"
clone "https://github.com/openmultiplayer/open.mp-network.git" master "$ST/omp-network"
clone "https://github.com/AmyrAhmady/samp-plugin-sdk.git"  master "$ST/samp-plugin-sdk"
clone "https://github.com/wiger3/cmake-modules.git"        master "$ST/cmake-modules"

echo "==> 依赖拉取完成"