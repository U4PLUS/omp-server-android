#!/usr/bin/env python3
"""校验 packages/ 下的资源包格式（供 CI 使用）。

用法: python3 build/verify-packages.py [packages 目录] [--require-all]

校验内容:
  - catalog 的 count 与实际条目数一致
  - 每个 zip 完好、无损坏
  - 二进制类: <installTo>/<binary> 与全部 pawncc/include/<inc> 都在包内，且无多余文件
  - Pawn 库: files 里的每个目录下至少有 .inc，且没有目录之外的条目
  - 所有条目的顶层目录只能是 components / plugins / pawncc
"""
import json
import os
import sys
import zipfile

ROOTS = ("components", "plugins", "pawncc")


def main():
    args = [a for a in sys.argv[1:]]
    require_all = "--require-all" in args
    args = [a for a in args if not a.startswith("--")]
    base = args[0] if args else "packages"

    cat = json.load(open(os.path.join(base, "catalog.json"), encoding="utf-8"))
    print("catalog: count=%d commit=%s core=%s abi=%s" % (
        cat["count"], cat.get("commit", ""), cat.get("coreVersion", ""), cat.get("abi", "")))
    if cat["count"] != len(cat["packages"]):
        raise SystemExit("catalog.count 与实际条目数不一致")

    ok = True
    checked = 0
    for e in cat["packages"]:
        p = os.path.join(base, e["path"])
        if not os.path.isfile(p):
            if require_all:
                print("  %-16s 缺失: %s" % (e["id"], p))
                ok = False
            else:
                print("  %-16s 跳过（不在本次产物中）" % e["id"])
            continue
        checked += 1
        with zipfile.ZipFile(p) as z:
            names = z.namelist()
            bad = z.testzip()

        if e["kind"] == "library":
            # files 有两种写法：目录前缀（YSI 这类多目录库）或具体文件（平铺库）
            ents = [d.rstrip("/") for d in (e.get("files") or [])]
            dirs = [d for d in ents if not d.endswith(".inc")]
            files = [d for d in ents if d.endswith(".inc")]
            missing = [f for f in files if f not in names]
            for d in dirs:
                prefix = d + "/"
                if not any(n.startswith(prefix) and n.endswith(".inc") for n in names):
                    missing.append(d)
            extra = [n for n in names
                     if n not in files and not any(n.startswith(d + "/") for d in dirs)]
        else:
            incs = e.get("includes") or ([e["include"]] if e.get("include") else [])
            need = ["%s/%s" % (e["installTo"], e["binary"])] + \
                   ["pawncc/include/" + i for i in incs]
            missing = [n for n in need if n not in names]
            extra = [n for n in names if n not in need]

        root_ok = all(n.split("/")[0] in ROOTS for n in names)
        good = not bad and not missing and not extra and root_ok
        ok = ok and good
        print("  %-16s %-9s %-9s %s  %d 个文件  %s" % (
            e["id"], e["kind"], e["version"], "OK" if good else "BAD",
            len(names), "%d B" % e["size"]))
        if not good:
            print("    bad=%s missing=%s extra=%s root_ok=%s" % (bad, missing, extra, root_ok))

    print("已校验 %d 个包" % checked)
    if not ok:
        raise SystemExit("资源包格式校验失败")


if __name__ == "__main__":
    main()
