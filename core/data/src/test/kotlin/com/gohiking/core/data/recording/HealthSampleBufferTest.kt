package com.gohiking.core.data.recording

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记录期健康样本缓冲的单测（可穿戴健康设备落到「运动记录」；DEV §9.3 D-83 / WEARABLE §8.3）。
 *
 * 这层是**纯逻辑**（不依赖 Android）：落库白名单（只心率 / 血氧）、值可信度闸门、
 * 采样降采样（每 10 秒一条，**基准用手机时钟**）、时间轴回退（设备无时钟 ⇒ 用手机接收时间），
 * 以及落库形态（wire 值 + tripId + **数据来源两列**，PRD F-WEAR-25）。
 */
class HealthSampleBufferTest {

    private val buffer = HealthSampleBuffer()

    /** 固定基准时刻，避免依赖当前时间（纯逻辑可复现） */
    private val base = 1_758_240_723_000L

    @Test
    fun `值为null时不收`() {
        val ok = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = null,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertFalse(ok)
    }

    @Test
    fun `值为NaN时不收`() {
        val ok = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = Double.NaN,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertFalse(ok)
    }

    @Test
    fun `值为无穷时不收`() {
        val ok = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = Double.POSITIVE_INFINITY,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertFalse(ok)
    }

    @Test
    fun `未知能力不收`() {
        // UNKNOWN 没有可解释口径 ⇒ 被落库白名单挡下（与电量 / 设备信息同一道闸）
        val ok = buffer.offer(
            capability = HealthCapability.UNKNOWN,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertFalse(ok)
    }

    @Test
    fun `电量能力不落库`() {
        // 电量是**设备状态**（记录页实时显示即可，F-WEAR-09），不是行程数据 ⇒ 不进健康样本表
        val ok = buffer.offer(
            capability = HealthCapability.BATTERY,
            value = 68.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertFalse(ok)
    }

    @Test
    fun `设备信息能力不落库`() {
        val ok = buffer.offer(
            capability = HealthCapability.DEVICE_INFO,
            value = 1.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertFalse(ok)
    }

    @Test
    fun `心率与血氧都进缓冲`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.offer(
            capability = HealthCapability.SPO2,
            value = 97.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertEquals(2, buffer.size)
    }

    @Test
    fun `设备时钟回拨不影响降采样判定`() {
        // 第一条：设备时间轴与手机时钟一致
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        // 第二条：设备时钟回拨 5 分钟（measuredAtMs 变小），但手机时钟已过 10 秒
        // ⇒ 降采样按**手机时钟**判定 ⇒ 照样收（否则该能力会被一直丢弃，静默吞样本）
        val second = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base - 300_000L,
            receivedAtMs = base + 10_000L,
        )
        assertTrue(second)
    }

    @Test
    fun `设备时钟回拨时落库时间戳仍用设备时间轴`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base - 300_000L,
            receivedAtMs = base,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals(base - 300_000L, entity.timestamp)
    }

    @Test
    fun `间隔不足十秒的第二条被丢弃`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val second = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 9_999L,
            receivedAtMs = base + 9_999L,
        )
        assertFalse(second)
    }

    @Test
    fun `间隔满十秒的第二条被收`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val second = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 10_000L,
            receivedAtMs = base + 10_000L,
        )
        assertTrue(second)
    }

    @Test
    fun `不同能力各自独立降采样`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val spo2 = buffer.offer(
            capability = HealthCapability.SPO2,
            value = 97.0,
            measuredAtMs = base + 1_000L,
            receivedAtMs = base + 1_000L,
        )
        assertTrue(spo2)
    }

    @Test
    fun `设备无时钟时时间戳取手机接收时间`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = null,
            receivedAtMs = base + 500L,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals(base + 500L, entity.timestamp)
    }

    @Test
    fun `设备有时钟时时间戳取设备时间轴`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base + 500L,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals(base, entity.timestamp)
    }

    @Test
    fun `落库实体的能力是wire值`() {
        buffer.offer(
            capability = HealthCapability.SPO2,
            value = 97.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals("SPO2", entity.capability)
    }

    @Test
    fun `落库实体的行程id正确`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val entity = buffer.toEntities(tripId = "trip-xyz").single()
        assertEquals("trip-xyz", entity.tripId)
    }

    @Test
    fun `落库实体的数值与时间戳原样`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.5,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals(72.5, entity.value, 1e-9)
    }

    @Test
    fun `缓冲条数按各能力累加`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.offer(
            capability = HealthCapability.SPO2,
            value = 97.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertEquals(2, buffer.size)
    }

    @Test
    fun `清空后缓冲为空`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.clear()
        assertEquals(0, buffer.size)
    }

    @Test
    fun `清空后降采样基准也重置`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.clear()
        val again = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 1_000L,
            receivedAtMs = base + 1_000L,
        )
        assertTrue(again)
    }

    @Test
    fun `落库实体按时间戳升序`() {
        buffer.offer(
            capability = HealthCapability.SPO2,
            value = 97.0,
            measuredAtMs = base + 20_000L,
            receivedAtMs = base + 20_000L,
        )
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val timestamps = buffer.toEntities(tripId = "t1").map { it.timestamp }
        assertEquals(listOf(base, base + 20_000L), timestamps)
    }

    // —— 数据来源（PRD F-WEAR-25）——

    @Test
    fun `没给来源时落库实体来源为unknown且显示名为null`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals("unknown", entity.sourceId)
        assertNull(entity.sourceName)
    }

    @Test
    fun `来源标识与显示名随样本落库`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
            sourceName = "指环 3 Pro",
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals("WEARABLE|jring|ring-1|heart-rate", entity.sourceId)
        assertEquals("指环 3 Pro", entity.sourceName)
    }

    @Test
    fun `空白来源标识归一成unknown`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "  ",
            sourceName = "  ",
        )
        val entity = buffer.toEntities(tripId = "t1").single()
        assertEquals("unknown", entity.sourceId)
        assertNull(entity.sourceName)
    }

    @Test
    fun `不同来源各自独立降采样`() {
        // 手机的心率刚落了一条 ⇒ 戒指的心率**不能**被当成「间隔不足 10 秒」丢掉
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "PHONE_SENSOR|phone||heart-rate",
        )
        val ring = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 1_000L,
            receivedAtMs = base + 1_000L,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
        )
        assertTrue(ring)
        assertEquals(2, buffer.size)
    }

    @Test
    fun `同一来源的相邻样本仍按十秒降采样`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
        )
        val second = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 1_000L,
            receivedAtMs = base + 1_000L,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
        )
        assertFalse(second)
    }

    @Test
    fun `多来源样本各自保留自己的来源`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
            sourceId = "PHONE_SENSOR|phone||heart-rate",
            sourceName = "本机心率",
        )
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 20_000L,
            receivedAtMs = base + 20_000L,
            sourceId = "WEARABLE|jring|ring-1|heart-rate",
            sourceName = "指环 3 Pro",
        )
        val entities = buffer.toEntities(tripId = "t1")
        assertEquals(2, entities.size)
        assertEquals(
            listOf("PHONE_SENSOR|phone||heart-rate", "WEARABLE|jring|ring-1|heart-rate"),
            entities.map { it.sourceId },
        )
        assertEquals(listOf("本机心率", "指环 3 Pro"), entities.map { it.sourceName })
    }
}
