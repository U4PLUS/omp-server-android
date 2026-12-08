#!/usr/bin/env python3
"""把构建出的插件/组件/Pawn 库打成统一格式的资源包，并生成 catalog.json。

用法:
  python3 build/package-plugins.py components-bundle packages [commit]
  python3 build/package-plugins.py components-bundle packages [commit] \
      --only mysql --catalog old/catalog.json

  --only <id>        只打包指定条目（用于单插件发布）
  --catalog <path>   与已有 catalog 合并：同 id 的条目被替换，其余保留

产物:
  packages/components/<id>-<version>.zip   open.mp 原生组件
  packages/plugins/<id>-<version>.zip      传统 SA-MP 插件
  packages/pawncc/include/<id>-<version>.zip 纯 Pawn 库
  packages/catalog.json                    资源市场索引

zip 内为「服务器目录结构」，解压即落地：
  components/<binary>.so          组件
  plugins/<binary>.so             传统插件
  pawncc/include/<name>.inc       可选 Pawn 头文件（可多个）
  pawncc/include/<dir>/...        纯 Pawn 库（保留子目录）

源码位置:
  <bundle>/plugins/<id>/<binary>       二进制
  <bundle>/plugins/<id>/<name>.inc     头文件（includes 数组里的每个）
  <bundle>/pawnlibs/<id>/<tree>/...    纯 Pawn 库目录树
"""
import hashlib
import json
import os
import sys
import time
import zipfile

SCHEMA = 1


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def release_url(reg, file_name):
    repo = reg.get("repo", "")
    tag = reg.get("tag", "packages")
    if not repo:
        return ""
    return f"https://github.com/{repo}/releases/download/{tag}/{file_name}"


def collect_inc(pkg, bundle):
    """返回 [(inc名, 绝对路径)]，按 packages.json 的 includes 顺序。"""
    names = pkg.get("includes")
    if names is None:
        single = pkg.get("include")
        names = [single] if single else []
    out = []
    for name in names:
        if not name:
            continue
        path = os.path.join(bundle, "plugins", pkg["id"], os.path.basename(name))
        if os.path.isfile(path):
            out.append((os.path.basename(name), path))
        else:
            print(f"  ! {pkg['id']}: 缺少头文件 {name}")
    return out


def pack_library(pkg, bundle, outdir, reg, built_at, commit):
    """纯 Pawn 库：把 <bundle>/pawnlibs/<id>/<tree> 下所有 .inc 压进 pawncc/include/。"""
    pid = pkg["id"]
    src_root = os.path.join(bundle, "pawnlibs", pid)
    trees = pkg.get("tree") or []
    if not os.path.isdir(src_root):
        print(f"  跳过 {pid}: 未找到 {src_root}")
        return None
    pairs = []          # (绝对路径, zip 内路径)
    tops = []
    flat = bool(pkg.get("flat"))
    if flat:
        # 根目录平铺的库（json.inc / errors.inc / amx_assembly 的 24 个 .inc）：
        # 只收根级文件，卸载清单精确到每个文件，绝不整目录删 pawncc/include。
        for fn in sorted(os.listdir(src_root)):
            ap = os.path.join(src_root, fn)
            if os.path.isfile(ap) and fn.endswith(".inc"):
                pairs.append((ap, "pawncc/include/" + fn))
    for top in trees:
        d = os.path.join(src_root, top)
        if not os.path.isdir(d):
            print(f"  ! {pid}: 缺少目录 {top}")
            continue
        keep = False
        for root, dirs, files in os.walk(d):
            dirs[:] = [x for x in dirs if x not in (".git", ".github")]
            for fn in sorted(files):
                if not fn.endswith(".inc"):
                    continue
                ap = os.path.join(root, fn)
                rel = os.path.relpath(ap, src_root).replace(os.sep, "/")
                pairs.append((ap, "pawncc/include/" + rel))
                keep = True
        if keep:
            tops.append(top)
    if not pairs:
        print(f"  跳过 {pid}: 没有找到 .inc")
        return None

    version = pkg["version"]
    zip_name = f"{pid}-{version}.zip"
    subdir = os.path.join(outdir, "pawncc", "include")
    os.makedirs(subdir, exist_ok=True)
    zip_path = os.path.join(subdir, zip_name)
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for ap, rel in pairs:
            z.write(ap, rel)

    files = sorted({rel for _, rel in pairs}) if flat else [f"pawncc/include/{t}" for t in tops]
    entry = {
        "schema": SCHEMA,
        "id": pid,
        "name": pkg["name"],
        "name_en": pkg.get("name_en", ""),
        "version": version,
        "kind": "library",
        "abi": "any",
        "binary": "",
        "installTo": "pawncc/include",
        "include": "",
        "includes": [],
        "legacyPluginsEntry": False,
        "files": files,
        "requires": pkg.get("requires", []),
        "description": pkg["description"],
        "description_en": pkg.get("description_en", ""),
        "author": pkg["author"],
        "license": pkg["license"],
        "homepage": pkg["homepage"],
        "coreVersion": reg["core"],
        "builtAt": built_at,
        "source": commit,
        "file": zip_name,
        "path": f"pawncc/include/{zip_name}",
        "url": release_url(reg, zip_name),
        "size": os.path.getsize(zip_path),
        "sha256": sha256_file(zip_path),
        "binarySize": 0,
        "binarySha256": "",
    }
    print(f"  pawncc/include/{zip_name}  ({entry['size']} B, {len(pairs)} 个 .inc)  -> {', '.join(files)}")
    return entry


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    args = sys.argv[1:]
    only = None
    merge_catalog = None
    if "--only" in args:
        i = args.index("--only")
        only = args[i + 1]
        del args[i:i + 2]
    if "--catalog" in args:
        i = args.index("--catalog")
        merge_catalog = args[i + 1]
        del args[i:i + 2]
    bundle = args[0]
    outdir = args[1]
    commit = args[2] if len(args) > 2 else ""
    reg_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "packages.json")
    reg = json.load(open(reg_path, encoding="utf-8"))

    built_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    entries = []

    if only:
        reg_pkgs = [p for p in reg["packages"] if p["id"] == only]
        if not reg_pkgs:
            print(f"错误: packages.json 里没有 id={only}", file=sys.stderr)
            return 2
    else:
        reg_pkgs = reg["packages"]

    for pkg in reg_pkgs:
        pid = pkg["id"]
        kind = pkg["kind"]

        if kind == "library":
            entry = pack_library(pkg, bundle, outdir, reg, built_at, commit)
            if entry:
                entries.append(entry)
            continue

        binary = pkg["binary"]
        src = os.path.join(bundle, "plugins", pid, binary)
        if not os.path.isfile(src):
            print(f"  跳过 {pid}: 未找到 {src}")
            continue

        install_to = "components" if kind == "component" else "plugins"
        version = pkg["version"]
        bsha = sha256_file(src)
        bsize = os.path.getsize(src)

        incs = collect_inc(pkg, bundle)

        # zip 内路径 = 服务器目录结构
        files = [f"{install_to}/{binary}"] + [f"pawncc/include/{n}" for n, _ in incs]

        subdir = os.path.join(outdir, install_to)
        os.makedirs(subdir, exist_ok=True)
        zip_name = f"{pid}-{version}.zip"
        zip_path = os.path.join(subdir, zip_name)
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
            z.write(src, f"{install_to}/{binary}")
            for name, inc_src in incs:
                z.write(inc_src, f"pawncc/include/{name}")

        inc_names = [n for n, _ in incs]
        entry = {
            "schema": SCHEMA,
            "id": pid,
            "name": pkg["name"],
            "name_en": pkg.get("name_en", ""),
            "version": version,
            "kind": kind,
            "abi": reg["abi"],
            "binary": binary,
            "installTo": install_to,
            "include": inc_names[0] if inc_names else "",
            "includes": inc_names,
            "legacyPluginsEntry": kind == "plugin",
            "files": files,
            "requires": pkg.get("requires", []),
            "description": pkg["description"],
        "description_en": pkg.get("description_en", ""),
            "author": pkg["author"],
            "license": pkg["license"],
            "homepage": pkg["homepage"],
            "coreVersion": reg["core"],
            "builtAt": built_at,
            "source": commit,
            "file": zip_name,
            "path": f"{install_to}/{zip_name}",
            "url": release_url(reg, zip_name),
            "size": os.path.getsize(zip_path),
            "sha256": sha256_file(zip_path),
            "binarySize": bsize,
            "binarySha256": bsha,
        }
        entries.append(entry)
        print(f"  {install_to}/{zip_name}  ({entry['size']} B)  -> {', '.join(files)}")

    packages = entries
    old_commit = ""
    if merge_catalog and os.path.isfile(merge_catalog):
        old = json.load(open(merge_catalog, encoding="utf-8"))
        old_commit = old.get("commit", "")
        new_ids = {e["id"] for e in entries}
        merged = [e for e in old.get("packages", []) if e["id"] not in new_ids]
        merged.extend(entries)
        # 保持注册表顺序，未知的旧条目追加在后
        order = {p["id"]: n for n, p in enumerate(reg["packages"])}
        merged.sort(key=lambda e: order.get(e["id"], 999))
        packages = merged
        print(f"  合并 catalog: 保留 {len(merged) - len(entries)} 条，替换/新增 {len(entries)} 条")
    if not commit:
        commit = old_commit

    catalog = {
        "schema": SCHEMA,
        "generatedAt": built_at,
        "coreVersion": reg["core"],
        "abi": reg["abi"],
        "commit": commit,
        "count": len(packages),
        "packages": packages,
    }
    os.makedirs(outdir, exist_ok=True)
    with open(os.path.join(outdir, "catalog.json"), "w", encoding="utf-8") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=2)

    comps = sum(1 for e in packages if e["kind"] == "component")
    plugs = sum(1 for e in packages if e["kind"] == "plugin")
    libs = sum(1 for e in packages if e["kind"] == "library")
    print(f"catalog.json: {len(packages)} 个资源（组件 {comps} / 插件 {plugs} / Pawn库 {libs}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
