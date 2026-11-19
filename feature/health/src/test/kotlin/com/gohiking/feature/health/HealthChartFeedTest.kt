package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * **「喂给 Vico 的 x / y 序列」回归**（2026-11-19 真机症状：「健康页曲线横轴全塌」）。
 *
 * ## ⚠ 这份夹具是**真机落库后拉全量 `db` + `wal` 复核过的**
 *
 * 2026-11-19 当天的**窗口行**（30 分钟窗口）：
 *
 * | 指标 | 窗口（时刻 → 值） | 当天合计 |
 * |---|---|---|
 * | 步数 | 11:00→25 / 12:30→48 / 15:00→34 / 15:30→28 / 16:00→116 / 16:30→265 / 17:00→11 | **527 步** |
 * | 活动距离 | 11:00→21 / 12:30→38 / 15:00→29 / 15:30→29 / 16:00→90 / 16:30→199 / 17:00→11 | **417 米** |
 * | 活动卡路里 | 11:00→0.51 / 12:30→1.02 / 15:00→1.45 / 15:30→5.43 / 16:00→4.72 / 16:30→8.57 / 17:00→5.08 | **26.8 千卡** |
 * | 心率 | 00:00→85.125 / 00:30→94.0 / 10:30→80.4 / 11:00→76.08 / … / 17:30→76.9（**17 个**窗口） | — |
 * | 血氧 | 00:00 / 00:30 / 10:30 / … / 17:00（**16 个**窗口） | — |
 *
 * ## ⭐ 本类钉死的三件事
 *
 * 1. **喂给 Vico 的 x 必须是「时刻」且**互不相同**（**不能塌成同一个值**）
 *    ⇒ ⚠ `Double` 装 epoch 毫秒精度够（`Float` 才不够 —— 见 [HealthChartSeries] 的说明）；
 * 2. **所有段的 x 合起来的跨度 = 整天**
 *    ⇒ ⚠ **不是**只有第一段那一点点（那正是真机「横轴塌成一条平线」的形态）；
 * 3. **段数 = 缺测处切出来的段数**（每段一条线 ⇒ 一个图层里的多条 `series`）。
 */
class HealthChartFeedTest {

    /** 2026-11-19 当天 00:00（本地时区）的毫秒。 */
    private val dayStart: Long = LocalDate.of(2026, 11, 19)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private val oneMinute = 60_000L
    private val halfHour = 30 * oneMinute

    /** 距零点的分钟数 → 毫秒。 */
    private fun at(minuteOfDay: Int): Long = dayStart + minuteOfDay * oneMinute

    /** 时:分 → 距零点的分钟数。 */
    private fun hm(hour: Int, minute: Int): Int = hour * 60 + minute

    /** 一条**窗口行**（落库的聚合行）。 */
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

    /** 真机库里的**步数窗口行**（当天合计 **527**）。 */
    private val stepsWindows = listOf(
        hm(11, 0) to 25.0,
        hm(12, 30) to 48.0,
        hm(15, 0) to 34.0,
        hm(15, 30) to 28.0,
        hm(16, 0) to 116.0,
        hm(16, 30) to 265.0,
        hm(17, 0) to 11.0,
    )

    /** 真机库里的**活动距离窗口行**（当天合计 **417**）。 */
    private val distanceWindows = listOf(
        hm(11, 0) to 21.0,
        hm(12, 30) to 38.0,
        hm(15, 0) to 29.0,
        hm(15, 30) to 29.0,
        hm(16, 0) to 90.0,
        hm(16, 30) to 199.0,
        hm(17, 0) to 11.0,
    )

    /** 真机库里的**活动卡路里窗口行**（当天合计 **26.78** ⇒ 界面显示 26.8）。 */
    private val caloriesWindows = listOf(
        hm(11, 0) to 0.51,
        hm(12, 30) to 1.02,
        hm(15, 0) to 1.45,
        hm(15, 30) to 5.43,
        hm(16, 0) to 4.72,
        hm(16, 30) to 8.57,
        hm(17, 0) to 5.08,
    )

    /** 真机库里的**心率窗口行**（**17 个**；`value` = 窗口均值）。 */
    private val heartRateWindows = listOf(
        hm(0, 0) to 85.125,
        hm(0, 30) to 94.0,
        hm(10, 30) to 80.4,
        hm(11, 0) to 76.08,
        hm(11, 30) to 75.83,
        hm(12, 0) to 71.82,
        hm(12, 30) to 68.65,
        hm(13, 0) to 70.875,
        hm(13, 30) to 72.2,
        hm(14, 0) to 73.31,
        hm(14, 30) to 70.65,
        hm(15, 0) to 72.25,
        hm(15, 30) to 83.32,
        hm(16, 0) to 75.93,
        hm(16, 30) to 79.0,
        hm(17, 0) to 79.06,
        hm(17, 30) to 76.9,
    )

    /** 真机库里的**血氧窗口行**（**16 个**；值是占位，形态与真机一致）。 */
    private val spo2Windows = heartRateWindows.take(16).mapIndexed { index, pair ->
        pair.first to (96.0 + (index % 3))
    }

    /** 该指标的曲线包（步长 = 落库行的窗口长度）。 */
    private fun bundleOf(
        capability: HealthCapability,
        metric: MetricClass,
        windows: List<Pair<Int, Double>>,
    ): HealthChartBundle {
        val samples = windows.map { (minute, value) ->
            windowRow(capability, at(minute), value)
        }
        val stepMs = chartStepMsOf(samples) ?: oneMinute
        return buildChartBundle(samples = samples, metric = metric, stepMs = stepMs)
    }

    /** 把 epoch 毫秒格式化成「HH:mm」（本地时区）。 */
    private fun hhmm(ms: Double): String =
        Instant.ofEpochMilli(ms.toLong()).atZone(ZoneId.systemDefault()).toString()
            .substring(11, 16)

    /** 打印「喂给 Vico 的 x / y 序列」（真机 logcat 对照用）。 */
    private fun dump(label: String, series: List<HealthChartSeries>) {
        println("==== $label ====")
        series.forEachIndexed { index, line ->
            println(
                "  第 ${index + 1} 段：x=[" +
                    line.xs.joinToString(", ") { hhmm(it) } +
                    "] y=[" + line.ys.joinToString(", ") + "]",
            )
        }
    }

    // ————————————————————————————————— 断言 —————————————————————————————————

    @Test
    fun `心率喂给 Vico 的 x 是时刻 互不相同 不塌成一个值`() {
        val bundle = bundleOf(HealthCapability.HEART_RATE, MetricClass.HEART_RATE, heartRateWindows)

        val series = chartSeriesOf(bundle.points)
        dump("心率（率值类 ⇒ 窗口均值曲线）", series)

        val allX = series.flatMap { it.xs }
        assertEquals("17 个有值的点", 17, allX.size)
        // ⚠⚠ **x 必须互不相同**（塌成一个值 ⇒ 横轴退化成一点 ⇒ 刻度全一样、线是平的）
        assertEquals("x 互不相同", allX.size, allX.toSet().size)
        // ⚠⚠ **Double 装 epoch 毫秒不丢精度**（`Float` 才丢 ⇒ 这也是「不加基准偏移」的依据）
        assertTrue(
            "x 必须还是原来的时刻（Double 不丢精度）",
            allX.all { it == it.toLong().toDouble() && it > 1.7e12 },
        )
    }

    @Test
    fun `心率的横轴跨度是整天 不是只有第一段`() {
        val bundle = bundleOf(HealthCapability.HEART_RATE, MetricClass.HEART_RATE, heartRateWindows)

        val series = chartSeriesOf(bundle.points)

        assertEquals("缺测处切成两段", 2, series.size)
        val allX = series.flatMap { it.xs }
        // ⚠⚠ **关键断言**：所有段的 x 合起来要覆盖 00:00 ~ 17:30
        //   ⇒ 只画第一段的话，横轴只剩 00:00~00:30（真机症状「横轴刻度全一样」）
        assertEquals("00:00", hhmm(allX.min()))
        assertEquals("17:30", hhmm(allX.max()))
        // ⚠ 第一段本身很短（00:00~00:30）⇒ **必须**靠后面的段把跨度撑开
        assertEquals(2, series[0].xs.size)
        assertEquals(15, series[1].xs.size)
    }

    @Test
    fun `血氧的横轴跨度是整天`() {
        val bundle = bundleOf(HealthCapability.SPO2, MetricClass.SPO2, spo2Windows)

        val series = chartSeriesOf(bundle.points)
        dump("血氧（率值类 ⇒ 窗口均值曲线）", series)

        val allX = series.flatMap { it.xs }
        assertEquals("00:00", hhmm(allX.min()))
        assertEquals("17:00", hhmm(allX.max()))
    }

    @Test
    fun `步数的横轴跨度是 11点到17点 不是只有 11点`() {
        val bundle = bundleOf(HealthCapability.STEPS, MetricClass.STEPS, stepsWindows)

        val series = chartSeriesOf(bundle.points)
        dump("步数（可累加类 ⇒ 当天累计曲线）", series)

        // ⚠⚠ 真机症状：「步数横轴只有『11:00』」⇒ 那是「只画第一段（第一段只有 1 个点）」的形态
        assertEquals("缺测处切成三段", 3, series.size)
        val allX = series.flatMap { it.xs }
        assertEquals("11:00", hhmm(allX.min()))
        assertEquals("17:00", hhmm(allX.max()))
        // ⚠ 第一段只有一个点（11:00）⇒ 画不出线；但**跨度**要靠后面的段撑开
        assertEquals(1, series[0].xs.size)
        assertEquals(5, series[2].xs.size)
    }

    @Test
    fun `活动距离与活动卡路里也各有三段`() {
        val distance = bundleOf(HealthCapability.DISTANCE, MetricClass.DISTANCE, distanceWindows)
        val calories = bundleOf(HealthCapability.CALORIES, MetricClass.CALORIES, caloriesWindows)

        val distanceSeries = chartSeriesOf(distance.points)
        val caloriesSeries = chartSeriesOf(calories.points)
        dump("活动距离（当天累计）", distanceSeries)
        dump("活动卡路里（当天累计）", caloriesSeries)

        assertEquals(3, distanceSeries.size)
        assertEquals(3, caloriesSeries.size)
        // ⚠⚠ **步数与活动距离是两个不同的能力** ⇒ x（时刻）一样，但 **y 必须是各自的数**
        //   ⇒ 真机上「两条图 y 轴完全一样」= 两条图喂了同一份数据（要靠这个断言钉住）
        assertEquals(distanceSeries.flatMap { it.xs }, caloriesSeries.flatMap { it.xs })
        assertEquals(
            "活动距离的 y 是米（不是步）",
            listOf(21.0),
            distanceSeries.first().ys,
        )
        assertEquals(
            "活动卡路里的 y 是千卡（不是步）",
            listOf(0.51),
            caloriesSeries.first().ys,
        )
        // ⚠⚠ **三个派生量的 y 必须互不相同**（真机症状：步数与活动距离的 y 轴一模一样）
        assertEquals(
            "步数 / 活动距离 / 活动卡路里 的 y 互不相同",
            3,
            listOf(
                bundleOf(HealthCapability.STEPS, MetricClass.STEPS, stepsWindows),
                distance,
                calories,
            ).map { chartSeriesOf(it.points).first().ys.first() }.toSet().size,
        )
    }

    @Test
    fun `没有点时不给 Vico 任何序列`() {
        assertTrue(chartSeriesOf(emptyList()).isEmpty())
    }
}
