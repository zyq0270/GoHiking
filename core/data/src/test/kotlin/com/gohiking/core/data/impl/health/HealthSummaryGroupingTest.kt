package com.gohiking.core.data.impl.health

import com.gohiking.core.database.entity.HealthSourceSummaryRow
import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **按来源分组**的摘要（PRD `F-WEAR-25`）的单测。
 *
 * ⚠ 核心断言：**两个来源的心率 ⇒ 两组，avg 各自独立（绝不混算）** ——
 * 混出来的「平均心率」用户从没测过 ⇒ 是伪数据。
 */
class HealthSummaryGroupingTest {

    private fun row(
        capability: String,
        sourceId: String,
        sourceName: String?,
        avg: Double?,
        max: Double?,
        min: Double?,
        cnt: Int,
        lastAtMs: Long?,
    ) = HealthSourceSummaryRow(
        capability = capability,
        sourceId = sourceId,
        sourceName = sourceName,
        avg = avg,
        max = max,
        min = min,
        cnt = cnt,
        lastAtMs = lastAtMs,
    )

    @Test
    fun `两个来源的心率分成两组且统计各自独立`() {
        val grouped = listOf(
            row("HEART_RATE", "PHONE_SENSOR|phone||heart-rate", "本机心率", 60.0, 60.0, 60.0, 1, 2_000),
            row("HEART_RATE", "WEARABLE|jring|ring-1|heart-rate", "指环 3 Pro", 80.0, 82.0, 78.0, 2, 3_000),
        ).toHealthSummaryBySource()

        assertEquals(1, grouped.size)
        val hr = grouped.single()
        assertEquals(HealthCapability.HEART_RATE, hr.capability)
        assertEquals(2, hr.sources.size)

        // 按 sourceId 排序 ⇒ 手机源在前
        val phone = hr.sources[0]
        assertEquals("PHONE_SENSOR|phone||heart-rate", phone.sourceId)
        assertEquals(60.0, requireNotNull(phone.average), 1e-9)
        assertEquals(1, phone.count)

        val device = hr.sources[1]
        assertEquals("WEARABLE|jring|ring-1|heart-rate", device.sourceId)
        assertEquals("指环 3 Pro", device.sourceName)
        assertEquals(80.0, requireNotNull(device.average), 1e-9)
        assertEquals(82.0, requireNotNull(device.max), 1e-9)
        assertEquals(78.0, requireNotNull(device.min), 1e-9)
        assertEquals(2, device.count)
        assertEquals(3_000L, requireNotNull(device.lastAtMs))
    }

    @Test
    fun `不同数据类各一组`() {
        val grouped = listOf(
            row("HEART_RATE", "WEARABLE|jring|ring-1|heart-rate", "指环 3 Pro", 80.0, 80.0, 80.0, 1, 1_000),
            row("SPO2", "WEARABLE|jring|ring-1|spo2", "指环 3 Pro", 97.0, 97.0, 97.0, 1, 1_000),
        ).toHealthSummaryBySource()

        assertEquals(2, grouped.size)
        assertEquals(HealthCapability.HEART_RATE, grouped[0].capability)
        assertEquals(HealthCapability.SPO2, grouped[1].capability)
        grouped.forEach { assertEquals(1, it.sources.size) }
    }

    @Test
    fun `空行列表返回空分组`() {
        assertEquals(0, emptyList<HealthSourceSummaryRow>().toHealthSummaryBySource().size)
    }

    @Test
    fun `没有可用样本时统计为空而不是零`() {
        val grouped = listOf(
            row("HEART_RATE", "WEARABLE|jring|ring-1|heart-rate", null, null, null, null, 0, null),
        ).toHealthSummaryBySource()
        val stat = grouped.single().sources.single()
        assertNull(stat.average)
        assertNull(stat.max)
        assertNull(stat.min)
        assertNull(stat.sourceName)
        assertEquals(0, stat.count)
    }
}
