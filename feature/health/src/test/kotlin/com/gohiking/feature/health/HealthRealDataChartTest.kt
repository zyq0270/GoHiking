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
 * **真机数据回归**（2026-11-19；所有者反馈：「**派生量（步数 / 活动距离 / 活动卡路里）没有曲线**」）。
 *
 * ## ⚠ 这份夹具是**真机落库后拉全量 `db` + `wal` 复核过的**
 *
 * 2026-11-19 当天的**窗口行**（30 分钟窗口；`windowStartMs` / `windowEndMs` 非空）：
 *
 * | 指标 | 窗口（时刻 → 值） | 当天合计 |
 * |---|---|---|
 * | 步数 | 11:00→25 / 12:30→48 / 15:00→34 / 15:30→28 / 16:00→116 / 16:30→265 / 17:00→11 | **527 步** |
 * | 活动距离 | 11:00→21 / 12:30→38 / 15:00→29 / 15:30→29 / 16:00→90 / 16:30→199 / 17:00→11 | **417 米** |
 * | 活动卡路里 | 11:00→0.51 / 12:30→1.02 / 15:00→1.45 / 15:30→5.43 / 16:00→4.72 / 16:30→8.57 / 17:00→5.08 | **26.8 千卡** |
 * | 心率 | 00:00→85.125 / 00:30→94.0 / 10:30→80.4 / 11:00→76.08 / … / 17:30→76.9（**17 个**窗口） | — |
 * | 血氧 | 00:00 / 00:30 / 10:30 / … / 17:00（**16 个**窗口） | — |
 *
 * ⚠ 另有 **75 行「老原始行」**（`windowStartMs` 为 NULL、时间戳 = 分钟头；`value` = **会话累计值**）
 * + **本次会话的实时缓冲**（分钟级**会话累计值**）⇒ 两者都会进 `group.samples`。
 *
 * ## ⭐ 本类钉死的三件事（PRD `F-WEAR-44` ⑨⑩）
 *
 * 1. **窗口行不许被实时分钟行顶掉**（同一分钟头撞键 ⇒ 窗口行被会话累计值顶替
 *    ⇒ 当天合计变小、曲线取不到窗口行）；
 * 2. **可累加类的曲线 = 当天累计**，且**最后一点 = 行上那个「当天合计」**（逐位相等）；
 * 3. **率值类不累计**（心率仍是窗口均值曲线）。
 *
 * ## ⚠ 夹具里**血氧的值**是占位
 *
 * 所有者给的是「SPO2 **16 个窗口**」（没给具体值）⇒ 这里用**形态正确**的值占位
 * （窗口数 / 时刻 / 口径都对）⇒ 断言只依赖**结构**（点数 / 段数），不依赖具体数值。
 */
class HealthRealDataChartTest {

    /** 2026-11-19 当天 00:00（本地时区）的毫秒。 */
    private val dayStart: Long = LocalDate.of(2026, 11, 19)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private val oneMinute = 60_000L
    private val halfHour = 30 * oneMinute

    /** 推不出窗口长度时的兜底步长（与界面同一套：1 分钟）。 */
    private val fallbackStepMs = oneMinute

    /** 距零点的分钟数 → 毫秒。 */
    private fun at(minuteOfDay: Int): Long = dayStart + minuteOfDay * oneMinute

    /** 时:分 → 距零点的分钟数。 */
    private fun hm(hour: Int, minute: Int): Int = hour * 60 + minute

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /** 一条**窗口行**（落库的聚合行；`value` = 窗口增量 / 窗口均值）。 */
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

    /** 一条**原始行**（老版本落下的 / 实时缓冲里的；`value` = **会话累计值**）。 */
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

    /** 派生量那 7 个窗口的起点（11:00 / 12:30 / 15:00 / 15:30 / 16:00 / 16:30 / 17:00）。 */
    private val derivedWindowMinutes = listOf(
        hm(11, 0), hm(12, 30), hm(15, 0), hm(15, 30), hm(16, 0), hm(16, 30), hm(17, 0),
    )

    /** 真机库里的**步数窗口行**（增量；当天合计 **527**）。 */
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

    /**
     * **75 行「老原始行」**（老版本落下的；窗口列为 NULL；`value` = 会话累计值）。
     *
     * ⚠ 落在 05:00~06:14（**不与**派生量的窗口起点撞键）⇒ 专门验「原始行不参与合计、不进曲线」。
     */
    private val legacyRawRows: List<HealthSample> = (0 until 75).map { index ->
        rawRow(HealthCapability.STEPS, at(hm(5, 0) + index), 1000.0 + index)
    }

    /**
     * **实时缓冲的分钟行**（本次会话拉回来的；`value` = **会话累计值**）。
     *
     * @param skipMinutes 要**跳过**的分钟（⇒ 模拟「实时缓冲里没有窗口起点那一分钟」）。
     * @param includeWindowStarts true ⇒ **包含**窗口起点那一分钟（⇒ 模拟**撞键**）。
     */
    private fun liveMinuteRows(
        capability: HealthCapability,
        fromMinute: Int,
        toMinute: Int,
        startValue: Double,
        perMinute: Double,
        skipMinutes: Set<Int> = emptySet(),
    ): List<HealthSample> = (fromMinute..toMinute)
        .filter { it !in skipMinutes }
        .map { minute ->
            rawRow(capability, at(minute), startValue + (minute - fromMinute) * perMinute)
        }

    /**
     * **库里那一批**（= 真机落库后的样子）。
     */
    private fun storedSamples(): Map<HealthCapability, List<HealthSample>> = mapOf(
        HealthCapability.STEPS to
            stepsWindows.map { (minute, value) -> windowRow(HealthCapability.STEPS, at(minute), value) } +
            legacyRawRows,
        HealthCapability.DISTANCE to
            distanceWindows.map { (minute, value) ->
                windowRow(HealthCapability.DISTANCE, at(minute), value)
            },
        HealthCapability.CALORIES to
            caloriesWindows.map { (minute, value) ->
                windowRow(HealthCapability.CALORIES, at(minute), value)
            },
        HealthCapability.HEART_RATE to
            heartRateWindows.map { (minute, value) ->
                windowRow(HealthCapability.HEART_RATE, at(minute), value)
            },
        HealthCapability.SPO2 to
            spo2Windows.map { (minute, value) ->
                windowRow(HealthCapability.SPO2, at(minute), value)
            },
    )

    /**
     * **本次会话的实时缓冲**（分钟级会话累计值）。
     *
     * @param includeWindowStarts true ⇒ 分钟行**包含**派生量那 7 个窗口的起点
     *   ⇒ ⇒ 与落库的窗口行**撞键**（同一分钟头）⇒ 验「窗口行不许被顶掉」。
     */
    private fun liveSamples(includeWindowStarts: Boolean): Map<HealthCapability, List<HealthSample>> {
        val skip = if (includeWindowStarts) emptySet() else derivedWindowMinutes.toSet()
        return mapOf(
            HealthCapability.STEPS to liveMinuteRows(
                capability = HealthCapability.STEPS,
                fromMinute = hm(9, 0),
                toMinute = hm(17, 59),
                startValue = 1200.0,
                perMinute = 3.0,
                skipMinutes = skip,
            ),
            HealthCapability.DISTANCE to liveMinuteRows(
                capability = HealthCapability.DISTANCE,
                fromMinute = hm(9, 0),
                toMinute = hm(17, 59),
                startValue = 300.0,
                perMinute = 1.0,
                skipMinutes = skip,
            ),
            HealthCapability.CALORIES to liveMinuteRows(
                capability = HealthCapability.CALORIES,
                fromMinute = hm(9, 0),
                toMinute = hm(17, 59),
                startValue = 20.0,
                perMinute = 0.1,
                skipMinutes = skip,
            ),
        )
    }

    /** 跑完整条管线：`buildDayGroups` → 取 2026-11-19 那一组。 */
    private fun dayGroup(includeWindowStarts: Boolean): HealthDayGroup {
        val groups = buildDayGroups(
            stored = storedSamples(),
            live = liveSamples(includeWindowStarts),
        )
        assertEquals("只有 2026-11-19 这一组", 1, groups.size)
        assertEquals(LocalDate.of(2026, 11, 19), groups[0].day)
        return groups[0]
    }

    /** 该指标那天的曲线包（步长 = 落库行的窗口长度）。 */
    private fun bundleOf(
        group: HealthDayGroup,
        capability: HealthCapability,
        metric: MetricClass,
    ): HealthChartBundle {
        val samples = group.samples[capability].orEmpty()
        // ⚠ 与界面同一套兜底：推不出窗口长度 ⇒ 按分钟兜底（老版本留下的原始行）
        val stepMs = chartStepMsOf(samples) ?: fallbackStepMs
        return buildChartBundle(samples = samples, metric = metric, stepMs = stepMs)
    }

    // ————————————————————————————————— 断言 —————————————————————————————————

    @Test
    fun `步长取落库行的窗口长度 30 分钟`() {
        val group = dayGroup(includeWindowStarts = false)

        val steps = group.samples.getValue(HealthCapability.STEPS)
        assertEquals("步长 = 30 分钟窗口", halfHour, chartStepMsOf(steps))
    }

    @Test
    fun `当天合计等于库里那 527 步`() {
        val group = dayGroup(includeWindowStarts = false)

        val total = dayTotalOf(group.samples.getValue(HealthCapability.STEPS))

        assertEquals(527.0, requireNotNull(total), 1e-9)
    }

    @Test
    fun `窗口行不被实时分钟行顶掉`() {
        // ⚠⚠ 真机隐患：窗口行的时刻 = **窗口起点**，实时分钟行的时刻 = **那一分钟的分钟头**
        //   ⇒ 同一分钟**完全相同** ⇒ 「后到的覆盖先到的」会让实时分钟行顶掉窗口行
        //   ⇒ 那个窗口就从落库口径里消失 ⇒ 当天合计变小、曲线取不到窗口行。
        val group = dayGroup(includeWindowStarts = true)

        val steps = group.samples.getValue(HealthCapability.STEPS)
        val windowRows = windowRowsOf(steps)

        assertEquals("7 个窗口行一个都不能少", 7, windowRows.size)
        assertEquals(
            "当天合计必须还是 527（不被实时分钟行顶成别的数）",
            527.0,
            requireNotNull(dayTotalOf(steps)),
            1e-9,
        )
    }

    @Test
    fun `撞键与否结果一致`() {
        // ⚠ 实时缓冲里有没有窗口起点那一分钟，**不该**影响结果
        val withCollision = dayGroup(includeWindowStarts = true)
        val withoutCollision = dayGroup(includeWindowStarts = false)

        val a = bundleOf(withCollision, HealthCapability.STEPS, MetricClass.STEPS)
        val b = bundleOf(withoutCollision, HealthCapability.STEPS, MetricClass.STEPS)

        assertEquals(a.points, b.points)
        assertEquals(a.windowRowCount, b.windowRowCount)
        assertEquals(a.fedRowCount, b.fedRowCount)
    }

    @Test
    fun `累计曲线最后一点等于当天合计`() {
        val group = dayGroup(includeWindowStarts = false)

        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)
        val total = requireNotNull(dayTotalOf(group.samples.getValue(HealthCapability.STEPS)))

        // ⚠⚠ 界面内部必须自洽：同一个数在两处出现必须**逐位相等**
        assertEquals(total, requireNotNull(bundle.points.last { it.value != null }.value), 0.0)
        assertEquals(527.0, requireNotNull(bundle.points.last { it.value != null }.value), 1e-9)
    }

    @Test
    fun `累计曲线是当天累计 不是每窗口增量`() {
        val group = dayGroup(includeWindowStarts = false)

        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)
        val values = bundle.points.filter { it.value != null }.map { requireNotNull(it.value) }

        // ⚠ 25 → 73 → 107 → 135 → 251 → 516 → 527（**累计**）
        //   ⇒ 若画的是「每窗口增量」⇒ 会是 25 / 48 / 34 / 28 / 116 / 265 / 11
        assertEquals(
            listOf(25.0, 73.0, 107.0, 135.0, 251.0, 516.0, 527.0),
            values,
        )
    }

    @Test
    fun `累计曲线有七个工作点 碎成三段`() {
        val group = dayGroup(includeWindowStarts = false)

        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)

        assertEquals(7, bundle.valuePointCount)
        // ⚠⚠ **碎成 3 段、其中 2 段只有 1 个点** ⇒ 一个点画不出线
        //   ⇒ 这就是「派生量没有曲线」的形态（PRD `F-WEAR-44` ⑩ 记录的真机现象）。
        assertEquals(3, bundle.segmentCount)
        assertEquals(
            listOf(1, 1, 5),
            bundle.points.splitAtGaps().map { it.size },
        )
    }

    @Test
    fun `缺测时段仍然断线 不插值`() {
        val group = dayGroup(includeWindowStarts = false)

        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)
        val nulls = bundle.points.count { it.value == null }

        // ⚠ 11:00~17:00 之间有 6 个空档（13 个格子、7 个有值）⇒ 缺口必须是 null
        assertEquals(6, nulls)
    }

    @Test
    fun `心率不累计 仍是窗口均值曲线`() {
        val group = dayGroup(includeWindowStarts = false)

        val bundle = bundleOf(group, HealthCapability.HEART_RATE, MetricClass.HEART_RATE)
        val values = bundle.points.filter { it.value != null }.map { requireNotNull(it.value) }

        // ⚠ 率值类**不累计** ⇒ 最后一点 = 最后一个窗口的**均值**（76.9），不是累加和
        assertEquals(76.9, values.last(), 1e-9)
        assertEquals(17, values.size)
        // ⚠ 心率的窗口是**连着的**（10:30~17:30 连续）⇒ 两段（00:00~00:30 一段 + 后面一大段）
        assertEquals(2, bundle.segmentCount)
        assertEquals(listOf(2, 15), bundle.points.splitAtGaps().map { it.size })
    }

    @Test
    fun `活动距离与活动卡路里走同一套累计口径`() {
        val group = dayGroup(includeWindowStarts = false)

        val distance = bundleOf(group, HealthCapability.DISTANCE, MetricClass.DISTANCE)
        val calories = bundleOf(group, HealthCapability.CALORIES, MetricClass.CALORIES)

        assertEquals(417.0, requireNotNull(distance.points.last { it.value != null }.value), 1e-9)
        assertEquals(26.78, requireNotNull(calories.points.last { it.value != null }.value), 1e-9)
        assertEquals(7, distance.valuePointCount)
        assertEquals(7, calories.valuePointCount)
    }

    @Test
    fun `健康页那几行的数值与曲线最后一点一致`() {
        val group = dayGroup(includeWindowStarts = false)

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(stepsUnit = "步", distanceUnit = "米", caloriesUnit = "千卡"),
        )
        val steps = entries.single { it.metric == MetricClass.STEPS }
        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)

        // ⚠⚠ 行上写「527 步」、曲线最后一点也必须是 527 ⇒ 同一个数，两处相等
        assertEquals("527", steps.value)
        assertEquals(527.0, requireNotNull(bundle.points.last { it.value != null }.value), 1e-9)
    }

    @Test
    fun `老原始行不参与合计也不进曲线`() {
        val group = dayGroup(includeWindowStarts = false)

        val steps = group.samples.getValue(HealthCapability.STEPS)
        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)

        // ⚠ 75 行老原始行（会话累计值 1000~1074）**一条都不许**进合计 / 进曲线
        assertEquals(527.0, requireNotNull(dayTotalOf(steps)), 1e-9)
        assertEquals(7, bundle.fedRowCount)
        assertTrue(
            "曲线里不许出现会话累计值",
            bundle.points.none { it.value != null && requireNotNull(it.value) > 1000.0 },
        )
    }

    @Test
    fun `诊断行说清窗口行 点 段 步长`() {
        val group = dayGroup(includeWindowStarts = false)

        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)

        assertEquals(
            "指标=STEPS 窗口行=7 喂图行=7 点=7 段=3 步长=1800000ms 单点段=2",
            bundle.diagnosticLine(),
        )
    }

    @Test
    fun `只有原始行的那天 派生量不给值也不画曲线`() {
        // ⚠ 老版本留下的原始行 = 会话累计值 ⇒ 累加起来 = 「累计值之和」⇒ 完全错
        //   ⇒ 既不给当天合计，也不画累计曲线（宁可不画，也不画一个错的）。
        val groups = buildDayGroups(
            stored = mapOf(
                HealthCapability.STEPS to legacyRawRows,
            ),
            live = emptyMap(),
        )

        val group = groups.single()
        assertNull(dayTotalOf(group.samples.getValue(HealthCapability.STEPS)))

        val bundle = bundleOf(group, HealthCapability.STEPS, MetricClass.STEPS)
        assertTrue("没有窗口行 ⇒ 不画曲线", bundle.points.isEmpty())
        assertEquals(0, bundle.valuePointCount)
    }
}
