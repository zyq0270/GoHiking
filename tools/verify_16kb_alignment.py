#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""复核 APK（或已解压的 lib/ 目录）内 native .so 的 16 KB 页对齐情况。

只读 ELF32 / ELF64 的 program header，找出 p_align < 16384 的 PT_LOAD 段。
纯 Python 标准库实现，不依赖 readelf / llvm-readelf / 第三方包。

背景：Android 15（API 35）起支持 16 KB 页大小，Google Play 自 2025-11-01 对
targetSdk >= 35 的应用要求 native 库按 16 KB 对齐。GoHiking 使用的高德三合一 SDK
（3dmap-location-search）自带的 .so 仍是 4 KB 对齐，属**上游缺陷**——本脚本只把
问题**可见化**，不能也无意修复第三方 .so（不要重打包 SDK）。

用法：
    python tools/verify_16kb_alignment.py --apk app/build/outputs/apk/release/GoHiking-release-v0-7-0.apk
    python tools/verify_16kb_alignment.py --dir app/build/intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib
    # 已知不合规项只报告、不阻断（CI 用这个模式）
    python tools/verify_16kb_alignment.py --apk <apk> --allow-list libamap3dmap.so ...

退出码：存在**未列入 --allow-list** 的不合规 .so 时为 1；全合规或不合规项全部被
豁免时为 0。--allow-list 匹配 .so 文件名（basename），不含路径。
"""

import argparse
import os
import struct
import sys
import zipfile

PAGE_16K = 16384
PT_LOAD = 1

# e_ident 索引
EI_CLASS = 4   # 1=ELF32, 2=ELF64
EI_DATA = 5    # 1=小端, 2=大端
ELFCLASS32 = 1
ELFCLASS64 = 2
ELFDATA2LSB = 1
ELFDATA2MSB = 2


def parse_program_headers(data):
    """解析 ELF 的 program header，返回 [(p_type, p_align), ...]（按表内顺序）。

    只读取头部与 program header table，不读取段内容；因此既适用于完整 .so 文件，
    也适用于从 APK 里按条目读出的字节。
    """
    if len(data) < 16 or data[:4] != b"\x7fELF":
        raise ValueError("不是 ELF 文件（magic 不匹配）")
    elf_class = data[EI_CLASS]
    encoding = data[EI_DATA]
    if encoding == ELFDATA2LSB:
        endian = "<"
    elif encoding == ELFDATA2MSB:
        endian = ">"
    else:
        raise ValueError("不支持的 ELF 字节序: %d" % encoding)

    if elf_class == ELFCLASS64:
        e_phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        e_phentsize = struct.unpack_from(endian + "H", data, 54)[0]
        e_phnum = struct.unpack_from(endian + "H", data, 56)[0]
        ph_struct_size = 56
        type_fmt, align_off, align_fmt = endian + "I", 48, endian + "Q"
    elif elf_class == ELFCLASS32:
        e_phoff = struct.unpack_from(endian + "I", data, 28)[0]
        e_phentsize = struct.unpack_from(endian + "H", data, 42)[0]
        e_phnum = struct.unpack_from(endian + "H", data, 44)[0]
        ph_struct_size = 32
        type_fmt, align_off, align_fmt = endian + "I", 28, endian + "I"
    else:
        raise ValueError("不支持的 ELF class: %d" % elf_class)

    if e_phentsize < ph_struct_size:
        raise ValueError("e_phentsize(%d) 小于 program header 结构大小(%d)" % (e_phentsize, ph_struct_size))

    result = []
    for index in range(e_phnum):
        off = e_phoff + index * e_phentsize
        if off + ph_struct_size > len(data):
            raise ValueError("第 %d 个 program header 越界" % index)
        p_type = struct.unpack_from(type_fmt, data, off)[0]
        p_align = struct.unpack_from(align_fmt, data, off + align_off)[0]
        result.append((p_type, p_align))
    return result


def load_alignments(data):
    """返回所有 PT_LOAD 段的 p_align 列表（保持表内顺序）。"""
    return [align for p_type, align in parse_program_headers(data) if p_type == PT_LOAD]


def noncompliant_load_alignments(data, page=PAGE_16K):
    """返回 p_align < page 的 PT_LOAD 段 p_align 列表。"""
    return [align for align in load_alignments(data) if align < page]


def iter_so_from_apk(apk_path):
    """产出 (abi, filename, bytes)，遍历 APK 内 lib/<abi>/<name>.so。"""
    with zipfile.ZipFile(apk_path) as archive:
        for info in archive.infolist():
            parts = info.filename.split("/")
            if len(parts) == 3 and parts[0] == "lib" and parts[2].endswith(".so"):
                yield parts[1], parts[2], archive.read(info)


def iter_so_from_dir(lib_dir):
    """产出 (abi, filename, bytes)，遍历解压后的 lib/ 目录下任意深度的 .so。"""
    for dirpath, _dirnames, filenames in os.walk(lib_dir):
        for filename in sorted(filenames):
            if not filename.endswith(".so"):
                continue
            full_path = os.path.join(dirpath, filename)
            rel = os.path.relpath(full_path, lib_dir).replace("\\", "/")
            parts = rel.split("/")
            abi = parts[0] if len(parts) >= 2 else "."
            with open(full_path, "rb") as handle:
                yield abi, filename, handle.read()


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="检查 APK / lib 目录内 native .so 的 ELF LOAD 段是否 16 KB 页对齐",
    )
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--apk", help="APK 文件路径（用 zipfile 读取 lib/*/*.so）")
    source.add_argument("--dir", help="已解压的 lib/ 目录路径（其下为 <abi>/*.so）")
    parser.add_argument(
        "--allow-list", nargs="*", default=[], metavar="NAME",
        help="已知不合规的 .so 文件名，命中者只报告不阻断（上游 SDK 未修复时用）",
    )
    args = parser.parse_args(argv)

    allow = set(args.allow_list)
    if args.apk:
        source_desc = "APK " + args.apk
        entries = list(iter_so_from_apk(args.apk))
    else:
        source_desc = "目录 " + args.dir
        if not os.path.isdir(args.dir):
            print("[ERROR] --dir 不是有效目录: %s" % args.dir, file=sys.stderr)
            return 2
        entries = list(iter_so_from_dir(args.dir))

    print("16 KB 页对齐复核 | 来源: %s" % source_desc)
    print("规则: PT_LOAD 段 p_align 必须 >= 16384 (0x4000)")
    if allow:
        print("allow-list (只报告不阻断): %s" % ", ".join(sorted(allow)))

    if not entries:
        print("[WARN] 未找到任何 lib/*/*.so —— 无可检查对象（不算不合规）")
        return 0

    bad_libs = []       # (abi, name, [(load_index, p_align), ...])
    parse_errors = []
    for abi, name, data in entries:
        try:
            aligns = load_alignments(data)
        except (ValueError, struct.error) as exc:
            parse_errors.append("%s/%s: %s" % (abi, name, exc))
            continue
        bad = [(i, a) for i, a in enumerate(aligns) if a < PAGE_16K]
        if bad:
            bad_libs.append((abi, name, bad))

    for abi, name, bad in bad_libs:
        tag = "ALLOWED" if name in allow else "NG"
        for load_index, p_align in bad:
            print("[%s] abi=%-12s name=%-32s LOAD#%d p_align=0x%x (%d) < 16384"
                  % (tag, abi, name, load_index, p_align, p_align))

    for err in parse_errors:
        print("[WARN] 无法解析 %s（跳过，不计入合规）" % err, file=sys.stderr)

    allowed = [item for item in bad_libs if item[1] in allow]
    blocking = [item for item in bad_libs if item[1] not in allow]
    total_bad_segments = sum(len(item[2]) for item in bad_libs)
    print("汇总: 总 .so %d / 合规 %d / 不合规 %d (其中 allow-list 豁免 %d, 阻断 %d) "
          "/ 不合规 LOAD 段 %d / 解析失败 %d"
          % (len(entries), len(entries) - len(bad_libs), len(bad_libs),
             len(allowed), len(blocking), total_bad_segments, len(parse_errors)))

    if blocking:
        print("结论: 存在 %d 个未豁免的 16 KB 不合规 .so" % len(blocking), file=sys.stderr)
        return 1
    if bad_libs:
        print("结论: %d 个不合规 .so 全部由 allow-list 豁免（只报告，不阻断）" % len(bad_libs))
    else:
        print("结论: 全部合规")
    return 0


if __name__ == "__main__":
    sys.exit(main())
