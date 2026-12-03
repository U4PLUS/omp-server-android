#!/usr/bin/env python3
"""移除 ELF .dynamic 中的 DT_AARCH64_BTI_PLT (0x70000001) 条目。

背景：NDK r27 的 libc++_shared.so 带这个 processor-specific 动态标签，
而 Android bionic 动态链接器不认识它，dlopen 时会打印：

    WARNING: linker: Warning: ".../libc++_shared.so" unused DT entry:
    unknown processor-specific (type 0x70000001 arg 0x0) (ignoring)

该标签只表示 PLT 带 BTI 指令，bionic 本来就忽略它，移除后行为完全一致，
但可以消掉这条噪音警告。做法是把该条目后面的动态条目整体前移 16 字节，
末尾补 DT_NULL，其余标签与顺序不变。

用法: patch-elf-dynamic.py <file.so> [...]
"""
import struct
import sys

BTI_PLT = 0x70000001
DT_NULL = 0


def patch(path: str) -> bool:
    with open(path, "rb") as f:
        data = bytearray(f.read())
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return False  # 非 ELF64 小端，跳过
    e_shoff = struct.unpack_from("<Q", data, 0x28)[0]
    e_shentsize = struct.unpack_from("<H", data, 0x3A)[0]
    e_shnum = struct.unpack_from("<H", data, 0x3C)[0]
    e_shstrndx = struct.unpack_from("<H", data, 0x3E)[0]
    if not e_shoff or not e_shnum:
        return False
    shstr_off = struct.unpack_from("<Q", data, e_shoff + e_shstrndx * e_shentsize + 0x18)[0]

    dyn_off = dyn_size = None
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        name_off = struct.unpack_from("<I", data, off)[0]
        end = data.index(b"\0", shstr_off + name_off)
        if data[shstr_off + name_off:end] == b".dynamic":
            dyn_off = struct.unpack_from("<Q", data, off + 0x18)[0]
            dyn_size = struct.unpack_from("<Q", data, off + 0x20)[0]
            break
    if dyn_off is None:
        return False

    n = dyn_size // 16
    entries = [struct.unpack_from("<QQ", data, dyn_off + i * 16) for i in range(n)]
    idx = [i for i, (tag, _) in enumerate(entries) if tag == BTI_PLT]
    if not idx:
        return False

    for i in idx:
        for j in range(i, n - 1):
            struct.pack_into("<QQ", data, dyn_off + j * 16, *entries[j + 1])
        struct.pack_into("<QQ", data, dyn_off + (n - 1) * 16, DT_NULL, 0)

    with open(path, "wb") as f:
        f.write(data)
    return True


def main() -> int:
    changed = 0
    for p in sys.argv[1:]:
        try:
            if patch(p):
                print(f"  已移除 DT_AARCH64_BTI_PLT: {p}")
                changed += 1
        except Exception as e:  # 损坏/非 ELF 文件不影响构建
            print(f"  跳过 {p}: {e}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
