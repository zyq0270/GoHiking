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
    python tools/check_test_baseline.py            # 默认下限 80
    python tools/check_test_baseline.py --min 120  # 自定义下限

统计口径：扫描 <仓库根>/**/src/test/**/*.kt，逐行匹配行首的 @Test 注解
（不含注释里的示例）。只统计 JVM 单测，不含 androidTest 插桩用例（那些需要真机，
CI 默认不跑，见 .github/workflows/build.yml 的 instrumentation job）。
"""

import argparse
import re
import sys
from pathlib import Path

MIN_TESTS_DEFAULT = 80
TEST_ANNOTATION = re.compile(r"^@Test\b")

ROOT = Path(__file__).resolve().parent.parent


def count_tests():
    """返回 (per_file_counts, total)。per_file_counts 按相对路径排序。"""
    per_file = []
    total = 0
    for path in sorted(ROOT.glob("**/src/test/**/*.kt")):
        count = 0
        for line in path.read_text(encoding="utf-8").splitlines():
            if TEST_ANNOTATION.match(line.strip()):
                count += 1
        if count:
            per_file.append((str(path.relative_to(ROOT)).replace("\\", "/"), count))
            total += count
    return per_file, total


def main(argv=None):
    parser = argparse.ArgumentParser(description="统计 JVM 单测用例数并按下限门禁")
    parser.add_argument("--min", type=int, default=MIN_TESTS_DEFAULT,
                        help="用例数下限（默认 %d）" % MIN_TESTS_DEFAULT)
    args = parser.parse_args(argv)

    per_file, total = count_tests()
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
