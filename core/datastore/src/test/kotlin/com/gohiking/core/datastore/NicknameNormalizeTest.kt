package com.gohiking.core.datastore

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 昵称规范化（F-PROF-01 / P-21）。
 *
 * 2026-11-11 真机反馈「保存昵称后没真正保存」——排查发现仓储写入路径本身是对的，
 * 真正断掉的是 **ViewModel 的 state 刷新**（见 `ProfileViewModel` N-20）。
 * 但「限长 24 字符 + 去空白」这条契约必须有单测锁住：它是**静默截断**，
 * 写错了用户只会看到昵称莫名少几个字。
 */
class NicknameNormalizeTest {

    @Test
    fun trimsSurroundingWhitespace() {
        assertEquals("山人", normalizeNickname("  山人  "))
        assertEquals("山人", normalizeNickname("\n山人\t"))
    }

    @Test
    fun blankStaysBlank() {
        assertEquals("", normalizeNickname(""))
        assertEquals("", normalizeNickname("   "))
    }

    @Test
    fun truncatesToMaxLength() {
        val long = "a".repeat(MAX_NICKNAME_LENGTH + 10)
        val out = normalizeNickname(long)
        assertEquals(MAX_NICKNAME_LENGTH, out.length)
    }

    @Test
    fun trimHappensBeforeTruncate() {
        // 首尾空白不占长度额度：10 个有效字符 + 前后空格，仍应完整保留 10 个字符
        val out = normalizeNickname("  " + "b".repeat(10) + "  ")
        assertEquals("b".repeat(10), out)
    }

    @Test
    fun keepsExactMaxLength() {
        val exact = "c".repeat(MAX_NICKNAME_LENGTH)
        assertEquals(exact, normalizeNickname(exact))
    }
}
