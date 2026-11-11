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
}
