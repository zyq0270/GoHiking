package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **曲线喂哪几行**（[chartRowsOf]；PRD `F-WEAR-44` ⑨）。
 *
 * ## 钉死什么（所有者 2026-11-19 真机验收反馈：「派生量没有曲线」）
 *
 * - **有窗口行** ⇒ 只用**与步长同长度**的那一组
 *   ⇒ **界面与库里同一份口径**，两种粒度的行**不许混在一张图里**；
 * - **一个窗口行都没有**（老版本的原始行）⇒ 才**回退**到原始行（步长按分钟兜底）。
 *
 * ⚠ 派生量的窗口行 `value` = **窗口增量** ⇒ 曲线画的是「**每个窗口走了多少步**」
 *   ⇒ **不是**当天累计曲线（那是**另一份口径**：`dayTotalOf`）。
 */
class HealthChartRowsTest {

    private val t0 = 1_758_240_000_000L
    private val halfHour = 30 * 60_000L
    private val oneMinute = 60_000L

    /** 一条**窗口行**（聚合行；窗口列齐全；`value` = **窗口增量**）。 */
    private fun windowRow(
        atMs: Long,
        value: Double,
        windowMs: Long = halfHour,
        capability: HealthCapability = HealthCapability.STEPS,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = "WEARABLE|huawei-watch|w1|steps",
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
    )

    @Test
    fun `有窗口行时只取与步长同长度的窗口行`() {
        val samples = listOf(
            windowRow(t0, 120.0),
            windowRow(t0 + halfHour, 180.0),
            windowRow(t0 + 2 * halfHour, 90.0),
            // ⚠ 少数派：记录期的 1 分钟窗口行
            windowRow(t0 + 3 * halfHour, 5.0, windowMs = oneMinute),
            // ⚠ 老版本的原始行（会话累计值）
            rawRow(t0 + 4 * halfHour, 2000.0),
        )

        val step = requireNotNull(chartStepMsOf(samples))
        val rows = chartRowsOf(samples, step)

        assertEquals("只喂 30 分钟那组窗口行", 3, rows.size)
        assertTrue(rows.all { it.windowLengthMs() == halfHour })
        assertTrue("原始行不许混进图里", rows.none { it.windowStartMs == null })
    }

    @Test
    fun `没有窗口行时回退到原始行`() {
        val samples = listOf(
            rawRow(t0, 1000.0),
            rawRow(t0 + oneMinute, 1500.0),
            rawRow(t0 + 2 * oneMinute, 2100.0),
        )

        // ⚠ 老版本的原始行 ⇒ 步长推不出来 ⇒ 调用方兜底 1 分钟
        assertNull(chartStepMsOf(samples))
        assertEquals(3, chartRowsOf(samples, oneMinute).size)
    }

    @Test
    fun `派生量只用窗口行 原始累计行不参与`() {
        // ⚠⚠ 真机场景：当天只有 11:00 一个窗口有数据，其余全是原始的会话累计行
        val samples = listOf(windowRow(t0, 300.0)) +
            (0 until 120).map { rawRow(t0 + (it + 1) * oneMinute, 1000.0 + it * 10.0) }

        val step = requireNotNull(chartStepMsOf(samples))
        val rows = chartRowsOf(samples, step)

        assertEquals("只剩那一个窗口行", 1, rows.size)
        assertEquals(300.0, requireNotNull(rows.single().value), 1e-9)
    }

    @Test
    fun `曲线上的值就是窗口增量 不是会话累计值`() {
        val samples = listOf(
            windowRow(t0, 120.0),
            windowRow(t0 + halfHour, 180.0),
            windowRow(t0 + 2 * halfHour, 90.0),
            rawRow(t0 + 3 * halfHour, 2000.0),
        )

        val step = requireNotNull(chartStepMsOf(samples))
        val series = buildChartSeries(chartRowsOf(samples, step), step)

        assertEquals(3, series.size)
        assertEquals(120.0, requireNotNull(series[0].value), 1e-9)
        assertEquals(180.0, requireNotNull(series[1].value), 1e-9)
        assertEquals(90.0, requireNotNull(series[2].value), 1e-9)
        assertEquals("三个窗口点连成一条线", 1, series.splitAtGaps().size)
    }

    @Test
    fun `只有一个窗口行时曲线点不够三条 这是数据不足不是代码缺陷`() {
        // ⚠⚠ 真机实测：11-19 步数只有 11:00 一个窗口有数据
        //   ⇒ 点数 < HealthChartDefaults.MIN_CHART_POINTS ⇒ **不画曲线**（两个点连成线没有意义，反而误导）
        //   ⇒ 这是**数据不足**，不是取数 / 画图的缺陷。
        val samples = listOf(windowRow(t0, 300.0))

        val step = requireNotNull(chartStepMsOf(samples))
        val series = buildChartSeries(chartRowsOf(samples, step), step)

        assertEquals(1, series.size)
        assertTrue(
            "点不够 ⇒ 界面不画曲线（数据不足，不是代码缺陷）",
            series.count { it.value != null } < HealthChartDefaults.MIN_CHART_POINTS,
        )
    }

    @Test
    fun `原始行回退时保留断线`() {
        // ⚠ 老版本的原始行：中间缺一段 ⇒ 断线（不许把缺测抹平成一条直线）
        val samples = listOf(
            rawRow(t0, 1000.0),
            rawRow(t0 + oneMinute, 1010.0),
            // ⚠ 缺测的一段
            rawRow(t0 + 5 * oneMinute, 1200.0),
            rawRow(t0 + 6 * oneMinute, 1210.0),
        )

        val series = buildChartSeries(chartRowsOf(samples, oneMinute), oneMinute)
        val segments = series.splitAtGaps()

        assertEquals("缺测处断线 ⇒ 两段", 2, segments.size)
    }
}
