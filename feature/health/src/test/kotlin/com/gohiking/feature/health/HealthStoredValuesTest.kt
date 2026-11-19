package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * **「设备没连上也要显示已存储的值」**（PRD `F-WEAR-44` ⑥；所有者裁定 2026-11-19）。
 *
 * ## 背景（真机实测）
 *
 * 健康页曾经有一道闸门：「**非 `READY` 就不给值**」⇒ 设备没连上时**今天这一页整页「无数据」**
 * ⇒ **库里明明有 554 行、页面却是空的** ⇒ 用户以为 App 坏了。
 *
 * ## 这条红线钉住三件事
 *
 * 1. **今天这一页照样给值**（已落库的读数与「设备连没连」无关）；
 * 2. ⚠⚠ **2026-11-19 补充裁定：健康页不再逐项写来源**（页级**图例**已经标识数据来源
 *    ⇒ 指标行后面不再出现「来源：xxx」）⇒ **值与单位一个字都没改**；
 * 3. **无值 ⇒ 不显示来源**（来源描述的是「这个数哪来的」⇒ 没有数就不该有来源）。
 */
class HealthStoredValuesTest {

    /** 今天的 00:00（本地时区）的毫秒。 */
    private val todayStart: Long = LocalDate.now()
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private fun sample(
        atMs: Long,
        value: Double,
        capability: HealthCapability = HealthCapability.HEART_RATE,
        sourceId: String = "WEARABLE|huawei-watch|w1|heart-rate",
        sourceName: String? = "HUAWEI WATCH GT 3 Pro",
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = sourceName,
    )

    private fun todayGroup(vararg samples: HealthSample): HealthDayGroup {
        val groups = buildDayGroups(
            stored = samples.groupBy { it.capability },
            live = emptyMap(),
        )
        assertEquals("样本应当都归到今天", 1, groups.size)
        return groups[0]
    }

    @Test
    fun `今天这一页在设备未连接时照样给值`() {
        // ⚠⚠ **函数签名里没有「连接状态」** ⇒ 结构上就不可能再被「没连上就清空」
        val group = todayGroup(sample(todayStart, 70.0))

        val entries = buildDayEntries(group = group, display = MetricDisplay(heartRateUnit = "bpm"))
        val heartRate = entries.single { it.metric.name == "HEART_RATE" }

        assertEquals("70", heartRate.value)
        assertEquals("bpm", heartRate.unit)
        assertTrue(heartRate.hasData)
    }

    @Test
    fun `有值就有来源 来源跟着界面上那个值所依据的那批行走`() {
        val group = todayGroup(sample(todayStart, 70.0))

        // ⚠ 设备没连上时**实时快照是空的** ⇒ 来源只能从**该天的样本**上取
        val source = sourceOfDayValue(group, HealthCapability.HEART_RATE)
        assertNotNull("有样本就该能取到来源", source)
        assertEquals("HUAWEI WATCH GT 3 Pro", source!!.sourceName)

        // ⚠ 来源跟着样本走 ⇒ 换一台设备测的，来源就换
        val other = todayGroup(
            sample(todayStart, 70.0, sourceId = "PHONE_SENSOR|phone||step-counter", sourceName = "本机计步器"),
        )
        assertEquals("本机计步器", sourceOfDayValue(other, HealthCapability.HEART_RATE)?.sourceName)
    }

    @Test
    fun `有值就有值有单位 但健康页不再逐项写来源`() {
        val group = todayGroup(sample(todayStart, 70.0))

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(
                heartRateUnit = "bpm",
                // ⚠⚠ 故意把来源名塞进来 ⇒ 健康页路径**不许**用它
                //   （所有者 2026-11-19 裁定：页级图例已经标识来源 ⇒ 指标行不再写「来源：xxx」）
                heartRateSource = "HUAWEI WATCH GT 3 Pro",
                spo2Unit = "%",
                spo2Source = "HUAWEI WATCH GT 3 Pro",
            ),
        )

        val heartRate = entries.single { it.metric.name == "HEART_RATE" }
        val spo2 = entries.single { it.metric.name == "SPO2" }

        assertEquals("70", heartRate.value)
        assertEquals("bpm", heartRate.unit)
        // ⚠⚠⚠ **不再逐项写来源**（⇒ 行上不显示来源行）
        assertNull("健康页不再逐项写来源", heartRate.source)
        // ⚠ 血氧这天的样本没有 ⇒ 无值 ⇒ 来源更不该有
        assertNull(spo2.value)
        assertNull("没有值就不该显示来源", spo2.source)
    }

    @Test
    fun `该天没有样本时取不到来源`() {
        val group = todayGroup(sample(todayStart, 70.0))

        assertNull("该天没有血氧样本 ⇒ 取不到来源", sourceOfDayValue(group, HealthCapability.SPO2))
    }
}
