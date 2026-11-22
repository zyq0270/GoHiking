package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **可累加类的「当天累计」曲线**（PRD `F-WEAR-44` ⑩）。
 *
 * ## 钉死什么（所有者 2026-11-19 真机验收：「派生量没有曲线」）
 *
 * - **可累加类**（步数 / 活动距离 / 活动卡路里）⇒ 曲线画「**当天累计**」
 *   ⇒ **最后一点 = 行上那个「当天合计」**（界面内部自洽：同一个数在两处出现必须相等）；
 * - ⚠ **缺测时段仍然断线**（绝不插值）；
 * - ⚠ **率值类**（心率 / 血氧）⇒ **不累计**（那是窗口均值曲线）。
 */
class HealthChartCumulativeTest {

    private val t0 = 1_758_240_000_000L
    private val halfHour = 30 * 60_000L

    /** 一条**窗口行**（聚合行；`value` = **窗口增量**）。 */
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

    /** 一条**原始行**（老版本落下的；`value` = **会话累计值**）。 */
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

    // ------------------------------------------------------------------ 累计曲线

    @Test
    fun `累计曲线的值是窗口增量的累计和`() {
        val samples = listOf(
            windowRow(t0, 25.0),
            windowRow(t0 + halfHour, 48.0),
            windowRow(t0 + 2 * halfHour, 34.0),
        )

        val points = cumulativeChartSeriesOf(samples, halfHour)

        assertEquals(listOf(25.0, 73.0, 107.0), points.filter { it.value != null }.map { requireNotNull(it.value) })
    }

    @Test
    fun `累计曲线的最后一点等于当天合计`() {
        val samples = listOf(
            windowRow(t0, 25.0),
            windowRow(t0 + halfHour, 48.0),
            windowRow(t0 + 2 * halfHour, 34.0),
        )

        val total = requireNotNull(dayTotalOf(samples))
        val last = requireNotNull(cumulativeChartSeriesOf(samples, halfHour).last { it.value != null }.value)

        // ⚠⚠ **逐位相等**（不是「约等于」）⇒ 界面上同一个数出现两处必须完全一样
        assertEquals(total, last, 0.0)
    }

    @Test
    fun `小数累加也逐位相等`() {
        // ⚠ 浮点加法不满足结合律 ⇒ 求和顺序必须一样 ⇒ 这里用**不能被整除**的小数盯死
        val samples = listOf(
            windowRow(t0, 0.51),
            windowRow(t0 + halfHour, 1.02),
            windowRow(t0 + 2 * halfHour, 5.43),
            windowRow(t0 + 3 * halfHour, 8.57),
        )

        val total = requireNotNull(dayTotalOf(samples))
        val last = requireNotNull(cumulativeChartSeriesOf(samples, halfHour).last { it.value != null }.value)

        assertEquals(total, last, 0.0)
        assertEquals(15.53, total, 1e-9)
    }

    @Test
    fun `缺测时段断线 不插值`() {
        val samples = listOf(
            windowRow(t0, 25.0),
            // ⚠ 中间缺两格（60 分钟）
            windowRow(t0 + 3 * halfHour, 34.0),
        )

        val points = cumulativeChartSeriesOf(samples, halfHour)

        // ⚠ 时间轴从 11:00 铺到 12:30 ⇒ 4 格（30 分钟一格）；中间两格缺测
        assertEquals(4, points.size)
        assertNull(points[1].value)
        assertNull(points[2].value)
        // ⚠ 断口之后的累计**继续**（累计只认「已经发生的增量」）
        assertEquals(25.0, requireNotNull(points[0].value), 1e-9)
        assertEquals(59.0, requireNotNull(points[3].value), 1e-9)
        assertEquals("缺测处断线 ⇒ 两段", 2, points.splitAtGaps().size)
    }

    @Test
    fun `多来源时 累计曲线末点仍等于当天合计 逐位相等`() {
        // ⚠⚠⚠ **新口径**（PRD `F-WEAR-44` ⑰）：**每个窗口选一行**
        //   ⇒ 换策略之前的旧来源行**照常计入**（真机：步数 58 而不是 116）
        //   ⇒ ⇒ 累计曲线**仍是一条线**，但**每一点带着它的来源**（画布层按来源切段）。
        val samples = listOf(
            windowRow(t0, 25.0, sourceId = "WEARABLE|huawei-watch|w1|steps"),
            windowRow(t0 + halfHour, 48.0, sourceId = "WEARABLE|huawei-watch|w1|steps"),
            windowRow(t0 + 2 * halfHour, 34.0, sourceId = "FUSED|fused||median"),
        )

        val total = requireNotNull(dayTotalOf(samples))
        val last = requireNotNull(cumulativeChartSeriesOf(samples, halfHour).last { it.value != null }.value)

        assertEquals("三个窗口各一行 ⇒ 全部计入", 107.0, total, 0.0)
        assertEquals(total, last, 0.0)
        assertEquals(
            "每一点带着它的来源",
            listOf(
                "WEARABLE|huawei-watch|w1|steps",
                "WEARABLE|huawei-watch|w1|steps",
                "FUSED|fused||median",
            ),
            selectedWindowRowsOf(samples).map { it.sourceId },
        )
    }

    @Test
    fun `没有窗口行就不画累计曲线`() {
        // ⚠ 老版本的原始行是**会话累计值** ⇒ 累加起来 = 「累计值之和」⇒ 完全错
        val samples = listOf(
            rawRow(t0, 1000.0),
            rawRow(t0 + 60_000, 1500.0),
        )

        assertTrue(cumulativeChartSeriesOf(samples, 60_000L).isEmpty())
    }

    @Test
    fun `窗口行里值为空的被跳过`() {
        val samples = listOf(
            windowRow(t0, 25.0),
            windowRow(t0 + halfHour, Double.NaN),
            windowRow(t0 + 2 * halfHour, 34.0),
        )

        val points = cumulativeChartSeriesOf(samples, halfHour)

        assertEquals(listOf(25.0, 59.0), points.filter { it.value != null }.map { requireNotNull(it.value) })
        assertEquals(59.0, requireNotNull(dayTotalOf(samples)), 1e-9)
    }

    // ------------------------------------------------------------------ 按指标分口径

    @Test
    fun `可累加类走累计 率值类走均值`() {
        val additive = listOf(
            windowRow(t0, 25.0, HealthCapability.STEPS),
            windowRow(t0 + halfHour, 48.0, HealthCapability.STEPS),
            windowRow(t0 + 2 * halfHour, 34.0, HealthCapability.STEPS),
        )
        val rate = listOf(
            windowRow(t0, 76.0, HealthCapability.HEART_RATE),
            windowRow(t0 + halfHour, 80.0, HealthCapability.HEART_RATE),
            windowRow(t0 + 2 * halfHour, 72.0, HealthCapability.HEART_RATE),
        )

        val stepsBundle = buildChartBundle(additive, MetricClass.STEPS, halfHour)
        val heartRateBundle = buildChartBundle(rate, MetricClass.HEART_RATE, halfHour)

        assertEquals(
            listOf(25.0, 73.0, 107.0),
            stepsBundle.points.filter { it.value != null }.map { requireNotNull(it.value) },
        )
        // ⚠ 率值类**不累计** ⇒ 还是窗口均值
        assertEquals(
            listOf(76.0, 80.0, 72.0),
            heartRateBundle.points.filter { it.value != null }.map { requireNotNull(it.value) },
        )
    }

    @Test
    fun `诊断行说清每一步`() {
        val samples = listOf(
            windowRow(t0, 25.0),
            windowRow(t0 + halfHour, 48.0),
            windowRow(t0 + 2 * halfHour, 34.0),
        )

        val bundle = buildChartBundle(samples, MetricClass.STEPS, halfHour)

        assertEquals(3, bundle.windowRowCount)
        assertEquals(3, bundle.fedRowCount)
        assertEquals(3, bundle.valuePointCount)
        assertEquals(1, bundle.segmentCount)
        assertEquals(
            "指标=STEPS 窗口行=3 喂图行=3 点=3 段=1 步长=1800000ms 单点段=0",
            bundle.diagnosticLine(),
        )
    }
}
