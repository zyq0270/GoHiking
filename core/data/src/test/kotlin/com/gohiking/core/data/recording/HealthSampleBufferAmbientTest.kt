package com.gohiking.core.data.recording

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 健康样本缓冲的**常态采集**与**落库白名单**的单测。
 *
 * - `tripId = null` ⇒ **常态采集样本**（不挂行程；PRD `F-WEAR-35`）；
 * - 白名单是「健康指标」（心率 / 血氧 / 体温 / 压力 / 步数），
 *   但**设备状态**（电量 / 设备信息）与未知能力仍然不落库（F-WEAR-09）；
 * - ⚠ **睡眠也不落库**（它走独立通道 `sleep_night` / `sleep_segment`）。
 * - ⚠ 审查修复：STD-6-01 / SPC-6-01 —— 落库的每一行都是**窗口行**（窗口五列齐全）。
 */
class HealthSampleBufferAmbientTest {

    private val buffer = HealthSampleBuffer()
    private val base = 1_758_240_723_000L

    @Test
    fun `常态样本的行程id为null`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
        )
        val entity = buffer.toEntities(tripId = null).single()
        assertNull(entity.tripId)
    }

    @Test
    fun `行程样本的行程id照旧`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals("t1", entity.tripId)
    }

    @Test
    fun `体温压力步数都进缓冲`() {
        listOf(
            HealthCapability.TEMPERATURE to 36.5,
            HealthCapability.STRESS to 42.0,
            HealthCapability.STEPS to 1_200.0,
        ).forEach { (capability, value) ->
            assertTrue(
                "$capability 应当进缓冲",
                buffer.offer(
                    capability = capability,
                    value = value,
                    measuredAtMs = base,
                    receivedAtMs = base,
                ),
            )
        }
        assertEquals(3, buffer.size)
    }

    @Test
    fun `睡眠不进缓冲因为它走独立通道`() {
        // ⚠⚠ 睡眠走 `sleep_night` / `sleep_segment` 两表（+ `SleepRepository`）⇒
        //   ⇒ `health_sample`（能力 + 窗口 + 标量值）**装不下「一夜多段」**
        //   ⇒ ⇒ 睡眠样本**一律不落这张表**（红线：别让它悄悄流回老通道）。
        assertFalse(
            buffer.offer(
                capability = HealthCapability.SLEEP,
                value = 420.0,
                measuredAtMs = base,
                receivedAtMs = base,
            ),
        )
        assertEquals(0, buffer.size)
        assertTrue(buffer.toEntities(tripId = "t1").isEmpty())
    }

    @Test
    fun `步数样本带来源落库`() {
        buffer.offer(
            capability = HealthCapability.STEPS,
            value = 1_200.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "WEARABLE|jring|ring-1|steps",
            sourceName = "指环 3 Pro",
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals("STEPS", entity.capability)
        assertEquals("WEARABLE|jring|ring-1|steps", entity.sourceId)
        assertEquals("指环 3 Pro", entity.sourceName)
        // ⚠ 审查修复：STD-6-01 —— 常态行也是**窗口行**（窗口起止齐全）
        assertNotNull(entity.windowStartMs)
        assertNotNull(entity.windowEndMs)
    }

    @Test
    fun `设备状态仍然不落库`() {
        assertFalse(
            buffer.offer(
                capability = HealthCapability.BATTERY,
                value = 68.0,
                measuredAtMs = base,
                receivedAtMs = base,
            ),
        )
        assertFalse(
            buffer.offer(
                capability = HealthCapability.DEVICE_INFO,
                value = 1.0,
                measuredAtMs = base,
                receivedAtMs = base,
            ),
        )
        assertFalse(
            buffer.offer(
                capability = HealthCapability.UNKNOWN,
                value = 1.0,
                measuredAtMs = base,
                receivedAtMs = base,
            ),
        )
        assertEquals(0, buffer.size)
    }
}
