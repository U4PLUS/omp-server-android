#!/usr/bin/env python3
"""把构建出的插件/组件打成统一格式的资源包，并生成 catalog.json。

用法:
  python3 build/package-plugins.py components-bundle packages [commit]
  python3 build/package-plugins.py components-bundle packages [commit] \
      --only mysql --catalog old/catalog.json

  --only <id>        只打包指定条目（用于单插件发布）
  --catalog <path>   与已有 catalog 合并：同 id 的条目被替换，其余保留

产物:
  packages/components/<id>-<version>.zip   open.mp 原生组件
  packages/plugins/<id>-<version>.zip      传统 SA-MP 插件
  packages/catalog.json                    资源市场索引

每个 zip 内含:
  manifest.json  元数据（id/kind/installTo/requires/sha256/...）
  <binary>.so    二进制本体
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
        binary = pkg["binary"]
        src = os.path.join(bundle, "plugins", pid, binary)
        if not os.path.isfile(src):
            print(f"  跳过 {pid}: 未找到 {src}")
            continue

        kind = pkg["kind"]
        install_to = "components" if kind == "component" else "plugins"
        version = pkg["version"]
        bsha = sha256_file(src)
        bsize = os.path.getsize(src)

        manifest = {
            "schema": SCHEMA,
            "id": pid,
            "name": pkg["name"],
            "version": version,
            "kind": kind,
            "abi": reg["abi"],
            "binary": binary,
            "installTo": install_to,
            "legacyPluginsEntry": kind == "plugin",
            "requires": pkg.get("requires", []),
            "description": pkg["description"],
            "author": pkg["author"],
            "license": pkg["license"],
            "homepage": pkg["homepage"],
            "sha256": bsha,
            "size": bsize,
            "builtAt": built_at,
            "coreVersion": reg["core"],
            "source": commit,
        }

        subdir = os.path.join(outdir, install_to)
        os.makedirs(subdir, exist_ok=True)
        zip_name = f"{pid}-{version}.zip"
        zip_path = os.path.join(subdir, zip_name)
        # 可选随包分发的 Pawn 头文件（如 mysql 的 omp-mysql.inc）
        inc_name = pkg.get("include")
        inc_src = os.path.join(bundle, "plugins", pid, inc_name) if inc_name else None
        if not (inc_src and os.path.isfile(inc_src)):
            inc_src = None
        else:
            manifest["include"] = inc_name
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
            z.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False, indent=2))
            z.write(src, binary)
            if inc_src:
                z.write(inc_src, inc_name)

        entry = dict(manifest)
        # Release 资产是扁平命名：catalog 里用 basename，分类由 installTo 表达
        entry["file"] = zip_name
        entry["path"] = f"{install_to}/{zip_name}"
        entry["sha256"] = sha256_file(zip_path)
        entry["size"] = os.path.getsize(zip_path)
        entry["binarySha256"] = bsha
        entries.append(entry)
        print(f"  {install_to}/{zip_name}  ({entry['size']} B)")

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
    plugs = len(packages) - comps
    print(f"catalog.json: {len(packages)} 个资源（组件 {comps} / 插件 {plugs}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
