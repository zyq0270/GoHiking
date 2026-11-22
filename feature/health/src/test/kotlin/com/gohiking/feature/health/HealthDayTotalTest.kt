package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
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
 * **派生量（步数 / 活动距离 / 活动卡路里）的当天合计**（PRD `F-WEAR-44` ⑨）。
 *
 * ## 钉死什么（所有者 2026-11-19 真机验收反馈：「数值不对，像是把整库数据算进来了」）
 *
 * | 行 | 值是什么 | 参与当天合计吗 |
 * |---|---|---|
 * | **窗口行**（窗口列非空） | **窗口增量**（`SUM_DELTA` 的增量之和） | ✅ **参与**（相加） |
 * | **原始行**（窗口列为 NULL） | **会话累计值**（驱动层把每分钟增量累加成累计） | ❌ **不参与** |
 *
 * ⚠⚠ 两者混着求和 = 「**累计值之和**」⇒ **完全错**（真机看到的就是这个数）。
 * ⚠⚠ **一个窗口行都没有 ⇒ 不给值**（显示「无数据」）⇒ **宁可空白，也不显示一个错的数**。
 *
 * ⚠ 心率 / 血氧**不走这条路**（它们取「最后一条」⇒ 最后一条按测量时刻排序 ⇒ 落在最新的窗口行上）。
 */
class HealthDayTotalTest {

    /** 今天的 00:00（本地时区）的毫秒。 */
    private val todayStart: Long = LocalDate.now()
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private val halfHour = 30 * 60_000L

    /** 一条**窗口行**（聚合行；窗口列齐全；`value` = **窗口增量**）。 */
    private fun windowRow(
        atMs: Long,
        value: Double,
        capability: HealthCapability = HealthCapability.STEPS,
        windowMs: Long = halfHour,
        sourceId: String = "WEARABLE|huawei-watch|w1|steps",
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = "HUAWEI WATCH GT 3 Pro",
        windowStartMs = atMs,
        windowEndMs = atMs + windowMs,
        sampleCount = 30,
    )

    /** 一条**原始行**（老版本落下的；窗口列为 NULL；`value` = **会话累计值**）。 */
    private fun rawRow(
        atMs: Long,
        value: Double,
        capability: HealthCapability = HealthCapability.STEPS,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = "WEARABLE|huawei-watch|w1|steps",
        sourceName = "HUAWEI WATCH GT 3 Pro",
    )

    private fun groupOf(vararg samples: HealthSample): HealthDayGroup {
        val groups = buildDayGroups(
            stored = samples.groupBy { it.capability },
            live = emptyMap(),
        )
        assertEquals("样本应当都归到今天", 1, groups.size)
        return groups[0]
    }

    // ------------------------------------------------------------------ 纯函数

    @Test
    fun `当天合计等于窗口增量之和`() {
        val total = dayTotalOf(
            listOf(
                windowRow(todayStart, 120.0),
                windowRow(todayStart + halfHour, 180.0),
                windowRow(todayStart + 2 * halfHour, 90.0),
            ),
        )

        assertEquals(390.0, requireNotNull(total), 1e-9)
    }

    @Test
    fun `原始行的会话累计值不参与合计`() {
        // ⚠⚠ 这就是真机看到的那个错数：累计值（1000 / 1500 / 2100）被一起求和
        val total = dayTotalOf(
            listOf(
                rawRow(todayStart, 1000.0),
                rawRow(todayStart + 60_000, 1500.0),
                rawRow(todayStart + 120_000, 2100.0),
                // ⚠ 只有这一行是**窗口行**（值 = 这一段的增量）
                windowRow(todayStart + halfHour, 300.0),
            ),
        )

        assertEquals(
            "原始行是会话累计值 ⇒ 一律不参与合计（否则就是「累计值之和」）",
            300.0,
            requireNotNull(total),
            1e-9,
        )
    }

    @Test
    fun `一个窗口行都没有就不给值`() {
        val total = dayTotalOf(
            listOf(
                rawRow(todayStart, 1000.0),
                rawRow(todayStart + 60_000, 1500.0),
            ),
        )

        // ⚠ 宁可空白，也不显示一个错的数（绝不把累计值当增量）
        assertNull("只有原始行 ⇒ 推不出当天增量 ⇒ 不给值", total)
    }

    @Test
    fun `窗口行的值为空时也不给值`() {
        val total = dayTotalOf(
            listOf(
                windowRow(todayStart, 120.0).copy(value = null),
            ),
        )

        assertNull(total)
    }

    // ------------------------------------------------------------------ 健康页组装

    @Test
    fun `换策略之前的旧来源行照常计入当天合计`() {
        // ⚠⚠⚠ **新口径**（PRD `F-WEAR-44` ⑰；所有者 2026-11-19 裁定）：
        //   「**已经落盘的数据直接读取就行啊**，**按原来的数据来源画图表就行**，**都可以叫汇总**」
        //   ⇒ 上午只有**手表来源**的窗口**不许**被丢掉（真机：58 而不是 116）。
        val group = groupOf(
            windowRow(todayStart, 116.0, sourceId = "WEARABLE|huawei-watch|w1|steps"),
            windowRow(todayStart + halfHour, 58.0, sourceId = "FUSED|fused||median"),
        )

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(stepsUnit = "步"),
        )

        assertEquals(
            "⚠⚠ 两个窗口都计入（116 + 58）",
            "174",
            entries.single { it.metric == MetricClass.STEPS }.value,
        )
    }

    @Test
    fun `健康页的步数当天合计只算窗口行`() {
        val group = groupOf(
            rawRow(todayStart, 1000.0),
            rawRow(todayStart + 60_000, 1500.0),
            windowRow(todayStart + halfHour, 300.0),
        )

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(stepsUnit = "步", distanceUnit = "米", caloriesUnit = "千卡"),
        )
        val steps = entries.single { it.metric == MetricClass.STEPS }

        assertEquals("300", steps.value)
        assertEquals("步", steps.unit)
    }

    @Test
    fun `只有原始行的那天 步数显示无数据`() {
        val group = groupOf(
            rawRow(todayStart, 1000.0),
            rawRow(todayStart + 60_000, 1500.0),
        )

        val entries = buildDayEntries(group = group, display = MetricDisplay(stepsUnit = "步"))
        val steps = entries.single { it.metric == MetricClass.STEPS }

        assertNull("没有窗口行 ⇒ 不给值（不是把累计值当增量）", steps.value)
        assertTrue("没有值 ⇒ 不该有来源", !steps.hasData)
    }

    @Test
    fun `活动距离与活动卡路里走同一套口径`() {
        val group = groupOf(
            rawRow(todayStart, 900.0, HealthCapability.DISTANCE),
            windowRow(todayStart + halfHour, 120.0, HealthCapability.DISTANCE),
            rawRow(todayStart, 5.0, HealthCapability.CALORIES),
            windowRow(todayStart + halfHour, 1.4, HealthCapability.CALORIES),
        )

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(stepsUnit = "步", distanceUnit = "米", caloriesUnit = "千卡"),
        )

        assertEquals(
            "120",
            entries.single { it.metric == MetricClass.DISTANCE }.value,
        )
        // ⚠ 卡路里带一位小数（千卡）⇒ 1.4 不能被抹成 1
        assertEquals(
            "1.4",
            entries.single { it.metric == MetricClass.CALORIES }.value,
        )
    }

    @Test
    fun `心率血氧仍然取最后一条 不受窗口行口径影响`() {
        val group = groupOf(
            windowRow(todayStart, 70.0, HealthCapability.HEART_RATE),
            rawRow(todayStart + 60_000, 73.0, HealthCapability.HEART_RATE),
        )

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(heartRateUnit = "bpm", spo2Unit = "%"),
        )

        // ⚠ 率值类**不是可累加量** ⇒ 取「最后一条」（不求和）
        assertEquals("73", entries.single { it.metric == MetricClass.HEART_RATE }.value)
    }
}
