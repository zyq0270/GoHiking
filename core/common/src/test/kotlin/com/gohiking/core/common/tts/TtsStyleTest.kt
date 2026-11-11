package com.gohiking.core.common.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音风格纯函数单测（F-SET-07 / DEV §9.3 D-46）。
 *
 * [TtsStyle] 与 [TtsStylePreset] 不依赖任何 Android API → 纯 JVM 可测。
 * 覆盖：区间夹取、预设语义、未知 id 降级（DEV §3.3 约定）。
 */
class TtsStyleTest {

    @Test
    fun `clamped - 越界值夹到平台可用区间`() {
        // 音调：低于 0.5 / 高于 2.0 都要夹住（框架侧是静默截断，显式夹住更可预期）
        assertEquals(0.5f, TtsStyle(pitch = 0.1f).clamped().pitch, 1e-6f)
        assertEquals(2.0f, TtsStyle(pitch = 5.0f).clamped().pitch, 1e-6f)
        // 语速：同上
        assertEquals(0.5f, TtsStyle(speechRate = -3.0f).clamped().speechRate, 1e-6f)
        assertEquals(2.0f, TtsStyle(speechRate = 9.9f).clamped().speechRate, 1e-6f)
    }

    @Test
    fun `clamped - 区间内的值原样保留`() {
        val style = TtsStyle(pitch = 1.15f, speechRate = 0.92f)
        val clamped = style.clamped()
        assertEquals(1.15f, clamped.pitch, 1e-6f)
        assertEquals(0.92f, clamped.speechRate, 1e-6f)
    }

    @Test
    fun `clamped - 默认值不被改动`() {
        val normal = TtsStyle()
        assertEquals(normal, normal.clamped())
        assertEquals(1.0f, normal.clamped().pitch, 1e-6f)
        assertEquals(1.0f, normal.clamped().speechRate, 1e-6f)
    }

    @Test
    fun `preset - NORMAL 不施加任何调整（沿用引擎默认）`() {
        // null = 不调音调语速 → 与提醒链路实际播报效果一致，作为对比基准
        assertNull(TtsStylePreset.NORMAL.style)
    }

    @Test
    fun `preset - CALM 更低沉更慢，BRIGHT 更尖亮更快`() {
        // JUnit 的 assertNotNull 返回 Unit，取值用 requireNotNull
        val calm = requireNotNull(TtsStylePreset.CALM.style)
        val bright = requireNotNull(TtsStylePreset.BRIGHT.style)
        assertTrue("沉稳应低于原始音调", calm.pitch < TtsStyle.PITCH_NORMAL)
        assertTrue("沉稳应慢于原始语速", calm.speechRate < TtsStyle.RATE_NORMAL)
        assertTrue("轻快应高于原始音调", bright.pitch > TtsStyle.PITCH_NORMAL)
        assertTrue("轻快应快于原始语速", bright.speechRate > TtsStyle.RATE_NORMAL)
    }

    @Test
    fun `preset - 所有预设的音调语速都在平台可用区间内`() {
        TtsStylePreset.entries.forEach { preset ->
            preset.style?.let { style ->
                val clamped = style.clamped()
                assertTrue(
                    "${preset.id} 音调越界: ${clamped.pitch}",
                    clamped.pitch in TtsStyle.PITCH_MIN..TtsStyle.PITCH_MAX,
                )
                assertTrue(
                    "${preset.id} 语速越界: ${clamped.speechRate}",
                    clamped.speechRate in TtsStyle.RATE_MIN..TtsStyle.RATE_MAX,
                )
                // 预设本身就该是合法值，不依赖夹取
                assertEquals("${preset.id} 预设越界", style, clamped)
            }
        }
    }

    @Test
    fun `fromId - 已知 id 解析，未知或空 id 降级为 NORMAL`() {
        assertEquals(TtsStylePreset.NORMAL, TtsStylePreset.fromId("normal"))
        assertEquals(TtsStylePreset.CALM, TtsStylePreset.fromId("calm"))
        assertEquals(TtsStylePreset.BRIGHT, TtsStylePreset.fromId("bright"))
        // 未知枚举值一律降级（DEV §3.3 约定：脏数据不许崩）
        assertEquals(TtsStylePreset.NORMAL, TtsStylePreset.fromId("does_not_exist"))
        assertEquals(TtsStylePreset.NORMAL, TtsStylePreset.fromId(null))
        assertEquals(TtsStylePreset.NORMAL, TtsStylePreset.fromId(""))
    }

    @Test
    fun `preset - id 唯一且稳定（持久化语义）`() {
        val ids = TtsStylePreset.entries.map { it.id }
        assertEquals("id 不得重复", ids.size, ids.toSet().size)
    }

    /**
     * 2026-11-11 真机反馈：「**选择哪个风格，播放出的风格都一样**」。
     *
     * 原值 CALM 0.88/0.92、BRIGHT 1.15/1.08 相对基准 1.0 只有 ±8~15% 的偏差，
     * 在「一句短文案」上人耳基本分辨不出 → 试听对比这个功能等于没有。
     * 故规定：音调与语速相对基准的偏差**至少 0.15**，且两档之间的差距也至少 0.15。
     */
    @Test
    fun `preset - 风格差异必须明显可辨（幅度下限，防止调回听不出来的值）`() {
        val minDelta = 0.15f
        val calm = requireNotNull(TtsStylePreset.CALM.style)
        val bright = requireNotNull(TtsStylePreset.BRIGHT.style)
        assertTrue(
            "沉稳音调相对 1.0 的偏差应 ≥ $minDelta（实际 ${1.0f - calm.pitch}）",
            1.0f - calm.pitch >= minDelta,
        )
        assertTrue(
            "沉稳语速相对 1.0 的偏差应 ≥ $minDelta（实际 ${1.0f - calm.speechRate}）",
            1.0f - calm.speechRate >= minDelta,
        )
        assertTrue(
            "轻快音调相对 1.0 的偏差应 ≥ $minDelta（实际 ${bright.pitch - 1.0f}）",
            bright.pitch - 1.0f >= minDelta,
        )
        assertTrue(
            "轻快语速相对 1.0 的偏差应 ≥ $minDelta（实际 ${bright.speechRate - 1.0f}）",
            bright.speechRate - 1.0f >= minDelta,
        )
        // 两档之间本身也要拉得开
        assertTrue(
            "沉稳与轻快的音调差距应 ≥ $minDelta（实际 ${bright.pitch - calm.pitch}）",
            bright.pitch - calm.pitch >= minDelta,
        )
        assertTrue(
            "沉稳与轻快的语速差距应 ≥ $minDelta（实际 ${bright.speechRate - calm.speechRate}）",
            bright.speechRate - calm.speechRate >= minDelta,
        )
    }
}
