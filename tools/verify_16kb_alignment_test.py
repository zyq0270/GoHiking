#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_16kb_alignment.py 的纯逻辑自测（unittest，无需 Android SDK / 真实 .so）。

手工构造最小 ELF64 头 + 2 个 program header（4 KB 与 16 KB），验证解析正确；
另覆盖 ELF32、非 LOAD 段忽略、magic 校验与整脚本的 --allow-list 退出码。

运行：
    python tools/verify_16kb_alignment_test.py
    python -m unittest discover -s tools -p "verify_16kb_alignment_test.py"
"""

import struct
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from verify_16kb_alignment import (  # noqa: E402
    ELFCLASS32,
    ELFCLASS64,
    ELFDATA2LSB,
    ELFDATA2MSB,
    PT_LOAD,
    load_alignments,
    main,
    noncompliant_load_alignments,
    parse_program_headers,
)

PT_NOTE = 4


def _build_elf(elf_class, encoding, headers):
    """构造最小 ELF 头 + program header table。

    headers: [(p_type, p_align), ...]
    """
    endian = "<" if encoding == ELFDATA2LSB else ">"
    ident = b"\x7fELF" + bytes([elf_class, encoding, 1, 0]) + b"\x00" * 8
    assert len(ident) == 16

    if elf_class == ELFCLASS64:
        eh_size, ph_size = 64, 56
        eh = ident + struct.pack(
            endian + "HHIQQQIHHHHHH",
            2, 0x3E, 1,          # ET_EXEC / x86_64 / version
            0,                  # e_entry
            eh_size,            # e_phoff（紧接 ELF 头）
            0,                  # e_shoff
            0,                  # e_flags
            eh_size, ph_size, len(headers), 0, 0, 0,
        )
        phs = b"".join(
            struct.pack(endian + "IIQQQQQQ", p_type, 4, 0, 0, 0, 0, 0, p_align)
            for p_type, p_align in headers
        )
    else:
        eh_size, ph_size = 52, 32
        eh = ident + struct.pack(
            endian + "HHIIIIIHHHHHH",
            2, 3, 1,            # ET_EXEC / EM_386 / version
            0,                  # e_entry
            eh_size,            # e_phoff
            0,                  # e_shoff
            0,                  # e_flags
            eh_size, ph_size, len(headers), 0, 0, 0,
        )
        phs = b"".join(
            struct.pack(endian + "IIIIIIII", p_type, 0, 0, 0, 0, 0, 4, p_align)
            for p_type, p_align in headers
        )
    assert len(eh) == eh_size
    return eh + phs


class ElfParseTest(unittest.TestCase):
    def test_elf64_two_program_headers_4k_and_16k(self):
        """核心自测：ELF64 + 2 个 PT_LOAD（4 KB / 16 KB）解析正确。"""
        data = _build_elf(
            ELFCLASS64, ELFDATA2LSB,
            [(PT_LOAD, 0x1000), (PT_LOAD, 0x4000)],
        )
        self.assertEqual(
            [(PT_LOAD, 0x1000), (PT_LOAD, 0x4000)],
            parse_program_headers(data),
        )
        self.assertEqual([0x1000, 0x4000], load_alignments(data))
        self.assertEqual([0x1000], noncompliant_load_alignments(data))

    def test_elf64_all_16k_is_compliant(self):
        data = _build_elf(
            ELFCLASS64, ELFDATA2LSB,
            [(PT_LOAD, 0x4000), (PT_LOAD, 0x10000)],
        )
        self.assertEqual([], noncompliant_load_alignments(data))

    def test_non_load_segments_are_ignored(self):
        """PT_NOTE 的 4 KB 对齐不应被当作不合规（只看 LOAD 段）。"""
        data = _build_elf(
            ELFCLASS64, ELFDATA2LSB,
            [(PT_NOTE, 0x1000), (PT_LOAD, 0x4000)],
        )
        self.assertEqual([0x4000], load_alignments(data))
        self.assertEqual([], noncompliant_load_alignments(data))

    def test_elf32_little_endian(self):
        data = _build_elf(
            ELFCLASS32, ELFDATA2LSB,
            [(PT_LOAD, 0x1000), (PT_LOAD, 0x4000)],
        )
        self.assertEqual([0x1000, 0x4000], load_alignments(data))
        self.assertEqual([0x1000], noncompliant_load_alignments(data))

    def test_elf64_big_endian(self):
        data = _build_elf(
            ELFCLASS64, ELFDATA2MSB,
            [(PT_LOAD, 0x1000), (PT_LOAD, 0x4000)],
        )
        self.assertEqual([0x1000, 0x4000], load_alignments(data))

    def test_bad_magic_raises(self):
        with self.assertRaises(ValueError):
            parse_program_headers(b"not an elf" * 8)

    def test_allow_list_controls_exit_code(self):
        """整脚本：4 KB 的 .so 未豁免 exit 1，列入 --allow-list 后 exit 0。"""
        import tempfile

        so = _build_elf(
            ELFCLASS64, ELFDATA2LSB,
            [(PT_LOAD, 0x1000), (PT_LOAD, 0x1000)],
        )
        with tempfile.TemporaryDirectory() as tmp:
            lib_dir = Path(tmp) / "lib" / "arm64-v8a"
            lib_dir.mkdir(parents=True)
            (lib_dir / "libamap3dmap.so").write_bytes(so)
            self.assertEqual(1, main(["--dir", str(Path(tmp) / "lib")]))
            self.assertEqual(
                0,
                main(["--dir", str(Path(tmp) / "lib"), "--allow-list", "libamap3dmap.so"]),
            )


if __name__ == "__main__":
    unittest.main(verbosity=2)
