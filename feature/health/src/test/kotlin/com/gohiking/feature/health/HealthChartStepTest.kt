package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **曲线步长 = 生效颗粒度**（PRD `F-WEAR-40` / `F-WEAR-42` / `F-WEAR-48` ①）。
 *
 * ## 钉死什么（2026-11-19 真机「健康页曲线画不出来」的根因）
 *
 * 库里落的是**聚合行**（默认 **30 分钟**窗口）⇒ 曲线若按 **1 分钟**网格补齐时间轴
 * ⇒ 每个窗口行只占 1 个点、其余全 null ⇒ [splitAtGaps] 切成一堆**孤立点** ⇒ 连不成线。
 *
 * ⇒ 步长必须**从落库行自带的窗口长度推导**（[chartStepMsOf]）⇒ 与落库**同一份口径**。
 */
class HealthChartStepTest {

    private val t0 = 1_758_240_000_000L

    /** 一条**聚合行**（带窗口五列；窗口 = [windowMs]）。 */
    private fun windowed(atMs: Long, windowMs: Long, value: Double): HealthSample = HealthSample(
        capability = HealthCapability.HEART_RATE,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = "WEARABLE|huawei-watch|dev-1|heart-rate",
        windowStartMs = atMs,
        windowEndMs = atMs + windowMs,
        sampleCount = 10,
    )

    /** 一条**原始样本**（没有窗口列）。 */
    private fun raw(atMs: Long, value: Double): HealthSample = HealthSample(
        capability = HealthCapability.HEART_RATE,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_STREAM,
        sourceId = "WEARABLE|jring|ring-1|heart-rate",
    )

    @Test
    fun `步长取落库行自带的窗口长度`() {
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
        )

        assertEquals(30 * 60_000L, chartStepMsOf(samples))
    }

    @Test
    fun `取最新的那一行 用户改了颗粒度步长跟着变`() {
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0), // 旧颗粒度留下的行
            windowed(t0 + 30 * 60_000L, 60_000L, 72.0), // 新的：1 分钟
        )

        assertEquals(60_000L, chartStepMsOf(samples))
    }

    @Test
    fun `没有窗口信息的样本推不出步长`() {
        // ⚠ 老版本落的原始行 / 实时缓冲里的原始样本 ⇒ 没有窗口 ⇒ null（调用方兜底）
        assertNull(chartStepMsOf(listOf(raw(t0, 70.0), raw(t0 + 60_000L, 72.0))))
        assertNull(chartStepMsOf(emptyList()))
    }

    @Test
    fun `30 分钟窗口的行 用 30 分钟步长连成线 用 1 分钟步长则是一堆孤立点`() {
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
            windowed(t0 + 60 * 60_000L, 30 * 60_000L, 74.0),
        )

        // ⚠ **正确步长**（= 落库窗口）⇒ 三个点连成**一条线**
        val right = buildChartSeries(samples, chartStepMsOf(samples)!!)
        assertEquals(3, right.size)
        assertEquals(1, right.splitAtGaps().size)

        // ⚠⚠ **写死 1 分钟** ⇒ 每个点被 29 个 null 隔开 ⇒ 一堆孤立点 ⇒ **画不出来**
        val wrong = buildChartSeries(samples, 60_000L)
        assertTrue(
            "写死 1 分钟会把窗口行切成一堆孤立点（这正是「没图」的根因）",
            wrong.splitAtGaps().size >= 3,
        )
    }
}
