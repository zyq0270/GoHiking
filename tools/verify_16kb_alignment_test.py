#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_16kb_alignment.py 的纯逻辑自测（unittest，无需 Android SDK / 真实 .so）。

手工构造最小 ELF64 头 + 2 个 program header（4 KB 与 16 KB），验证解析正确；
另覆盖 ELF32、非 LOAD 段忽略、magic 校验与整脚本的 --allow-list 退出码。

运行：
    python tools/verify_16kb_alignment_test.py
    python -m unittest discover -s tools -p "verify_16kb_alignment_test.py"
"""

import contextlib
import io
import struct
import sys
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path
from unittest import mock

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
    iter_so_from_dir,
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
        so = _build_elf(
            ELFCLASS64, ELFDATA2LSB,
            [(PT_LOAD, 0x1000), (PT_LOAD, 0x1000)],
        )
        with tempfile.TemporaryDirectory() as tmp:
            lib_dir = Path(tmp) / "lib" / "arm64-v8a"
            lib_dir.mkdir(parents=True)
            (lib_dir / "libamap3dmap.so").write_bytes(so)
            root = Path(tmp) / "lib"
            self.assertEqual(1, _run_main(["--dir", str(root)]))
            self.assertEqual(
                0,
                _run_main(["--dir", str(root), "--allow-list", "libamap3dmap.so"]),
            )
            self.assertEqual(
                0,
                _run_main(["--dir", str(root), "--allow-list", "libAMap*"]),
            )

    def test_empty_directory_and_empty_apk_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(1, _run_main(["--dir", tmp]))
            apk = Path(tmp) / "empty.apk"
            with zipfile.ZipFile(apk, "w"):
                pass
            self.assertEqual(1, _run_main(["--apk", str(apk)]))

    def test_parse_error_blocks_instead_of_counting_compliant(self):
        with tempfile.TemporaryDirectory() as tmp:
            lib_dir = Path(tmp) / "lib" / "arm64-v8a"
            lib_dir.mkdir(parents=True)
            (lib_dir / "broken.so").write_bytes(b"not an ELF")
            code, stdout, _stderr = _run_main(
                ["--dir", str(Path(tmp) / "lib")], capture=True
            )
            self.assertEqual(1, code)
            self.assertIn("合规 0", stdout)

    def test_elf_without_load_segments_is_rejected(self):
        data = _build_elf(ELFCLASS64, ELFDATA2LSB, [(PT_NOTE, 0x4000)])
        with self.assertRaisesRegex(ValueError, "PT_LOAD"):
            load_alignments(data)

    def test_non_power_of_two_alignment_is_rejected(self):
        data = _build_elf(ELFCLASS64, ELFDATA2LSB, [(PT_LOAD, 0x3000)])
        with self.assertRaisesRegex(ValueError, "2 的幂"):
            parse_program_headers(data)

    def test_allow_list_rejects_empty_and_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertEqual(2, _run_main(["--dir", tmp, "--allow-list", ""]))
            self.assertEqual(2, _run_main(["--dir", tmp, "--allow-list", "../libfoo.so"]))

    def test_implicit_prefix_does_not_bypass_gate(self):
        so = _build_elf(ELFCLASS64, ELFDATA2LSB, [(PT_LOAD, 0x1000)])
        with tempfile.TemporaryDirectory() as tmp:
            lib_dir = Path(tmp) / "lib" / "arm64-v8a"
            lib_dir.mkdir(parents=True)
            (lib_dir / "libfoobar.so").write_bytes(so)
            self.assertEqual(1, _run_main(
                ["--dir", str(Path(tmp) / "lib"), "--allow-list", "libfoo"]
            ))

    def test_zip_rejects_traversal_and_duplicate_native_entries(self):
        so = _build_elf(ELFCLASS64, ELFDATA2LSB, [(PT_LOAD, 0x4000)])
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "unsafe.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("lib/arm64-v8a/../escape.so", so)
            self.assertEqual(2, _run_main(["--apk", str(apk)]))

            apk = Path(tmp) / "duplicate.apk"
            with warnings.catch_warnings():
                warnings.simplefilter("ignore", UserWarning)
                with zipfile.ZipFile(apk, "w") as archive:
                    archive.writestr("lib/arm64-v8a/libfoo.so", so)
                    archive.writestr("lib/arm64-v8a/libfoo.so", so)
            self.assertEqual(2, _run_main(["--apk", str(apk)]))

    def test_directory_walk_errors_are_not_silently_ignored(self):
        def broken_walk(_path, onerror):
            onerror(PermissionError("denied"))
            return []

        with mock.patch("verify_16kb_alignment.os.walk", side_effect=broken_walk):
            with self.assertRaises(PermissionError):
                list(iter_so_from_dir("unused"))

    def test_bad_zip_has_usage_exit_code(self):
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "bad.apk"
            apk.write_bytes(b"not a zip")
            self.assertEqual(2, _run_main(["--apk", str(apk)]))


def _run_main(argv, capture=False):
    stdout, stderr = io.StringIO(), io.StringIO()
    with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
        code = main(argv)
    return (code, stdout.getvalue(), stderr.getvalue()) if capture else code


if __name__ == "__main__":
    unittest.main(verbosity=2)
