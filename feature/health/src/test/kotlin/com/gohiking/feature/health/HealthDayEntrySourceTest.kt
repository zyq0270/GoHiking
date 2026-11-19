package com.gohiking.feature.health

import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * **「健康页指标行不再逐项写来源」的纯逻辑回归**（2026-11-19 所有者裁定）。
 *
 * ## ⚠⚠ 背景（所有者裁定）
 *
 * 健康页有**页级图例**（颜色 → 来源名）已经标识了数据来源 ⇒ 指标行后面**不必**再写「来源：xxx」。
 *
 * ⚠⚠ **逐项来源本来就不准确**：一个指标当天可能有**多个来源**的行
 * （例：步数当天既有手表行、又有融合源 `FUSED|fused||median` 行）
 * ⇒ **一行一个来源名描述不了那张图** ⇒ **图例才是准确的**。
 *
 * ## ⚠⚠ 这条红线钉住四件事
 *
 * 1. **健康页路径**（[buildDayEntries]）⇒ 条目的 `source` **恒为 `null`**（⇒ 行上不显示来源行）；
 * 2. ⚠⚠ **「测于 HH:mm」必须保留**（那是**测量时刻**、不是来源）⇒ `detail` 照旧；
 * 3. ⚠ **值与单位一个字都没改**（⇒ 只清来源、不动数据口径）；
 * 4. ⚠ **别的路径不受影响**：[buildWearMetricEntries]（实时快照口径）**仍然带来源**
 *    ⇒ ⚠ 证明「去来源」**不是全局行为**、没把共享组件改坏。
 *
 * ## ⚠ 记录详情页为什么不受影响
 *
 * 记录详情页的健康区块（`feature/history` 的 `HealthDataBlock`）**自己组装条目**
 * ⇒ ⚠ **不经过 [buildDayEntries]** ⇒ 它的**逐项来源照旧**
 * （⚠ 那里**没有图例** ⇒ 去掉就丢信息）；⚠ 共享组件 [WearMetricRow] **一个字都没改**。
 */
class HealthDayEntrySourceTest {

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
    fun `健康页的条目不再逐项写来源`() {
        val group = todayGroup(sample(todayStart, 70.0))

        // ⚠⚠ **故意把来源名塞进 display** ⇒ 健康页路径**不许**用它
        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(
                heartRateUnit = "bpm",
                heartRateSource = "HUAWEI WATCH GT 3 Pro",
            ),
        )
        val heartRate = entries.single { it.metric == MetricClass.HEART_RATE }

        // ⚠⚠⚠ **来源行不出现**（页级图例已经说了来源）
        assertNull("健康页不再逐项写来源", heartRate.source)
        // ⚠⚠ **所有条目**都不带来源（不只是一个指标）
        assertTrue(
            "健康页所有条目都不该有来源",
            entries.all { it.source == null },
        )
    }

    @Test
    fun `测于时刻仍然保留`() {
        val group = todayGroup(sample(todayStart, 70.0))

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(
                heartRateUnit = "bpm",
                // ⚠⚠⚠ 「测于 HH:mm」= **测量时刻**（不是来源）⇒ **必须保留**
                heartRateDetail = "测于 13:34",
            ),
        )
        val heartRate = entries.single { it.metric == MetricClass.HEART_RATE }

        assertEquals("「测于 HH:mm」必须还在", "测于 13:34", heartRate.detail)
    }

    @Test
    fun `值与单位一个字都没改`() {
        val group = todayGroup(sample(todayStart, 70.0))

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(heartRateUnit = "bpm"),
        )
        val heartRate = entries.single { it.metric == MetricClass.HEART_RATE }

        // ⚠ 只清来源 ⇒ **值 / 单位 / 测量时刻**全都不受影响
        assertEquals("值", "70", heartRate.value)
        assertEquals("单位", "bpm", heartRate.unit)
        assertTrue("有值", heartRate.hasData)
    }

    @Test
    fun `别的路径仍然带来源 去来源不是全局行为`() {
        // ⚠⚠ **实时快照口径**那条路径（[buildWearMetricEntries]）**仍然带来源**
        //   ⇒ 证明「健康页去来源」没有波及别的口径、也没把共享组件改坏。
        val entries = buildWearMetricEntries(
            connection = HealthConnection(DeviceConnectionState.READY),
            snapshot = HealthSnapshot(heartRateBpm = 70.0),
            latestSamples = emptyMap(),
            display = MetricDisplay(
                heartRateUnit = "bpm",
                heartRateSource = "HUAWEI WATCH GT 3 Pro",
            ),
        )
        val heartRate = entries.single { it.metric == MetricClass.HEART_RATE }

        assertEquals("70", heartRate.value)
        assertEquals("这条路径仍然带来源", "HUAWEI WATCH GT 3 Pro", heartRate.source)
    }

    @Test
    fun `共享条目本身仍然带来源 记录详情页照常用`() {
        // ⚠⚠ 记录详情页（`feature/history`）**自己组装**条目 ⇒ 不经过 [buildDayEntries]
        //   ⇒ 它照样要显示逐项来源（那里**没有图例**）。
        //   ⇒ **共享组件 [WearMetricEntry] / [WearMetricRow] 一个字都没改** ⇒ 这里能带来源。
        val entry = WearMetricEntry(
            metric = MetricClass.HEART_RATE,
            value = "73",
            source = "HUAWEI WATCH GT 3 Pro",
        )

        assertEquals("共享条目仍然带来源字段", "HUAWEI WATCH GT 3 Pro", entry.source)
        assertTrue("共享条目仍然有来源", entry.hasData)
    }
}
