package com.gohiking.core.common.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `GhDiagnostics` 纯逻辑层（[DiagFormat]）的 JVM 单测。
 *
 * 只依赖 JDK + Kotlin stdlib，不触碰任何 `android.*` 类，
 * 因此可在本地 JVM 单测里直接跑（无需 Robolectric / android.jar mock）。
 * 覆盖：单行净化与截断、轮转边界、崩溃头格式与注入防护、按时间删最旧、文件命名、容量常量。
 */
class GhDiagnosticsPureTest {

    @Test
    fun `sanitizeLine - 换行回车制表与控制字符压成单行空格`() {
        assertEquals("a b c d", DiagFormat.sanitizeLine("a\nb\tc\rd"))
        assertEquals("hello world", DiagFormat.sanitizeLine("hello\u0000world"))
        assertEquals("hi", DiagFormat.sanitizeLine("  hi  "))
        assertFalse(DiagFormat.sanitizeLine("x\ny").contains("\n"))
    }

    @Test
    fun `sanitizeLine - 超长文本按上限截断，空串安全`() {
        val out = DiagFormat.sanitizeLine("x".repeat(1000))
        assertEquals(DiagFormat.MAX_LINE_CHARS, out.length)
        assertEquals("x".repeat(DiagFormat.MAX_LINE_CHARS), out)
        assertEquals("", DiagFormat.sanitizeLine(""))
    }

    @Test
    fun `shouldRotate - 未达上限不轮转，达到或超过上限与非法上限都轮转`() {
        assertFalse(DiagFormat.shouldRotate(List(19) { File("f$it.txt") }))
        assertTrue(DiagFormat.shouldRotate(List(20) { File("f$it.txt") }))
        assertTrue(DiagFormat.shouldRotate(List(25) { File("f$it.txt") }))
        assertTrue(DiagFormat.shouldRotate(emptyList(), 0)) // 防御：limit <= 0
        assertTrue(DiagFormat.shouldRotate(listOf(File("a.txt")), 1))
    }

    @Test
    fun `formatCrashHeader - 含时间线程包名版本且每行一个固定标签字段`() {
        val h = DiagFormat.formatCrashHeader(
            threadName = "main",
            versionName = "0.7.0 (70)",
            timeText = "2026-11-14 09:00:00.000",
            packageName = "com.gohiking.app",
        )
        assertTrue(h.startsWith("==== GoHiking crash report ====\n"))
        assertTrue(h.contains("time    : 2026-11-14 09:00:00.000\n"))
        assertTrue(h.contains("thread  : main\n"))
        assertTrue(h.contains("package : com.gohiking.app\n"))
        assertTrue(h.contains("version : 0.7.0 (70)\n"))
        assertTrue(h.endsWith("---- stacktrace ----\n"))
        assertEquals(6, h.trimEnd('\n').split("\n").size)
    }

    @Test
    fun `formatCrashHeader - 字段里的换行被净化，不会注入额外行`() {
        val h = DiagFormat.formatCrashHeader("main\nEVIL", "1.0", "t", "pkg")
        assertEquals(6, h.trimEnd('\n').split("\n").size)
        assertFalse(h.contains("\nEVIL")) // 注入的换行没有变成新行
        assertTrue(h.contains("main EVIL"))
    }

    @Test
    fun `pickOldestIndices - 未超限返回空，超限按时间删最旧并保留最新`() {
        assertEquals(emptyList<Int>(), DiagFormat.pickOldestIndices(listOf(10L, 20L), 3))
        assertEquals(listOf(1), DiagFormat.pickOldestIndices(listOf(30L, 10L, 20L), 3))
        assertEquals(listOf(4, 3, 2), DiagFormat.pickOldestIndices(listOf(5L, 4L, 3L, 2L, 1L), 3))
    }

    @Test
    fun `pickOldestIndices - 非正上限返回全部索引（防御）`() {
        assertEquals(listOf(0, 1), DiagFormat.pickOldestIndices(listOf(1L, 2L), 0))
        assertEquals(emptyList<Int>(), DiagFormat.pickOldestIndices(emptyList(), -1))
    }

    @Test
    fun `文件命名 - crash 带时间戳，log 带日期且过滤非法字符`() {
        assertEquals("crash-12345.txt", DiagFormat.crashFileName(12345L))
        assertEquals("log-2026-11-14.txt", DiagFormat.logFileName("2026-11-14"))
        assertEquals("log-20261114.txt", DiagFormat.logFileName("2026/11/14"))
    }

    @Test
    fun `容量常量 - 20 个文件与单文件 256KB`() {
        assertEquals(20, DiagFormat.MAX_FILES)
        assertEquals(256 * 1024, DiagFormat.MAX_FILE_BYTES)
    }
}
