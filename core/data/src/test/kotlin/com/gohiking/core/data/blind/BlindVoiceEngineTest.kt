package com.gohiking.core.data.blind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盲步语音播报决策单测（盲步设计文档 §8.1）。
 *
 * 引擎是纯逻辑（不碰 Android API），播报由 UI 层消费事件完成。
 */
class BlindVoiceEngineTest {

    private val engine = BlindVoiceEngine(BlindVoiceSettings(enabled = true))

    private fun sample(remaining: Double, relDeg: Double? = null, ts: Long = 0L) =
        BlindSample(remainingDistanceM = remaining, relativeBearingDeg = relDeg, timestampMs = ts)

    @Test
    fun 节点只播一次_200m() {
        var marks = BlindSpokenMarks()
        val first = engine.onSample(sample(180.0, ts = 1_000L), marks)
        marks = first.marks
        assertTrue(first.events.any { it is BlindVoice.Remaining && it.meters == 200 })

        // 连续采样一直 < 200 m → 不再产出 200 m 事件
        val second = engine.onSample(sample(150.0, ts = 2_000L), marks)
        assertTrue(second.events.none { it is BlindVoice.Remaining && it.meters == 200 })
    }

    @Test
    fun 节点只播一次_50m() {
        var marks = BlindSpokenMarks()
        marks = engine.onSample(sample(180.0, ts = 1_000L), marks).marks
        marks = engine.onSample(sample(40.0, ts = 2_000L), marks).marks
        val third = engine.onSample(sample(30.0, ts = 3_000L), marks)
        assertTrue(third.events.none { it is BlindVoice.Remaining && it.meters == 50 })
    }

    @Test
    fun 关闭语音不产出事件() {
        val off = BlindVoiceEngine(BlindVoiceSettings(enabled = false))
        val r = off.onSample(sample(100.0, relDeg = 10.0, ts = 1_000L), BlindSpokenMarks())
        assertTrue(r.events.isEmpty())
    }

    @Test
    fun 到达事件只产一次() {
        val first = engine.onArrived("老鹰崖", BlindSpokenMarks())
        assertEquals(1, first.events.size)
        assertTrue(first.events.first() is BlindVoice.Arrived)
        val second = engine.onArrived("老鹰崖", first.marks)
        assertTrue(second.events.isEmpty())
    }

    @Test
    fun 方向节流_30秒内只播一次() {
        var marks = BlindSpokenMarks()
        val first = engine.onSample(sample(500.0, relDeg = 10.0, ts = 1_000L), marks)
        marks = first.marks
        assertEquals(1, first.events.count { it is BlindVoice.Direction })

        // 10 秒后角度变化 60° → 节流窗口未过 → 不播
        val second = engine.onSample(sample(490.0, relDeg = 70.0, ts = 11_000L), marks)
        assertTrue(second.events.none { it is BlindVoice.Direction })

        // 40 秒后角度变化 60° → 过了节流窗口且角度超阈值 → 播
        val third = engine.onSample(sample(480.0, relDeg = 70.0, ts = 41_000L), second.marks)
        assertEquals(1, third.events.count { it is BlindVoice.Direction })
    }

    @Test
    fun 方向_太近不播() {
        // 剩余距离 ≤ 100 m → 不播方向（太近了不用播方向）
        val r = engine.onSample(sample(80.0, relDeg = 10.0, ts = 1_000L), BlindSpokenMarks())
        assertTrue(r.events.none { it is BlindVoice.Direction })
    }

    @Test
    fun 方向_角度变化不超阈值不播() {
        var marks = BlindSpokenMarks()
        marks = engine.onSample(sample(500.0, relDeg = 10.0, ts = 1_000L), marks).marks
        // 40 秒后只变了 20°（< 45° 阈值）→ 不播
        val r = engine.onSample(sample(500.0, relDeg = 30.0, ts = 41_000L), marks)
        assertTrue(r.events.none { it is BlindVoice.Direction })
    }
}
