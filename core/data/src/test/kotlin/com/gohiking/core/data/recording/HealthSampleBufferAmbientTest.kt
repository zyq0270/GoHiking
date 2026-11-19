package com.gohiking.core.data.recording

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 健康样本缓冲的**常态采集**与**落库白名单**的单测。
 *
 * - `tripId = null` ⇒ **常态采集样本**（不挂行程；PRD `F-WEAR-35`）；
 * - 白名单扩到「健康指标」（心率 / 血氧 / 体温 / 压力 / 睡眠 / 步数），
 *   但**设备状态**（电量 / 设备信息）与未知能力仍然不落库（F-WEAR-09）。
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
    fun `体温压力睡眠步数都进缓冲`() {
        listOf(
            HealthCapability.TEMPERATURE to 36.5,
            HealthCapability.STRESS to 42.0,
            HealthCapability.SLEEP to 420.0,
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
        assertEquals(4, buffer.size)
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
