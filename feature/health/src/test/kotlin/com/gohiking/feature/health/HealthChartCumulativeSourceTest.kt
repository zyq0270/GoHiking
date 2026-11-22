package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * **画布层的累计曲线：按「每个窗口选一行」喂数据 + 来源切换处切段、每段用该来源色**
 * （PRD `F-WEAR-44` ⑰ 的**画布层**）。
 *
 * ## ⚠⚠⚠ 这条 lane 改的是**画布层**（口径层在 `HealthWindowSelection.kt`，已落地）
 *
 * - **口径层**（只读不改）：[selectedWindowRowsOf]（每个 `windowStartMs` 只留**最新落库**那条
 *   ⇒ 时间升序 ⇒ 每行带自己的来源）、[dayTotalOf]（合计 = Σ 选中行）、
 *   [cumulativeChartSeriesOf]（口径层的累计曲线）。
 * - ⚠⚠ **画布层**（本 lane 改）：`chartSourceCumulativePointsOf`（喂数据）
 *   + `gridOf`（每个格子的来源 = **该格子实际取到的那一行**）。
 *
 * ## ⭐ 这份测试钉死的十件事
 *
 * 1. **同一窗口两个来源** ⇒ 只取**最新落库**那条 ⇒ 合计**不双倍**；
 * 2. ⚠ **上午只有手表行的窗口** ⇒ **照常计入**（真机：上午手表 116 + 下午融合源）；
 * 3. ⚠⚠ **累计曲线末点 == [dayTotalOf]**（**逐位相等** ⇒ 界面内部自洽）；
 * 4. ⚠ **每个点带自己的来源**（上午段 = 手表、下午段 = 融合源）；
 * 5. ⚠ **来源切换 ⇒ 切段 ⇒ 两段不同色**（两条线、两个 `sourceId`）；
 * 6. ⚠ **图例里两个来源都在**；
 * 7. ⚠ **率值类不受影响**（心率仍是每源一条**窗口均值**线、**不累计**）；
 * 8. ⚠ **单来源时逐位不变**（老行为回归）；
 * 9. ⚠ **反向验证**（改回「只算生效来源」/ 把格子的来源写回常量 ⇒ 这些断言必须失败）；
 * 10. ⚠ **既有红线不许破**：缺测断线（绝不插值）、单点段丢弃、域裁剪。
 */
class HealthChartCumulativeSourceTest {

    // ————————————————————————————————————————————————————————————————————————————
    // 夹具
    // ———————————————————————————————————————————————————————————————————————————-

    /** 2026-11-19 当天 00:00（本地时区）的毫秒（= 真机验收那天）。 */
    private val dayStart: Long = LocalDate.of(2026, 11, 19)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    /** 该天 23:59:59.999（= 域的右端；历史天的右端**不是「现在」**）。 */
    private val dayEnd: Long = dayStart + 24 * 60 * 60_000L - 1L

    private val oneMinute = 60_000L

    /** 落库的窗口行粒度（半小时）。 */
    private val halfHour = 30 * oneMinute

    /** 时:分 → 距零点的分钟数。 */
    private fun hm(hour: Int, minute: Int): Int = hour * 60 + minute

    /** 距零点的分钟数 → 毫秒。 */
    private fun at(minuteOfDay: Int): Long = dayStart + minuteOfDay * oneMinute

    /** 真机库里的**手表**来源标识。 */
    private val watchSourceId = "WEARABLE|huawei-watch|c71dcbfe-e54c-33c6-81ea-e9c97b966fd4|steps"

    /** **融合源**（多源取中位数 / 取最大值 ⇒ 自成一个来源）。 */
    private val fusedSourceId = "FUSED|fused||median"

    /**
     * 一条**窗口行**（落库的聚合行；`value` = **窗口增量**）。
     *
     * ⚠⚠ `measuredAtMs` / `receivedAtMs` / `windowStartMs` **都等于窗口起点**
     * （仲裁出口的形态）⇒ 「最新落库」只能靠**列表顺序**判定（见 [selectedWindowRowsOf]）。
     */
    private fun windowRow(
        atMs: Long,
        value: Double,
        capability: HealthCapability = HealthCapability.STEPS,
        sourceId: String = watchSourceId,
        sourceName: String? = "HUAWEI WATCH GT 3 Pro-02D",
        windowMs: Long = halfHour,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = sourceName,
        windowStartMs = atMs,
        windowEndMs = atMs + windowMs,
        sampleCount = 30,
    )

    /** 一条**原始行**（老版本落下的；`value` = **会话累计值**；**没有窗口**）。 */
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
        sourceId = watchSourceId,
        sourceName = "HUAWEI WATCH GT 3 Pro-02D",
    )

    /**
     * ⚠⚠ **真机形态 A：同一个窗口、两个来源**（2026-11-19 18:00）。
     *
     * - **手表**（落库在前）⇒ 301.0；
     * - **融合源**（落库在后）⇒ 150.5。
     *
     * ⇒ 「每个窗口选一行」⇒ **融合源那条赢** ⇒ 这一格只算 **150.5**（**不是** 451.5）。
     */
    private val sameWindowTwoSources: List<HealthSample> = listOf(
        windowRow(atMs = at(hm(18, 0)), value = 301.0, sourceId = watchSourceId),
        windowRow(
            atMs = at(hm(18, 0)),
            value = 150.5,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
    )

    /**
     * ⚠⚠ **真机形态 B：上午手表 + 下午融合源**（用户中途把步数策略换了）。
     *
     * - **上午（手表）**：09:00 → 50.0、09:30 → 66.0 ⇒ **两段之和 = 116**；
     * - **下午（融合源）**：15:00 → 150.5、15:30 → 100.0。
     *
     * ⇒ 合计 = **116 + 250.5 = 366.5**（⚠⚠ **不是**「只算下午」的 250.5）。
     */
    private val mixedDay: List<HealthSample> = listOf(
        windowRow(atMs = at(hm(9, 0)), value = 50.0, sourceId = watchSourceId),
        windowRow(atMs = at(hm(9, 30)), value = 66.0, sourceId = watchSourceId),
        windowRow(
            atMs = at(hm(15, 0)),
            value = 150.5,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
        windowRow(
            atMs = at(hm(15, 30)),
            value = 100.0,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
    )

    /** ⚠ **上午那两行的和**（= 116；独立算式 ⇒ 不抄实现）。 */
    private val morningSum: Double = listOf(50.0, 66.0).fold(0.0) { acc, v -> acc + v }

    /** ⚠ **下午那两行的和**（= 250.5；独立算式）。 */
    private val afternoonSum: Double = listOf(150.5, 100.0).fold(0.0) { acc, v -> acc + v }

    // ————————————————————————————————————————————————————————————————————————————
    // ① 同一窗口两个来源 ⇒ 只取最新落库那条 ⇒ 不双倍
    // ———————————————————————————————————————————————————————————————————————————-

    @Test
    fun `同一窗口两个来源 只取最新落库那条 合计不双倍`() {
        val total = requireNotNull(dayTotalOf(sameWindowTwoSources))

        // ⚠⚠ **不是两行之和**（301.0 + 150.5 = 451.5）⇒ 同一个窗口**只算一行**
        assertEquals(150.5, total, 0.0)
        assertNotEquals(
            "⚠⚠ 绝不能把同一个窗口的两行都算进去（那就是双倍）",
            451.5,
            total,
            0.0,
        )
    }

    @Test
    fun `同一窗口两个来源 曲线末点也是那一条 不是两行之和`() {
        val total = requireNotNull(dayTotalOf(sameWindowTwoSources))
        val points = chartSourceCumulativePointsOf(sameWindowTwoSources, halfHour)
        val last = requireNotNull(points.last { it.value != null }.value)

        assertEquals(total, last, 0.0)
        assertNotEquals("⚠⚠ 曲线末点也不能是双倍", 451.5, last, 0.0)
    }

    @Test
    fun `同一窗口两个来源 赢的那条带着自己的来源`() {
        val points = chartSourceCumulativePointsOf(sameWindowTwoSources, halfHour)

        assertEquals(
            "⚠⚠ 赢的那条 = 后落库的融合源",
            listOf(fusedSourceId),
            points.filter { it.value != null }.map { it.sourceId },
        )
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ② 上午只有手表行的窗口 ⇒ 照常计入
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `上午只有手表行的窗口 照常计入 合计是上午加下午`() {
        val total = requireNotNull(dayTotalOf(mixedDay))

        // ⚠⚠ **上午的手表行不丢**（真机：116 而不是 58）
        assertEquals(366.5, total, 0.0)
        assertNotEquals(
            "⚠⚠ 绝不能只算下午那一段（旧口径就是这么把上午丢掉的）",
            afternoonSum,
            total,
            0.0,
        )
        assertEquals("上午 116", morningSum, total - afternoonSum, 0.0)
    }

    @Test
    fun `累计曲线末点等于当天合计 逐位相等`() {
        val total = requireNotNull(dayTotalOf(mixedDay))
        val last = chartSourceCumulativePointsOf(mixedDay, halfHour)
            .last { it.value != null }
            .value.let { requireNotNull(it) }

        // ⚠⚠ **逐位相等**（不是「约等于」）⇒ 界面上同一个数出现两处必须完全一样
        assertEquals(total, last, 0.0)
        assertEquals(366.5, last, 0.0)
    }

    @Test
    fun `小数累加也逐位相等 跨源也一样`() {
        // ⚠ 浮点加法不满足结合律 ⇒ 求和顺序必须一样 ⇒ 这里用**不能被整除**的小数盯死
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 0.51, sourceId = watchSourceId),
            windowRow(atMs = at(hm(9, 30)), value = 1.02, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(15, 0)),
                value = 5.43,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
            windowRow(
                atMs = at(hm(15, 30)),
                value = 8.57,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        val total = requireNotNull(dayTotalOf(rows))
        val last = requireNotNull(chartSourceCumulativePointsOf(rows, halfHour).last { it.value != null }.value)

        assertEquals(total, last, 0.0)
        assertEquals(15.53, total, 1e-9)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ③ 每个点带自己的来源（来源切换处 ⇒ 下一段换来源）
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `每个点带自己的来源 上午是手表 下午是融合源`() {
        val points = chartSourceCumulativePointsOf(mixedDay, halfHour)

        val morning = points.first { it.timestampMs == at(hm(9, 0)) }
        val afternoon = points.first { it.timestampMs == at(hm(15, 0)) }

        assertEquals("上午那一格 = 手表", watchSourceId, morning.sourceId)
        assertEquals("下午那一格 = 融合源", fusedSourceId, afternoon.sourceId)
        // ⚠⚠ **格子的来源不是常量**（旧实现整条曲线一个来源 ⇒ 切换处不会变色）
        assertEquals(
            "⚠⚠ 两个来源都必须在点上出现",
            setOf(watchSourceId, fusedSourceId),
            points.filter { it.value != null }.map { it.sourceId }.toSet(),
        )
    }

    @Test
    fun `累计值本身跨源连续 上午累加到下午`() {
        val points = chartSourceCumulativePointsOf(mixedDay, halfHour)

        assertEquals(50.0, requireNotNull(points.first { it.value != null }.value), 0.0)
        assertEquals(116.0, requireNotNull(points.first { it.timestampMs == at(hm(9, 30)) }.value), 0.0)
        assertEquals(266.5, requireNotNull(points.first { it.timestampMs == at(hm(15, 0)) }.value), 0.0)
        assertEquals(366.5, requireNotNull(points.last { it.value != null }.value), 0.0)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ④ 来源切换 ⇒ 切段 ⇒ 两段不同色（两条线、两个来源）
    // ———————————————————————————————————————————————————————————————————————————-

    @Test
    fun `来源切换就切段 两条线两个来源`() {
        val lines = buildChartSourceLines(
            samples = mixedDay,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        assertEquals("⚠⚠ 两个来源 ⇒ 两条线", 2, lines.size)
        assertEquals(listOf(watchSourceId, fusedSourceId), lines.map { it.sourceId })
        // ⚠ 每一段都**只属于一个来源**（⇒ 颜色不会串）
        assertEquals("手表一段", 1, lines[0].series.size)
        assertEquals("融合源一段", 1, lines[1].series.size)
        assertEquals(2, lines[0].series.first().xs.size)
        assertEquals(2, lines[1].series.first().xs.size)
    }

    @Test
    fun `切段处两段不共享端点 中间断开一格`() {
        val lines = buildChartSourceLines(
            samples = mixedDay,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        val watchLast = lines[0].series.first().xs.last()
        val fusedFirst = lines[1].series.first().xs.first()

        // ⚠⚠ 前段止于自己的最后一点、后段起于自己的第一点 ⇒ **中间断开一格**（PRD ⑰「切段」）
        assertEquals(at(hm(9, 30)).toDouble(), watchLast, 0.0)
        assertEquals(at(hm(15, 0)).toDouble(), fusedFirst, 0.0)
        assertTrue(
            "⚠⚠ 两段之间必须断开（不许复制端点把它连上）",
            fusedFirst - watchLast > halfHour.toDouble(),
        )
    }

    @Test
    fun `图例里两个来源都在`() {
        val lines = buildChartSourceLines(
            samples = mixedDay,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        val legend = chartLegendLinesOf(lines)

        assertEquals("⚠⚠ 图例里两个来源都在", 2, legend.size)
        assertEquals(
            setOf(watchSourceId, fusedSourceId),
            legend.map { it.sourceId }.toSet(),
        )
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ⑤ 率值类不受影响（心率仍是每源一条窗口均值线、不累计）
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `率值类不受影响 心率仍是每源一条窗口均值线 不累计`() {
        val rows = listOf(
            windowRow(
                atMs = at(hm(9, 0)),
                value = 72.0,
                capability = HealthCapability.HEART_RATE,
                sourceId = watchSourceId,
            ),
            windowRow(
                atMs = at(hm(9, 30)),
                value = 74.0,
                capability = HealthCapability.HEART_RATE,
                sourceId = watchSourceId,
            ),
            windowRow(
                atMs = at(hm(15, 0)),
                value = 76.0,
                capability = HealthCapability.HEART_RATE,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
            windowRow(
                atMs = at(hm(15, 30)),
                value = 78.0,
                capability = HealthCapability.HEART_RATE,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.HEART_RATE,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        assertEquals("两个来源 ⇒ 两条线", 2, lines.size)
        // ⚠⚠ **不累计** ⇒ y 就是窗口均值本身（72 / 74，而不是 72 / 146）
        assertEquals(listOf(72.0, 74.0), lines[0].series.first().ys)
        assertEquals(listOf(76.0, 78.0), lines[1].series.first().ys)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ⑥ 单来源 ⇒ 逐位不变（老行为回归）
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `单来源时累计值逐位不变`() {
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 0.51),
            windowRow(atMs = at(hm(9, 30)), value = 1.02),
            windowRow(atMs = at(hm(10, 0)), value = 5.43),
            windowRow(atMs = at(hm(10, 30)), value = 8.57),
        )

        // ⚠ **旧行为**的独立算式（全部来源 = 全部行 ⇒ 单来源时就是这一批）
        val oldBehaviour = listOf(0.51, 1.02, 5.43, 8.57).fold(0.0) { acc, v -> acc + v }
        val points = chartSourceCumulativePointsOf(rows, halfHour)

        // ⚠ 累计值（用容差比：**浮点加法不满足结合律** ⇒ 0.51 + 1.02 + 5.43 + 8.57 ≠ 15.53 逐位）
        val values = points.mapNotNull { it.value }
        assertEquals(4, values.size)
        listOf(0.51, 1.53, 6.96, 15.53).forEachIndexed { index, expected ->
            assertEquals("第 ${index + 1} 个累计值", expected, values[index], 1e-9)
        }
        // ⚠⚠ 但「旧行为的末点」与「现在的末点」必须**逐位相等**（加法顺序不变）
        assertEquals(oldBehaviour, requireNotNull(points.last { it.value != null }.value), 0.0)
        assertEquals(oldBehaviour, requireNotNull(dayTotalOf(rows)), 0.0)
        assertEquals("只有一个来源", setOf(watchSourceId), points.map { it.sourceId }.toSet())
    }

    @Test
    fun `单来源时只有一条线`() {
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 25.0),
            windowRow(atMs = at(hm(9, 30)), value = 48.0),
            windowRow(atMs = at(hm(10, 0)), value = 34.0),
        )

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        assertEquals("一个来源 ⇒ 一条线", 1, lines.size)
        assertEquals(watchSourceId, lines.first().sourceId)
        assertEquals(1, lines.first().series.size)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ⑦ 既有红线不许破
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `缺测处仍然断线 不插值`() {
        // ⚠ 上午两格有数据、10:00~10:30 缺测、11:00 两格又有 ⇒ **断口**不许被抹平
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 50.0),
            windowRow(atMs = at(hm(9, 30)), value = 66.0),
            windowRow(atMs = at(hm(11, 0)), value = 10.0),
            windowRow(atMs = at(hm(11, 30)), value = 20.0),
        )

        val points = chartSourceCumulativePointsOf(rows, halfHour)
        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        // ⚠ 缺口那一格是 null（⇒ 断线）
        assertNull(points.first { it.timestampMs == at(hm(10, 0)) }.value)
        // ⚠ 同一个来源 ⇒ 仍然**一条线**，但**两段**（缺测处切开）
        assertEquals(1, lines.size)
        assertEquals("缺测处切成两段", 2, lines.first().series.size)
    }

    @Test
    fun `单点段照旧被丢掉`() {
        // ⚠ 两个孤立的窗口（中间各缺一整段）⇒ 每段只有 1 个点 ⇒ **画不出线** ⇒ 丢掉
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 50.0),
            windowRow(atMs = at(hm(11, 0)), value = 10.0),
        )

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        assertTrue("⚠⚠ 单点段必须被丢掉（Vico 一个点画不出线）", lines.isEmpty())
    }

    @Test
    fun `没有窗口行就不画累计曲线`() {
        val rows = listOf(
            rawRow(atMs = at(hm(9, 0)), value = 1000.0),
            rawRow(atMs = at(hm(9, 1)), value = 1500.0),
        )

        assertTrue(chartSourceCumulativePointsOf(rows, halfHour).isEmpty())
        assertTrue(
            buildChartSourceLines(
                samples = rows,
                metric = MetricClass.STEPS,
                stepMs = halfHour,
                domainStartMs = dayStart,
                domainEndMs = dayEnd,
            ).isEmpty(),
        )
    }

    @Test
    fun `域外的数据不许进曲线`() {
        // ⚠ 域只到 10:00 ⇒ 下午那两格（15:00 / 15:30）**必须被裁掉**
        val domainEnd = at(hm(10, 0))

        val lines = buildChartSourceLines(
            samples = mixedDay,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = domainEnd,
        )

        val allX = lines.flatMap { line -> line.series.flatMap { it.xs } }
        assertTrue("不许出现域外的时间", allX.all { it <= domainEnd })
        assertEquals(1, lines.size)
        assertEquals(watchSourceId, lines.first().sourceId)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ⑧ 步长：画布层用的步长必须与口径层一致（否则网格错位）
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `步长与口径层一致 网格不错位`() {
        // ⚠ 步长 = 该天该指标落库行里「占多数」的窗口长度（见 chartStepMsOf）
        val stepMs = requireNotNull(chartStepMsOf(mixedDay))

        assertEquals(halfHour, stepMs)

        val points = chartSourceCumulativePointsOf(mixedDay, stepMs)

        // ⚠⚠ 相邻两格的 x 差 = 步长（⇒ 网格没错位）
        points.zipWithNext().forEach { (left, right) ->
            assertEquals(
                "⚠⚠ 相邻两格必须正好差一个步长",
                stepMs,
                right.timestampMs - left.timestampMs,
            )
        }
        // ⚠⚠ 画布层的点与**口径层**的累计曲线**逐位一致**（同一批行、同一套铺网格口径）
        val bySpec = cumulativeChartSeriesOf(mixedDay, stepMs)
        assertEquals(
            bySpec.map { it.timestampMs },
            points.map { it.timestampMs },
        )
        assertEquals(
            bySpec.map { it.value },
            points.map { it.value },
        )
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ⑨ 反向验证（把实现改回旧口径 ⇒ 上面这些断言必须失败）
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `反向验证 只算生效来源会得到另一个数`() {
        // ⚠⚠ 这条断言是「反向验证」的**永久钉子**：
        //   若把 `chartSourceCumulativePointsOf` 改回「只算生效来源」（= 融合源那批行）
        //   ⇒ 上午的手表行被整个丢掉 ⇒ 曲线末点变成 250.5
        //   ⇒ 上面的「累计曲线末点等于当天合计」等断言**全部失败** ⇒ 改坏了立刻被抓住。
        val effectiveOnlySum = mixedDay
            .filter { it.sourceId == fusedSourceId }
            .fold(0.0) { acc, row -> acc + (row.value ?: 0.0) }

        assertNotEquals(
            "⚠⚠ 必须计入上午那批行（只算生效来源会得到 250.5）",
            effectiveOnlySum,
            requireNotNull(dayTotalOf(mixedDay)),
            0.0,
        )
        assertNotEquals(
            "⚠⚠ 曲线末点也必须计入上午那批行",
            effectiveOnlySum,
            requireNotNull(chartSourceCumulativePointsOf(mixedDay, halfHour).last { it.value != null }.value),
            0.0,
        )
    }

    @Test
    fun `反向验证 格子的来源不能是常量`() {
        // ⚠⚠ 若把 `gridOf` 的 `sourceId` 改回 `measured.first().sourceId`（**常量**）
        //   ⇒ 整条曲线的点都带**同一个**来源 ⇒ 下午那段不会变色、也不会切段
        //   ⇒ 下面这两条断言**必须失败** ⇒ 改坏了立刻被抓住。
        val points = chartSourceCumulativePointsOf(mixedDay, halfHour)

        assertNotEquals(
            "⚠⚠ 点的来源不能是常量（否则切换处不变色）",
            1,
            points.map { it.sourceId }.toSet().size,
        )
        assertNotEquals(
            "⚠⚠ 下午那一格不能还挂着上午的来源",
            watchSourceId,
            points.first { it.timestampMs == at(hm(15, 0)) }.sourceId,
        )
    }
}
