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
 * **「画不画曲线」的判据 + 单点段被丢掉**（PRD `F-WEAR-44` ⑪ 规则 A / B / C）。
 *
 * ## ⚠ 这份夹具是**真机形态**（2026-11-19 真机诊断日志，`tag=wearable.health.chart`）
 *
 * 真机健康页**渲染了两次**：
 *
 * ```
 * 19:27:11.202  指标=STEPS     窗口行=0  喂图行=0  点=0   段=0   步长=60000ms    ← 第 1 次
 * 19:27:11.202  指标=HEART_RATE 窗口行=0  喂图行=0  点=322 段=322 步长=60000ms  ← 第 1 次
 * 19:27:11.555  指标=STEPS     窗口行=8  喂图行=8  点=8   段=4   步长=1800000ms ← 第 2 次
 * 19:27:11.555  指标=HEART_RATE 窗口行=19 喂图行=19 点=19  段=2   步长=1800000ms ← 第 2 次
 * ```
 *
 * ⇒ **第 1 次渲染时库里还没读到**（`窗口行=0`）⇒ 曲线回退到**原始行 / 实时缓冲的分钟样本**
 * ⇒ 步长兜底 **1 分钟** ⇒ 样本**稀疏**（几分钟才一个）⇒ 铺到 1 分钟网格上
 *   **每个桶只有 1 个点、桶与桶之间全是空** ⇒ **322 个点碎成 322 段、每段只有 1 个点**
 * ⇒ ⚠ **Vico 一个点画不出线** ⇒ 屏幕上是**一块空白**（用户看着就是「没图 / 图是坏的」）。
 *
 * ## ⭐ 本类钉死的三件事
 *
 * 1. **规则 A**：**没有任何一段达到 2 个点 ⇒ 不画曲线**（宁可空白，也不给空图框）；
 * 2. **规则 B**：首屏「库里还没读到」（`窗口行=0` + 凑不出 2 点段）⇒ **不画**，
 *    等库读到（第 2 次渲染）⇒ **照常画**；
 * 3. ⚠ **单点段在喂给 Vico 之前就被丢掉** ⇒ x 轴范围**不被**那个孤立点撑开。
 */
class HealthChartDrawabilityTest {

    /** 2026-11-19 当天 00:00（本地时区）的毫秒。 */
    private val dayStart: Long = LocalDate.of(2026, 11, 19)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private val oneMinute = 60_000L
    private val halfHour = 30 * oneMinute

    /** 曲线步长的兜底值（老原始行 / 实时缓冲行 ⇒ 分钟级）。 */
    private val fallbackStepMs = oneMinute

    /** 距零点的分钟数 → 毫秒。 */
    private fun at(minuteOfDay: Int): Long = dayStart + minuteOfDay * oneMinute

    /** 时:分 → 距零点的分钟数。 */
    private fun hm(hour: Int, minute: Int): Int = hour * 60 + minute

    /** 一条**窗口行**（落库的聚合行；窗口列齐全）。 */
    private fun windowRow(
        capability: HealthCapability,
        atMs: Long,
        value: Double,
        windowMs: Long = halfHour,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = "WEARABLE|huawei-watch|w1|steps",
        sourceName = "HUAWEI WATCH GT 3 Pro",
        windowStartMs = atMs,
        windowEndMs = atMs + windowMs,
        sampleCount = 30,
    )

    /** 一条**原始行**（老版本落下的 / 实时缓冲里的；窗口列为 NULL）。 */
    private fun rawRow(
        capability: HealthCapability,
        atMs: Long,
        value: Double,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = "WEARABLE|huawei-watch|w1|steps",
        sourceName = "HUAWEI WATCH GT 3 Pro",
    )

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /**
     * **首屏形态**：只有**稀疏的分钟行**（老原始行 / 实时缓冲行）⇒ **一个窗口行都没有**。
     *
     * ⚠ 真机形态：322 个点、**每段只有 1 个点**（几分钟才一个样本 ⇒ 1 分钟网格上全是空桶）
     *   ⇒ 与真机日志「`窗口行=0 … 点=322 段=322 步长=60000ms`」一致。
     */
    private val sparseMinuteRows: List<HealthSample> =
        (0 until 322).map { index ->
            rawRow(
                capability = HealthCapability.HEART_RATE,
                atMs = at(hm(5, 0) + index * 2),
                value = 70.0 + (index % 20),
            )
        }

    /**
     * **数据到位形态**：**8 个窗口行**（30 分钟窗口）⇒ 碎成 **4 段**（与真机日志一致）。
     *
     * ⚠ 时刻：00:00 / 00:30 / 02:00 / 02:30 / 03:00 / 05:00 / 05:30 / 07:00
     *   ⇒ 累计曲线上：**[2 点] [3 点] [2 点] [1 点]** ⇒ 4 段、8 个点。
     */
    private val derivedWindowMinutes = listOf(
        hm(0, 0), hm(0, 30), hm(2, 0), hm(2, 30), hm(3, 0), hm(5, 0), hm(5, 30), hm(7, 0),
    )

    private val derivedWindowRows: List<HealthSample> =
        derivedWindowMinutes.mapIndexed { index, minute ->
            windowRow(
                capability = HealthCapability.STEPS,
                atMs = at(minute),
                value = 10.0 + index,
            )
        }

    /**
     * **数据到位形态（心率）**：**19 个窗口行**（30 分钟窗口）⇒ 碎成 **2 段**（与真机日志一致）。
     *
     * ⚠ 时刻：00:00 / 00:30 + 13:00~21:00 连续 17 个 ⇒ **[2 点] [17 点]**。
     */
    private val heartRateWindowRows: List<HealthSample> =
        (listOf(hm(0, 0), hm(0, 30)) + (0 until 17).map { hm(13, 0) + it * 30 }).map { minute ->
            windowRow(
                capability = HealthCapability.HEART_RATE,
                atMs = at(minute),
                value = 70.0 + (minute % 30),
            )
        }

    /** 该指标的曲线包（步长 = 落库行的窗口长度；推不出 ⇒ 按分钟兜底）。 */
    private fun bundleOf(
        samples: List<HealthSample>,
        metric: MetricClass,
    ): HealthChartBundle {
        val stepMs = chartStepMsOf(samples) ?: fallbackStepMs
        return buildChartBundle(samples = samples, metric = metric, stepMs = stepMs)
    }

    // ————————————————————————————————— 规则 B：首屏形态 —————————————————————————————————

    @Test
    fun `首屏形态 库里还没读到 稀疏分钟行 碎成一片单点段 不画曲线`() {
        // ⚠⚠ 真机第 1 次渲染的形态：窗口行 = 0 ⇒ 只能回退到分钟行 ⇒ 步长兜底 1 分钟
        assertEquals("库里没读到 ⇒ 一个窗口行都没有", 0, windowRowsOf(sparseMinuteRows).size)
        assertNull("推不出窗口长度 ⇒ 步长按分钟兜底", chartStepMsOf(sparseMinuteRows))

        val bundle = bundleOf(sparseMinuteRows, MetricClass.HEART_RATE)

        // ⚠⚠ **形态逐项对上真机日志**：`窗口行=0 点=322 段=322 步长=60000ms`
        assertEquals(0, bundle.windowRowCount)
        assertEquals(322, bundle.fedRowCount)
        assertEquals(322, bundle.valuePointCount)
        assertEquals("322 个点碎成 322 段（每段 1 个点）", 322, bundle.segmentCount)
        assertEquals(60000L, bundle.stepMs)
        assertEquals("每段都只有 1 个点", 322, bundle.singlePointSegmentCount)
        assertEquals("一段都画不出来", 0, bundle.drawableSegmentCount)
    }

    @Test
    fun `首屏形态 判定为库里还没读到 不画曲线`() {
        val bundle = bundleOf(sparseMinuteRows, MetricClass.HEART_RATE)

        // ⚠⚠ **规则 B**：窗口行 = 0 + 凑不出任何 2 点段 ⇒ **不画**（等库读到、第二次渲染再画）
        assertEquals(
            ChartDrawDecision.LIBRARY_NOT_READ_YET,
            chartDrawDecisionOf(bundle),
        )
        // ⚠ **喂给 Vico 的序列是空的** ⇒ 一个点都画不出来 ⇒ 不该渲染图表
        assertTrue(drawableChartSeriesOf(bundle.points).isEmpty())
    }

    @Test
    fun `首屏形态 派生量没有窗口行 也不画曲线`() {
        // ⚠ 可累加类：没有窗口行 ⇒ 累计曲线本来就是空的（老原始行是会话累计值 ⇒ 累加必错）
        val rows = (0 until 322).map { index ->
            rawRow(
                capability = HealthCapability.STEPS,
                atMs = at(hm(5, 0) + index * 2),
                value = 1000.0 + index,
            )
        }

        val bundle = bundleOf(rows, MetricClass.STEPS)

        assertEquals(0, bundle.windowRowCount)
        assertEquals(0, bundle.valuePointCount)
        assertEquals(ChartDrawDecision.NO_DATA, chartDrawDecisionOf(bundle))
        assertTrue(drawableChartSeriesOf(bundle.points).isEmpty())
    }

    @Test
    fun `首屏形态的诊断行带单点段字段`() {
        val bundle = bundleOf(sparseMinuteRows, MetricClass.HEART_RATE)

        // ⚠ 真机一眼能看出「322 个单点段被丢了」
        assertEquals(
            "指标=HEART_RATE 窗口行=0 喂图行=322 点=322 段=322 步长=60000ms 单点段=322",
            bundle.diagnosticLine(),
        )
    }

    // ————————————————————————— 规则 A：数据到位形态 —————————————————————————

    @Test
    fun `数据到位形态 八个窗口行四段 画曲线`() {
        val bundle = bundleOf(derivedWindowRows, MetricClass.STEPS)

        // ⚠ 与真机第 2 次渲染的日志同形态：`窗口行=8 喂图行=8 点=8 段=4 步长=1800000ms`
        assertEquals(8, bundle.windowRowCount)
        assertEquals(8, bundle.fedRowCount)
        assertEquals(8, bundle.valuePointCount)
        assertEquals("碎成 4 段", 4, bundle.segmentCount)
        assertEquals(1800000L, bundle.stepMs)
        assertEquals("其中 1 段只有 1 个点", 1, bundle.singlePointSegmentCount)

        // ⚠⚠ **规则 A**：有 3 段达到 2 个点 ⇒ **照常画**
        assertEquals(3, bundle.drawableSegmentCount)
        assertEquals(ChartDrawDecision.DRAW, chartDrawDecisionOf(bundle))
        assertEquals("喂给 Vico 的是 3 段（单点段被丢掉）", 3, drawableChartSeriesOf(bundle.points).size)
    }

    @Test
    fun `数据到位形态 心率十九个窗口行两段 画曲线`() {
        val bundle = bundleOf(heartRateWindowRows, MetricClass.HEART_RATE)

        // ⚠ 与真机第 2 次渲染的日志同形态：`窗口行=19 喂图行=19 点=19 段=2 步长=1800000ms`
        assertEquals(19, bundle.windowRowCount)
        assertEquals(19, bundle.valuePointCount)
        assertEquals(2, bundle.segmentCount)
        assertEquals(0, bundle.singlePointSegmentCount)

        assertEquals(ChartDrawDecision.DRAW, chartDrawDecisionOf(bundle))
        assertEquals(2, drawableChartSeriesOf(bundle.points).size)
    }

    @Test
    fun `有窗口行但每一段都只有一个点 判定为全是单点段 不画曲线`() {
        // ⚠ 3 个窗口行、彼此隔开 ⇒ 每段 1 个点 ⇒ Vico 画不出线
        val rows = listOf(hm(0, 0), hm(2, 0), hm(4, 0)).map { minute ->
            windowRow(HealthCapability.HEART_RATE, at(minute), 76.0)
        }

        val bundle = bundleOf(rows, MetricClass.HEART_RATE)

        assertEquals(3, bundle.windowRowCount)
        assertEquals(3, bundle.segmentCount)
        assertEquals(3, bundle.singlePointSegmentCount)
        assertEquals(0, bundle.drawableSegmentCount)
        // ⚠ **不是**「库里还没读到」（窗口行有 3 个）⇒ 判定要能分清
        assertEquals(
            ChartDrawDecision.ALL_SINGLE_POINT_SEGMENTS,
            chartDrawDecisionOf(bundle),
        )
        assertTrue(drawableChartSeriesOf(bundle.points).isEmpty())
    }

    // ————————————————————— 单点段被丢掉 ⇒ x 轴范围不被撑开 —————————————————————

    @Test
    fun `单点段被滤掉后 喂给 Vico 的序列只剩两点段`() {
        // ⚠ 构造「1 点段 + 2 点段」：10:00 孤立、11:00~11:30 连成一段
        val points = listOf(
            HealthChartPoint(at(hm(10, 0)), 70.0),
            HealthChartPoint(at(hm(11, 0)), null),
            HealthChartPoint(at(hm(11, 30)), 72.0),
            HealthChartPoint(at(hm(12, 0)), 74.0),
        )

        // ⚠ 切段本身**不变**（诊断 / 断言仍看得见全部段）
        assertEquals(2, chartSeriesOf(points).size)

        // ⚠⚠ **喂给 Vico 的只剩那个 2 点段**（单点段被丢掉）
        val fed = drawableChartSeriesOf(points)
        assertEquals(1, fed.size)
        assertEquals(
            listOf(at(hm(11, 30)).toDouble(), at(hm(12, 0)).toDouble()),
            fed.single().xs,
        )
    }

    @Test
    fun `单点段被滤掉后 x 轴范围不变宽`() {
        val points = listOf(
            HealthChartPoint(at(hm(10, 0)), 70.0),
            HealthChartPoint(at(hm(11, 0)), null),
            HealthChartPoint(at(hm(11, 30)), 72.0),
            HealthChartPoint(at(hm(12, 0)), 74.0),
        )

        val fed = drawableChartSeriesOf(points)
        val allX = fed.flatMap { it.xs }

        // ⚠⚠ **关键**：x 范围 = 那个 2 点段的范围 ⇒ **孤立点没有把横轴撑开**
        assertEquals("x 起点 = 2 点段的起点", at(hm(11, 30)).toDouble(), allX.min(), 0.0)
        assertEquals("x 终点 = 2 点段的终点", at(hm(12, 0)).toDouble(), allX.max(), 0.0)
        // ⚠ 而**不滤**的话 ⇒ 那个孤立点会把范围从 11:30~12:00 撑到 10:00~12:00
        assertEquals(
            "不滤的话起点会变成 10:00",
            at(hm(10, 0)).toDouble(),
            chartSeriesOf(points).flatMap { it.xs }.min(),
            0.0,
        )
    }

    @Test
    fun `两个点以上的段 首尾点都不许删`() {
        val points = listOf(
            HealthChartPoint(at(hm(10, 0)), 70.0),
            HealthChartPoint(at(hm(10, 30)), 72.0),
            HealthChartPoint(at(hm(11, 0)), 74.0),
        )

        val fed = drawableChartSeriesOf(points)

        // ⚠⚠ 删掉首尾点就**改了曲线的起止时刻** ⇒ 那是在改数据
        assertEquals(1, fed.size)
        assertEquals(3, fed.single().xs.size)
        assertEquals(listOf(70.0, 72.0, 74.0), fed.single().ys)
    }
}
