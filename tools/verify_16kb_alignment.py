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
    python tools/verify_16kb_alignment.py --apk app/build/outputs/apk/release/GoHiking-release-v0-10-1.apk
    python tools/verify_16kb_alignment.py --dir app/build/intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib
    # 已知不合规项只报告、不阻断（CI 用这个模式）
    python tools/verify_16kb_alignment.py --apk <apk> --allow-list 'libAMapSDK_MAP*'

退出码：存在**未列入 --allow-list** 的不合规 .so、ELF 解析失败或没有可检查对象时为 1；
输入/参数不合法时为 2；全合规或不合规项全部被豁免时为 0。
--allow-list 匹配 .so 文件名（basename），支持精确名与 glob，不含路径。
"""

import argparse
import os
import fnmatch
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
    if e_phnum == 0:
        raise ValueError("ELF 没有 program header，不是有效的共享库")

    result = []
    for index in range(e_phnum):
        off = e_phoff + index * e_phentsize
        if off + ph_struct_size > len(data):
            raise ValueError("第 %d 个 program header 越界" % index)
        p_type = struct.unpack_from(type_fmt, data, off)[0]
        p_align = struct.unpack_from(align_fmt, data, off + align_off)[0]
        if p_align and p_align & (p_align - 1):
            raise ValueError("第 %d 个 program header 的 p_align 不是 2 的幂" % index)
        result.append((p_type, p_align))
    return result


def load_alignments(data):
    """返回所有 PT_LOAD 段的 p_align 列表（保持表内顺序）。"""
    aligns = [align for p_type, align in parse_program_headers(data) if p_type == PT_LOAD]
    if not aligns:
        raise ValueError("ELF 没有 PT_LOAD 段，不是有效的共享库")
    return aligns


def noncompliant_load_alignments(data, page=PAGE_16K):
    """返回 p_align < page 的 PT_LOAD 段 p_align 列表。"""
    return [align for align in load_alignments(data) if align < page]


def iter_so_from_apk(apk_path):
    """产出 (abi, filename, bytes)，只接受规范的 lib/<abi>/<name>.so 条目。"""
    seen = set()
    with zipfile.ZipFile(apk_path) as archive:
        for info in archive.infolist():
            name = info.filename
            if info.is_dir() or not name.endswith(".so"):
                continue
            parts = name.split("/")
            unsafe = ("\\" in name or name.startswith("/")
                      or any(part in ("", ".", "..") for part in parts))
            if unsafe:
                raise ValueError("APK 含不安全的 native 路径: %r" % name)
            if parts[0] != "lib":
                continue  # assets/ 等目录里的 .so 不是 Android native 库
            if len(parts) != 3:
                raise ValueError("APK native 路径不是 lib/<abi>/<name>.so: %r" % name)
            abi, filename = parts[1], parts[2]
            key = (abi, filename)
            if key in seen:
                raise ValueError("APK 含重复 native 条目: %s/%s" % key)
            seen.add(key)
            yield abi, filename, archive.read(info)


def iter_so_from_dir(lib_dir):
    """产出 (abi, filename, bytes)，遍历解压后的 lib/ 目录下任意深度的 .so。"""
    def raise_walk_error(error):
        raise error

    for dirpath, dirnames, filenames in os.walk(lib_dir, onerror=raise_walk_error):
        dirnames.sort()
        for filename in sorted(filenames):
            if not filename.endswith(".so"):
                continue
            full_path = os.path.join(dirpath, filename)
            if os.path.islink(full_path):
                raise ValueError("拒绝读取符号链接 .so: %s" % full_path)
            rel = os.path.relpath(full_path, lib_dir).replace("\\", "/")
            parts = rel.split("/")
            abi = parts[0] if len(parts) >= 2 else "."
            with open(full_path, "rb") as handle:
                yield abi, filename, handle.read()


def validate_allow_list(patterns):
    for pattern in patterns:
        if (not pattern or pattern in (".", "..")
                or any(ch in pattern for ch in ("/", "\\", "\x00"))):
            raise ValueError("allow-list 必须是非空 basename/glob，不能含路径: %r" % pattern)


def force_utf8_console():
    for stream in (sys.stdout, sys.stderr):
        if not hasattr(stream, "reconfigure"):
            continue
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (ValueError, OSError):
            pass


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="检查 APK / lib 目录内 native .so 的 ELF LOAD 段是否 16 KB 页对齐",
    )
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--apk", help="APK 文件路径（用 zipfile 读取 lib/*/*.so）")
    source.add_argument("--dir", help="已解压的 lib/ 目录路径（其下为 <abi>/*.so）")
    parser.add_argument(
        "--allow-list", nargs="*", default=[], metavar="NAME",
        help="已知不合规的 .so 文件名/glob，命中者只报告不阻断（basename，不含路径）",
    )
    args = parser.parse_args(argv)
    force_utf8_console()

    allow = set(args.allow_list)
    try:
        validate_allow_list(allow)
        if args.apk:
            source_desc = "APK " + args.apk
            entries = list(iter_so_from_apk(args.apk))
        else:
            source_desc = "目录 " + args.dir
            if not os.path.isdir(args.dir):
                print("[ERROR] --dir 不是有效目录: %s" % args.dir, file=sys.stderr)
                return 2
            entries = list(iter_so_from_dir(args.dir))
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as exc:
        print("[ERROR] 无法读取检查对象: %s" % exc, file=sys.stderr)
        return 2

    print("16 KB 页对齐复核 | 来源: %s" % source_desc)
    print("规则: PT_LOAD 段 p_align 必须 >= 16384 (0x4000)")
    if allow:
        print("allow-list (只报告不阻断，按 basename 精确匹配或 glob): %s"
              % ", ".join(sorted(allow)))

    if not entries:
        print("[ERROR] 未找到任何 lib/*/*.so，无法完成 16 KB 对齐复核", file=sys.stderr)
        return 1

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

    def matching_patterns(lib_name):
        """只接受 basename 精确匹配或 glob；空串/隐式前缀不能豁免全部库。"""
        lib_lower = lib_name.lower()
        return [pattern for pattern in allow
                if lib_lower == pattern.lower()
                or (any(ch in pattern for ch in "*?[")
                    and fnmatch.fnmatchcase(lib_lower, pattern.lower()))]

    allowed_hits = {}   # allow 里的模式 -> 命中的 .so 名集合
    for abi, name, bad in bad_libs:
        hits = matching_patterns(name)
        for pattern in hits:
            allowed_hits.setdefault(pattern, set()).add(name)
        tag = "ALLOWED" if hits else "NG"
        for load_index, p_align in bad:
            print("[%s] abi=%-12s name=%-32s LOAD#%d p_align=0x%x (%d) < 16384"
                  % (tag, abi, name, load_index, p_align, p_align))

    for err in parse_errors:
        print("[ERROR] 无法解析 %s（门禁失败）" % err, file=sys.stderr)

    allowed = [item for item in bad_libs if matching_patterns(item[1])]
    blocking = [item for item in bad_libs if not matching_patterns(item[1])]
    total_bad_segments = sum(len(item[2]) for item in bad_libs)
    compliant = len(entries) - len(bad_libs) - len(parse_errors)
    print("汇总: 总 .so %d / 合规 %d / 不合规 %d (其中 allow-list 豁免 %d, 阻断 %d) "
          "/ 不合规 LOAD 段 %d / 解析失败 %d"
          % (len(entries), compliant, len(bad_libs),
             len(allowed), len(blocking), total_bad_segments, len(parse_errors)))

    if parse_errors:
        print("结论: %d 个 .so 无法解析，不能判定为合规" % len(parse_errors), file=sys.stderr)
        return 1

    # ⚠⚠ 审查修复：**豁免清单命中 0 条 = 清单失效 = 门禁失效**，必须当成失败。
    #   历史上 allow-list 写 `libamap3dmap.so`、实际 .so 是 `libAMapSDK_MAP_v10_0_700.so`
    #   ⇒ 一条都没命中，而 CI 的 `|| true` 把非零退出码吞了 ⇒ 门禁从未生效。
    if allow:
        print("allow-list 命中明细: %s"
              % (", ".join("%s -> %s" % (k, sorted(v)) for k, v in sorted(allowed_hits.items()))
                 if allowed_hits else "（无命中）"))
        unmatched = [p for p in allow if p not in allowed_hits]
        if unmatched:
            msg = ("allow-list 中 %d 条模式未命中任何不合规 .so: %s —— "
                   "豁免清单已失效（SDK 改了 .so 名？），请更新清单或去掉多余条目"
                   % (len(unmatched), ", ".join(sorted(unmatched))))
            print("[FAIL] " + msg, file=sys.stderr)
            return 1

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
