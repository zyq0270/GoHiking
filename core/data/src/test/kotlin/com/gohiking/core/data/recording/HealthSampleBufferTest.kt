package com.gohiking.core.data.recording

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记录期健康样本缓冲的单测（可穿戴健康设备落到「运动记录」；DEV §9.3 D-83 / WEARABLE §8.3）。
 *
 * 这层是**纯逻辑**（不依赖 Android）：落库白名单（只心率 / 血氧 / 体温 / 压力 / 步数）、
 * 值可信度闸门、**按窗口聚合**（PRD `F-WEAR-42` ②：缓冲的职责是「按窗口聚合」，
 * 不再是「每 10 秒留一条」）、窗口对齐（墙钟 `floor(时刻 / 窗口) × 窗口`），
 * 以及落库形态（wire 值 + tripId + **数据来源两列** + **窗口五列**）。
 *
 * ⚠ 审查修复：STD-6-01 / SPC-6-01 —— 「每行 = 一个窗口的聚合结果」
 *   ⇒ **窗口五列必须齐全**，且**原始行（窗口列为 NULL）不再产出**。
 */
class HealthSampleBufferTest {

    private val buffer = HealthSampleBuffer()

    /** 固定基准时刻，避免依赖当前时间（纯逻辑可复现） */
    private val base = 1_758_240_723_000L

    /** ⚠ **运动套**的缺省窗口 = **1 分钟**（PRD F-WEAR-41 ①）⇒ base 落在这一窗口里。 */
    private val windowStart = 1_758_240_720_000L

    /** 窗口终点（= 起点 + 1 分钟）。 */
    private val windowEnd = windowStart + 60_000L

    // —— 值 / 能力闸门 ——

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

    // —— 按窗口聚合（PRD F-WEAR-42 ②）——

    @Test
    fun `同一窗口的多条样本聚合成一行`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 10_000L,
            receivedAtMs = base + 10_000L,
        )
        // ⚠ **一行**（一个窗口 ⇒ 一行），不是两行（样本数）
        val rows = buffer.toEntities(tripId = "t1")
        assertEquals(1, rows.size)
        val row = rows.single()
        // ⚠ 率值类取**均值**
        assertEquals(73.0, row.value, 1e-9)
        assertEquals(2, row.sampleCount)
        assertEquals(72.0, requireNotNull(row.minValue), 1e-9)
        assertEquals(74.0, requireNotNull(row.maxValue), 1e-9)
    }

    @Test
    fun `窗口五列齐全且时间戳等于窗口起点`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val row = buffer.toEntities(tripId = "t1").single()
        // ⚠⚠ **窗口起止必填**（这就是「只存聚合行」的形状）
        assertNotNull("windowStartMs 不能为空", row.windowStartMs)
        assertNotNull("windowEndMs 不能为空", row.windowEndMs)
        assertNotNull("sampleCount 不能为空", row.sampleCount)
        assertEquals(windowStart, row.windowStartMs)
        assertEquals(windowEnd, row.windowEndMs)
        // ⚠ **时间戳 = 窗口起点**（窗口内的值代表整段 ⇒ 与常态链同一口径）
        assertEquals(windowStart, row.timestamp)
    }

    @Test
    fun `跨窗口产出两行且不混算`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 90.0,
            measuredAtMs = base + 60_000L,
            receivedAtMs = base + 60_000L,
        )
        val rows = buffer.toEntities(tripId = "t1")
        assertEquals(2, rows.size)
        assertEquals(windowStart, rows[0].windowStartMs)
        assertEquals(windowEnd, rows[1].windowStartMs)
        // ⚠ **跨窗不混**：每行只含自己窗口的样本
        assertEquals(72.0, rows[0].value, 1e-9)
        assertEquals(90.0, rows[1].value, 1e-9)
        assertEquals(1, rows[0].sampleCount)
        assertEquals(1, rows[1].sampleCount)
    }

    @Test
    fun `可累加量按增量之和落库`() {
        // ⚠ 步数是**可累加量**（源报累计值）⇒ 窗口值 = **增量之和**，不是累计值本身
        buffer.offer(
            capability = HealthCapability.STEPS,
            value = 100.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.offer(
            capability = HealthCapability.STEPS,
            value = 130.0,
            measuredAtMs = base + 10_000L,
            receivedAtMs = base + 10_000L,
        )
        val row = buffer.toEntities(tripId = "t1").single()
        assertEquals(30.0, row.value, 1e-9)
        // ⚠ 累计量的「最高 / 最低」没有解释力 ⇒ 不给（**不是**缺测）
        assertNull(row.minValue)
        assertNull(row.maxValue)
    }

    @Test
    fun `可累加量的基线跨窗口延续`() {
        // ⚠ 基线必须**跨窗口延续**（否则每窗口只有一条样本 ⇒ 增量恒为 0 ⇒ 步数永远是 0）
        buffer.offer(
            capability = HealthCapability.STEPS,
            value = 100.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.offer(
            capability = HealthCapability.STEPS,
            value = 130.0,
            measuredAtMs = base + 60_000L,
            receivedAtMs = base + 60_000L,
        )
        val rows = buffer.toEntities(tripId = "t1")
        assertEquals(2, rows.size)
        // ⚠ 第二个窗口的增量 = 130 − 100（基线来自上一个窗口的最后一个值）
        assertEquals(30.0, rows[1].value, 1e-9)
    }

    @Test
    fun `迟到样本被丢弃且计数可见`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        assertEquals(0, buffer.droppedLateSamples)

        // ⚠ 回到更早的窗口（例如设备时钟回拨）⇒ 迟到 ⇒ 丢弃（不混进当前窗口）
        val late = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 60.0,
            measuredAtMs = base - 300_000L,
            receivedAtMs = base - 300_000L,
        )
        assertFalse("迟到样本不算收了", late)
        // ⚠ **计数必须可见**（静默丢 = 数据看起来完整、其实是假的）
        assertEquals(1, buffer.droppedLateSamples)
        // ⚠ 迟到样本**不产出行**
        assertEquals(1, buffer.toEntities(tripId = "t1").size)
    }

    // —— 时间轴 ——

    @Test
    fun `设备无时钟时按手机接收时间对齐窗口`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = null,
            receivedAtMs = base + 500L,
        )
        val row = buffer.toEntities(tripId = "t1").single()
        assertEquals(windowStart, row.timestamp)
    }

    @Test
    fun `设备有时钟时按设备时间轴对齐窗口`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base + 500L,
        )
        val row = buffer.toEntities(tripId = "t1").single()
        assertEquals(windowStart, row.timestamp)
    }

    // —— 落库形态 ——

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
    fun `落库实体的数值是窗口聚合值`() {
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
    fun `清空后窗口状态与基线都重置`() {
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        buffer.clear()
        // ⚠ 清空后再收一条**同窗口**的样本 ⇒ 它是**新窗口的第一条**（不是迟到样本）
        val again = buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 74.0,
            measuredAtMs = base + 1_000L,
            receivedAtMs = base + 1_000L,
        )
        assertTrue(again)
        assertEquals(1, buffer.size)
        assertEquals(0, buffer.droppedLateSamples)
    }

    @Test
    fun `落库实体按时间戳升序`() {
        buffer.offer(
            capability = HealthCapability.SPO2,
            value = 97.0,
            measuredAtMs = base + 120_000L,
            receivedAtMs = base + 120_000L,
        )
        buffer.offer(
            capability = HealthCapability.HEART_RATE,
            value = 72.0,
            measuredAtMs = base,
            receivedAtMs = base,
        )
        val timestamps = buffer.toEntities(tripId = "t1").map { it.timestamp }
        assertEquals(listOf(windowStart, windowStart + 120_000L), timestamps)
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
    fun `不同来源各自独立成行不混算`() {
        // 手机的心率与戒指的心率是**两个源** ⇒ 各自成行（**绝不跨源平均**）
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
        val rows = buffer.toEntities(tripId = "t1")
        assertEquals(2, rows.size)
        assertEquals(72.0, rows[0].value, 1e-9)
        assertEquals(74.0, rows[1].value, 1e-9)
    }

    @Test
    fun `同一来源同一窗口的多条样本仍只落一行`() {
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
        assertTrue(second)
        // ⚠ 同一窗口 ⇒ **一行**（不是两行）
        assertEquals(1, buffer.toEntities(tripId = "t1").size)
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
