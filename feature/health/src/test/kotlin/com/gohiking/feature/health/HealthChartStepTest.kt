package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **曲线步长 = 该天该指标「占多数」的窗口长度**（PRD `F-WEAR-40` / `F-WEAR-42` / `F-WEAR-48` ① / `F-WEAR-44` ⑧）。
 *
 * ## 钉死什么（2026-11-19 真机「健康页曲线画不出来」的根因）
 *
 * 库里落的是**聚合行**（默认 **30 分钟**窗口）⇒ 曲线若按 **1 分钟**网格补齐时间轴
 * ⇒ 每个窗口行只占 1 个点、其余全 null ⇒ [splitAtGaps] 切成一堆**孤立点** ⇒ 连不成线。
 *
 * ⇒ 步长必须**从落库行自带的窗口长度推导**（[chartStepMsOf]）⇒ 与落库**同一份口径**。
 *
 * ## ⚠⚠ 为什么取「**占多数**的窗口」而不是「最新的那一行」（PRD `F-WEAR-44` ⑧）
 *
 * ⚠ **同一天可能混有两种窗口**：记录进行中 = 「运动」套（缺省 **1 分钟**）、
 *   不记录时 = 「日常」套（缺省 **30 分钟**）⇒ 同一天的行窗口长度**不一致**。
 * ⇒ 若按「最新那一行」取步长，最新那行恰好是 1 分钟的行 ⇒ 步长 = 1 分钟
 *   ⇒ 那天的 30 分钟行**每 30 分钟才占 1 个点**、其余全是 null
 *   ⇒ 被切成**一堆孤立点** ⇒ **主体那组连不成线**（用户看着仍然是「没图」）。
 * ⇒ ⇒ 取「**占多数**的窗口」⇒ **主体那组连成线**；并列时取**更细**的那个。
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
    fun `同一天混有两种窗口时取占多数的那个`() {
        // ⚠⚠ 真实场景：记录期 1 分钟（运动套）+ 常态 30 分钟（日常套）落在同一天
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
            windowed(t0 + 60 * 60_000L, 30 * 60_000L, 74.0),
            // ⚠ 少数派：记录期的 1 分钟行（**最新**的那一行）
            windowed(t0 + 90 * 60_000L, 60_000L, 76.0),
        )

        // ⚠ 取**占多数**的 30 分钟 ⇒ 主体那组能连成线（而不是被 1 分钟步长切成孤点）
        assertEquals(30 * 60_000L, chartStepMsOf(samples))
    }

    @Test
    fun `两种窗口数量相同时取更细的那个`() {
        // ⚠ 并列 ⇒ 主体不明确 ⇒ 取**更细**的（步长小 ⇒ 分辨率高 ⇒ 宁可密不可断）
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 60_000L, 72.0),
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
    fun `没有窗口信息的行不参与多数统计`() {
        // ⚠ 100 条原始行**不该**把口径带偏（它们连窗口都没有 ⇒ 推不出窗口）
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
        ) + (0 until 100).map { raw(t0 + it * 60_000L, 70.0) }

        assertEquals(30 * 60_000L, chartStepMsOf(samples))
    }

    @Test
    fun `窗口长度非正的样本被忽略`() {
        // ⚠ 坏数据（窗口起止相同）⇒ 窗口长度 0 ⇒ 忽略
        //   （否则会算出一个 0 步长 ⇒ 整条曲线画不出来）
        val broken = windowed(t0, 0L, 70.0)
        val samples = listOf(
            broken,
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
        )

        assertEquals(30 * 60_000L, chartStepMsOf(samples))
        assertNull(chartStepMsOf(listOf(broken)))
    }

    @Test
    fun `主体那组连成线 少数窗口的行不连成孤立点`() {
        // ⚠⚠ 同一天混两种窗口 ⇒ 步长取**占多数**的 30 分钟 ⇒ 主体那组连成**一条线**
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
            windowed(t0 + 60 * 60_000L, 30 * 60_000L, 74.0),
            windowed(t0 + 90 * 60_000L, 60_000L, 76.0),
        )

        val step = requireNotNull(chartStepMsOf(samples))
        assertEquals(30 * 60_000L, step)
        val series = buildChartSeries(samples, step)
        val segments = series.splitAtGaps()
        assertEquals("主体那组应当连成一条线", 1, segments.size)
    }

    @Test
    fun `30 分钟窗口的行 用 30 分钟步长连成线 用 1 分钟步长则是一堆孤立点`() {
        val samples = listOf(
            windowed(t0, 30 * 60_000L, 70.0),
            windowed(t0 + 30 * 60_000L, 30 * 60_000L, 72.0),
            windowed(t0 + 60 * 60_000L, 30 * 60_000L, 74.0),
        )

        // ⚠ **正确步长**（= 落库窗口）⇒ 三个点连成**一条线**
        val right = buildChartSeries(samples, requireNotNull(chartStepMsOf(samples)))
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
