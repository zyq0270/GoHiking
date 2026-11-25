#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""JVM 单元测试基线门禁（DEV-DESIGN §8.7 覆盖率目标的「可落地代理」）。

取舍说明（v0.7.0）：DEV §8.7 写过 Kover 覆盖率目标，但本仓库零落地。直接接入
Kover 0.9.1 需要在根 build.gradle.kts 的 subprojects {} 里对所有模块 apply 插件，
而本仓库锁定 Kotlin 2.1.0 + AGP 8.7.3 + KSP1(ksp.useKSP2=false)，插件兼容性无法在
提交前本地验证；插件解析 / 配置期一旦失败，会连带 assembleRelease 与 testDebugUnitTest
一起挂（CI 里的 `|| true` 只能兜住任务执行失败，兜不住配置期错误）。为不把构建搞坏，
本轮改用纯标准库的用例数基线门禁：统计所有 src/test 下的 @Test 用例数并设下限，
低于下限即 exit 1，CI 的 test job 跑它。这是**用例规模**基线，不是行覆盖率报告，
不冒充已实现 Kover。

用法：
    python tools/check_test_baseline.py              # 默认下限 2457
    python tools/check_test_baseline.py --min 2500    # 自定义下限

统计口径：扫描 <仓库根>/**/src/test/**/*.kt，逐行匹配行首的 @Test 注解
（支持 org.junit.Test 全限定写法；先剔除 Kotlin 注释与字符串，避免把示例算成用例）。
只统计 JVM 单测，不含 androidTest 插桩用例（那些需要真机，
CI 默认不跑，见 .github/workflows/build.yml 的 instrumentation job）。
"""

import argparse
import re
import sys
from pathlib import Path

MIN_TESTS_DEFAULT = 2457
TEST_ANNOTATION = re.compile(r"^@(?:[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*\.)?Test\b")

ROOT = Path(__file__).resolve().parent.parent


def force_utf8_console() -> None:
    """让 Windows 控制台与 CI 使用同一输出编码，避免中文/emoji 编码失败。"""
    for stream in (sys.stdout, sys.stderr):
        if not hasattr(stream, "reconfigure"):
            continue
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (ValueError, OSError):
            pass


def kotlin_code_only(source: str) -> str:
    """保留代码位置并抹掉注释/字符串内容；Kotlin 块注释支持嵌套。"""
    out = []
    i = 0
    state = "code"
    block_depth = 0
    while i < len(source):
        ch = source[i]
        nxt = source[i + 1] if i + 1 < len(source) else ""
        if state == "line_comment":
            if ch == "\n":
                out.append(ch)
                state = "code"
            else:
                out.append(" ")
        elif state == "block_comment":
            if ch == "/" and nxt == "*":
                out.extend((" ", " "))
                block_depth += 1
                i += 1
            elif ch == "*" and nxt == "/":
                out.extend((" ", " "))
                block_depth -= 1
                i += 1
                if block_depth == 0:
                    state = "code"
            else:
                out.append("\n" if ch == "\n" else " ")
        elif state in ("string", "char"):
            if ch == "\\" and i + 1 < len(source):
                out.append(" ")
                out.append("\n" if source[i + 1] == "\n" else " ")
                i += 1
            elif (state == "string" and ch == '"') or (state == "char" and ch == "'"):
                out.append(" ")
                state = "code"
            else:
                out.append("\n" if ch == "\n" else " ")
        elif state == "triple_string":
            if source.startswith('"""', i):
                out.extend((" ", " ", " "))
                i += 2
                state = "code"
            else:
                out.append("\n" if ch == "\n" else " ")
        elif ch == "/" and nxt == "/":
            out.extend((" ", " "))
            i += 1
            state = "line_comment"
        elif ch == "/" and nxt == "*":
            out.extend((" ", " "))
            i += 1
            block_depth = 1
            state = "block_comment"
        elif source.startswith('"""', i):
            out.extend((" ", " ", " "))
            i += 2
            state = "triple_string"
        elif ch == '"':
            out.append(" ")
            state = "string"
        elif ch == "'":
            out.append(" ")
            state = "char"
        else:
            out.append(ch)
        i += 1
    return "".join(out)


def count_test_annotations(source: str) -> int:
    return sum(bool(TEST_ANNOTATION.match(line.strip()))
               for line in kotlin_code_only(source).splitlines())


def count_tests(root=None):
    """返回 (per_file_counts, total)。per_file_counts 按相对路径排序。"""
    root = Path(root) if root is not None else ROOT
    per_file = []
    total = 0
    for path in sorted(root.glob("**/src/test/**/*.kt")):
        count = count_test_annotations(path.read_text(encoding="utf-8-sig"))
        if count:
            per_file.append((str(path.relative_to(root)).replace("\\", "/"), count))
            total += count
    return per_file, total


def nonnegative_int(value):
    number = int(value)
    if number < 0:
        raise argparse.ArgumentTypeError("用例数下限不能为负数")
    return number


def main(argv=None):
    parser = argparse.ArgumentParser(description="统计 JVM 单测用例数并按下限门禁")
    parser.add_argument("--min", type=nonnegative_int, default=MIN_TESTS_DEFAULT,
                        help="用例数下限（默认 %d）" % MIN_TESTS_DEFAULT)
    args = parser.parse_args(argv)
    force_utf8_console()

    try:
        per_file, total = count_tests()
    except (OSError, UnicodeError) as exc:
        print("[ERROR] 读取测试源码失败: %s" % exc, file=sys.stderr)
        return 2
    for rel, count in per_file:
        print("  %4d  %s" % (count, rel))
    print("JVM 单测用例总数: %d（文件 %d 个，下限 %d）" % (total, len(per_file), args.min))

    if total == 0:
        print("[ERROR] 未统计到任何 @Test 用例，请确认 src/test 目录结构", file=sys.stderr)
        return 1
    if total < args.min:
        print("[FAIL] 用例数 %d < 下限 %d" % (total, args.min), file=sys.stderr)
        return 1
    print("[OK] 用例数 %d >= 下限 %d" % (total, args.min))
    return 0


if __name__ == "__main__":
    sys.exit(main())
