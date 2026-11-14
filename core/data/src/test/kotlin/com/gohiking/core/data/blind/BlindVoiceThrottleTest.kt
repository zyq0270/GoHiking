package com.gohiking.core.data.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盲步语音「节流 / marks 推进护栏」纯逻辑单测（零 Android framework 依赖）。
 *
 * 补既有 BlindVoiceEngineTest 未覆盖的：minIntervalMs 真正生效、到达不受节流、
 * 关闭语音期间节点不消耗（重新打开后补播）、resolveSpokenMarks 推进规则。
 */
class BlindVoiceThrottleTest {

    private val engine = BlindVoiceEngine(BlindVoiceSettings(enabled = true))

    private fun sample(remainingM: Double, tsMs: Long) =
        BlindSample(remainingDistanceM = remainingM, relativeBearingDeg = null, timestampMs = tsMs)

    @Test
    fun minIntervalMs_生效_3秒内第二次采样不播报且基准不推进() {
        val r1 = engine.onSample(sample(190.0, 10_000L), BlindSpokenMarks())
        assertTrue(r1.events.any { it is BlindVoice.Remaining && it.meters == 200 })
        assertEquals(10_000L, r1.marks.lastSpokenAtMs)

        // 距上次播报 2s < 3s → 被节流，且 50m 节点不被消耗
        val r2 = engine.onSample(sample(45.0, 12_000L), r1.marks)
        assertTrue("距上次播报 2s 应被节流", r2.events.isEmpty())
        assertEquals("节流命中不应推进基准", r1.marks, r2.marks)
        assertFalse(r2.marks.spoken50m)

        // 距上次播报 3.5s（基准仍是 10_000）→ 补播 50m 节点
        val r3 = engine.onSample(sample(45.0, 13_500L), r2.marks)
        assertTrue("节流窗口过后应补播 50m 节点",
            r3.events.any { it is BlindVoice.Remaining && it.meters == 50 })
    }

    @Test
    fun 到达节点_不受_minIntervalMs_节流阻塞() {
        // 「刚播过」的 marks：lastSpokenAtMs 落在节流窗口内
        val justSpoken = BlindSpokenMarks(lastSpokenAtMs = 10_000L, spoken200m = true)
        // onArrived 走独立路径，不经 onSample 节流 → 仍必须播到达
        val arrived = engine.onArrived("山顶", justSpoken)
        assertTrue(arrived.events.any { it is BlindVoice.Arrived })
        assertTrue(arrived.marks.spokenArrived)
    }

    @Test
    fun 关闭语音_不消耗_marks_重新打开后仍能补播() {
        val current = BlindSpokenMarks()
        val result = engine.onSample(sample(190.0, 5_000L), current)
        assertTrue(result.events.isNotEmpty())

        val kept = resolveSpokenMarks(voiceOn = false, current = current, result = result)
        assertEquals("关闭语音期间必须保留旧 marks", current, kept)
        assertFalse("200m 节点未被消耗", kept.spoken200m)

        // 重新打开语音，用未消耗的基准仍能触发 200m 节点
        val replay = engine.onSample(sample(190.0, 9_000L), kept)
        assertTrue(replay.events.any { it is BlindVoice.Remaining && it.meters == 200 })
    }

    @Test
    fun 开启语音且真正播报时推进_marks() {
        val current = BlindSpokenMarks()
        val result = engine.onSample(sample(190.0, 5_000L), current)
        val next = resolveSpokenMarks(voiceOn = true, current = current, result = result)
        assertTrue(next.spoken200m)
        assertNotEquals(current, next)
    }

    @Test
    fun 开启语音但无事件时不推进_marks() {
        val current = BlindSpokenMarks()
        val noEvent = BlindVoiceResult(emptyList(), current.copy(spoken200m = true))
        val next = resolveSpokenMarks(voiceOn = true, current = current, result = noEvent)
        assertEquals("无播报不应推进基准", current, next)
    }
}
