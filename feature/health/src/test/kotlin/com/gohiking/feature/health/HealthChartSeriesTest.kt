package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **曲线序列**（[buildChartSeries] / [splitAtGaps]）的行为断言。
 *
 * ⚠ 核心纪律（所有者 2026-11-19：「没有数据就不画线」）：
 * **缺测的时间段必须断线** ⇒ 绝不能把缺测抹平成一条直线（那等于编数据）。
 */
class HealthChartSeriesTest {

    private val t0 = 1_758_240_000_000L

    private fun sample(atMs: Long, value: Double?): HealthSample = HealthSample(
        capability = HealthCapability.HEART_RATE,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
    )

    // ------------------------------------------------------------------ buildChartSeries

    @Test
    fun `缺测的分钟被补成空值 时间轴连续`() {
        // 00:00 有、00:01 无、00:02 有 ⇒ 中间那格必须是 null
        val series = buildChartSeries(
            samples = listOf(sample(t0, 70.0), sample(t0 + 120_000, 80.0)),
            stepMs = 60_000,
        )

        assertEquals(3, series.size)
        assertEquals(70.0, requireNotNull(series[0].value), 1e-9)
        assertNull("缺测那一格必须是 null（⇒ 断线）", series[1].value)
        assertEquals(80.0, requireNotNull(series[2].value), 1e-9)
    }

    @Test
    fun `时间轴按步长连续推进`() {
        val series = buildChartSeries(
            samples = listOf(sample(t0, 70.0), sample(t0 + 180_000, 80.0)),
            stepMs = 60_000,
        )

        assertEquals(4, series.size)
        assertEquals(listOf(t0, t0 + 60_000, t0 + 120_000, t0 + 180_000), series.map { it.timestampMs })
    }

    @Test
    fun `样本顺序乱也能排好`() {
        val series = buildChartSeries(
            samples = listOf(sample(t0 + 60_000, 80.0), sample(t0, 70.0)),
            stepMs = 60_000,
        )

        assertEquals(2, series.size)
        assertEquals(70.0, requireNotNull(series[0].value), 1e-9)
        assertEquals(80.0, requireNotNull(series[1].value), 1e-9)
    }

    @Test
    fun `值为 null 的样本被忽略 不算成数据`() {
        val series = buildChartSeries(
            samples = listOf(sample(t0, 70.0), sample(t0 + 60_000, null)),
            stepMs = 60_000,
        )

        // ⚠ null = 设备没上报（≠ 值是 0）⇒ 不产生数据点
        // ⚠ 且**时间轴跨度只由「有值」的样本决定** ⇒ 末尾那条 null 不会把曲线拖长
        //   （曲线就该停在最后一个真实测量处 —— 后面没有数据，不是「缺测的一段」）
        assertEquals(1, series.size)
        assertEquals(70.0, requireNotNull(series[0].value), 1e-9)
    }

    @Test
    fun `没有有效样本时返回空序列`() {
        assertTrue(buildChartSeries(emptyList(), 60_000).isEmpty())
        assertTrue(buildChartSeries(listOf(sample(t0, null)), 60_000).isEmpty())
    }

    // ------------------------------------------------------------------ splitAtGaps

    @Test
    fun `缺测处把序列切成两段`() {
        val series = buildChartSeries(
            samples = listOf(sample(t0, 70.0), sample(t0 + 120_000, 80.0)),
            stepMs = 60_000,
        )

        val segments = series.splitAtGaps()

        assertEquals(2, segments.size)
        assertEquals(1, segments[0].size)
        assertEquals(1, segments[1].size)
        // ⚠ 段内**不含** null（否则 Vico 会拿到 null 值）
        assertTrue(segments.all { segment -> segment.all { it.value != null } })
    }

    @Test
    fun `连续有值时只有一段`() {
        val series = buildChartSeries(
            samples = listOf(sample(t0, 70.0), sample(t0 + 60_000, 75.0)),
            stepMs = 60_000,
        )

        val segments = series.splitAtGaps()

        assertEquals(1, segments.size)
        assertEquals(2, segments.single().size)
    }

    @Test
    fun `全缺测时没有段`() {
        val series = listOf(HealthChartPoint(t0, null), HealthChartPoint(t0 + 60_000, null))
        assertTrue(series.splitAtGaps().isEmpty())
    }
}
