#!/usr/bin/env python3
"""把构建出的插件/组件打成统一格式的资源包，并生成 catalog.json。

用法:
  python3 build/package-plugins.py components-bundle packages [commit]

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
    bundle = sys.argv[1]
    outdir = sys.argv[2]
    commit = sys.argv[3] if len(sys.argv) > 3 else ""
    reg_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "packages.json")
    reg = json.load(open(reg_path, encoding="utf-8"))

    built_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    entries = []

    for pkg in reg["packages"]:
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

    catalog = {
        "schema": SCHEMA,
        "generatedAt": built_at,
        "coreVersion": reg["core"],
        "abi": reg["abi"],
        "commit": commit,
        "count": len(entries),
        "packages": entries,
    }
    os.makedirs(outdir, exist_ok=True)
    with open(os.path.join(outdir, "catalog.json"), "w", encoding="utf-8") as f:
        json.dump(catalog, f, ensure_ascii=False, indent=2)

    comps = sum(1 for e in entries if e["kind"] == "component")
    plugs = len(entries) - comps
    print(f"catalog.json: {len(entries)} 个资源（组件 {comps} / 插件 {plugs}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
