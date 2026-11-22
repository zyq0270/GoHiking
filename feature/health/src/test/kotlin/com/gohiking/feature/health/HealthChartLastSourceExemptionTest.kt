package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * **「只贡献 1 个窗口」的末位来源：豁免「单点段」规则**（oracle 复审 2026-11-20 · M1）。
 *
 * ## ⚠⚠⚠ 这条测试钉死的六件事
 *
 * 1. ⚠⚠ **只贡献 1 个窗口**的来源（换策略 ⇒ 新来源只覆盖换策略之后的那几个窗口）
 *   ⇒ 它的那个**单点段被豁免**（保留）⇒ **图例里两个来源都在**；
 * 2. ⚠⚠ **可见曲线末点 == 当天合计**（`dayTotalOf`）⇒ 界面内部自洽（PRD `F-WEAR-44` ⑰）；
 * 3. ⚠⚠⚠ **别的来源的单点段照旧被丢**（⇒ [HealthChartDefaults.MIN_LINE_POINTS] 的语义**没被改松**）；
 * 4. ⚠⚠ **单来源的孤立单点段照旧被丢**（既有红线：一个点画不出线）；
 * 5. ⚠ **率值类不开这个豁免**（心率 / 血氧没有「当天合计」⇒ 不需要）；
 * 6. ⚠⚠ **两条路径产出的点逐位相同**（口径层 `cumulativeChartSeriesOf`
 *   与画布层 `chartSourceCumulativePointsOf` **共用同一份实现** ⇒ 不可能漂移）。
 *
 * ## ⚠ 反向验证（把豁免去掉 ⇒ 上面第 1、2 条断言**必须失败**）
 */
class HealthChartLastSourceExemptionTest {

    // ————————————————————————————————————————————————————————————————————————————
    // 夹具
    // ————————————————————————————————————————————————————————————————————————————

    /** 2026-11-19 当天 00:00（本地时区）的毫秒（= 真机验收那天）。 */
    private val dayStart: Long = LocalDate.of(2026, 11, 19)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    /** 该天 23:59:59.999（= 域的右端）。 */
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

    /**
     * **把线摊平成「(x, y)」**（= 喂给 Vico 的模型；⚠ **末点**就在这里）。
     */
    private fun flatOf(lines: List<HealthChartSourceLine>): List<Pair<Double, Double>> =
        lines.flatMap { line -> line.series.flatMap { series -> series.xs.zip(series.ys) } }

    // ————————————————————————————————————————————————————————————————————————————
    // ① 只贡献 1 个窗口的末位来源 ⇒ 豁免 ⇒ 图例里两个来源都在 + 末点 = 合计
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `只贡献一个窗口的末位来源 单点段被豁免 图例里两个来源都在`() {
        // ⚠⚠ 真机形态：**上午 5 个窗口是手表**、**最后一个窗口换成了融合源**
        //   ⇒ 融合源**只贡献 1 个窗口** ⇒ 它的段**只有 1 个点** ⇒ 画不出线
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 10.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(9, 30)), value = 20.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(10, 0)), value = 30.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(10, 30)), value = 40.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(11, 0)), value = 50.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(11, 30)),
                value = 7.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        // ⚠⚠⚠ **融合源不许整段消失**（否则图上没有、图例里也没有）
        assertEquals("⚠⚠ 两个来源都要在", 2, lines.size)
        assertEquals(
            listOf(watchSourceId, fusedSourceId),
            lines.map { it.sourceId },
        )
        // ⚠ 融合源那一段**只有 1 个点**（⇒ Vico 画不出线 ⇒ 但它**在模型里**、**在图例里**）
        assertEquals("融合源那一段只有一个点", 1, lines[1].series.size)
        assertEquals(1, lines[1].series.first().xs.size)
        // ⚠⚠ **图例里两个来源都在**（图例由这些线派生 ⇒ 自动就有）
        val legend = chartLegendLinesOf(lines)
        assertEquals("⚠⚠ 图例里两个来源都在", 2, legend.size)
        assertEquals(setOf(watchSourceId, fusedSourceId), legend.map { it.sourceId }.toSet())
    }

    @Test
    fun `只贡献一个窗口的末位来源 可见曲线末点等于当天合计`() {
        // ⚠⚠⚠ **界面层「合计 = 曲线末点」**（PRD `F-WEAR-44` ⑰）不许破
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 10.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(9, 30)), value = 20.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(10, 0)), value = 30.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(10, 30)), value = 40.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(11, 0)), value = 50.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(11, 30)),
                value = 7.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )
        val total = requireNotNull(dayTotalOf(rows))

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )
        val flat = flatOf(lines)
        val lastPoint = requireNotNull(flat.maxByOrNull { it.first })

        // ⚠⚠⚠ **末点的 y = 当天合计**（逐位相等 ⇒ 界面上同一个数出现两处必须完全一样）
        assertEquals("⚠⚠ 可见曲线末点必须等于当天合计", total, lastPoint.second, 0.0)
        assertEquals(157.0, total, 0.0)
        // ⚠⚠⚠ **反向验证**：**没有豁免**的话，可见末点会是「上午那段的末点」（150）
        //   ⇒ 那就比合计少 7 ⇒ 界面自相矛盾 ⇒ 这条断言就是「豁免在起作用」的钉子
        val withoutExemption = lines.first().series.first().ys.last()
        assertNotEquals(
            "⚠⚠ 上午那段的末点不等于合计（= 豁免才有意义）",
            total,
            withoutExemption,
            0.0,
        )
        assertEquals(150.0, withoutExemption, 0.0)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ② 反向断言：别的来源的单点段照旧被丢
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `只贡献一个窗口但不是末位的来源 单点段照旧被丢掉`() {
        // ⚠⚠⚠ **反向断言**：豁免只给「末位」的那个来源
        //   ⇒ 中间那个只贡献 1 个窗口的来源 ⇒ **照旧整段消失**
        val rows = listOf(
            windowRow(atMs = at(hm(9, 0)), value = 10.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(9, 30)), value = 20.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(10, 0)),
                value = 7.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
            windowRow(atMs = at(hm(10, 30)), value = 30.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(11, 0)), value = 40.0, sourceId = watchSourceId),
            windowRow(atMs = at(hm(11, 30)), value = 50.0, sourceId = watchSourceId),
        )

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = dayEnd,
        )

        // ⚠⚠⚠ **中间那个来源不许被豁免**（⇒ [HealthChartDefaults.MIN_LINE_POINTS] 的语义**没被改松**）
        assertEquals("⚠⚠ 只有手表那一个来源", 1, lines.size)
        assertEquals(watchSourceId, lines.first().sourceId)
        assertTrue(
            "⚠⚠ 中间那个只贡献 1 个点的来源必须照旧被丢掉",
            lines.none { it.sourceId == fusedSourceId },
        )
    }

    @Test
    fun `单来源的孤立单点段照旧被丢掉`() {
        // ⚠⚠ **既有红线**：一个点画不出线 ⇒ 单点段照丢（Vico 2.1.4 的硬事实）
        //   ⚠ 这里是**同一个来源贡献了 2 个点**（只是彼此孤立）⇒ **不许**被豁免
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
    fun `率值类不开豁免 心率的单点来源照旧被丢掉`() {
        // ⚠ **率值类没有「当天合计」** ⇒ 不需要这个豁免
        //   ⇒ 也不该把一个**画不出来**的来源塞进图例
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
                atMs = at(hm(10, 0)),
                value = 76.0,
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

        assertEquals("⚠⚠ 率值类照旧：只有手表那条线", 1, lines.size)
        assertEquals(watchSourceId, lines.first().sourceId)
    }

    // ————————————————————————————————————————————————————————————————————————————
    // ③ 两条路径（口径层 / 画布层）产出的点**逐位相同**（m3-1：只剩一份实现）
    // ————————————————————————————————————————————————————————————————————————————

    @Test
    fun `两条路径产出的累计点逐位相同`() {
        // ⚠⚠ oracle 复审 m3-1：此前**两份实现**（各算一遍）⇒ 将来漂移就自相矛盾
        //   ⇒ 现在**只有一份实现** ⇒ 两条路径**必然**逐位相同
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

        val bySpec = cumulativeChartSeriesOf(rows, halfHour)
        val byCanvas = chartSourceCumulativePointsOf(rows, halfHour)

        assertEquals(
            "⚠⚠ 两条路径的时刻必须逐位相同",
            bySpec.map { it.timestampMs },
            byCanvas.map { it.timestampMs },
        )
        assertEquals(
            "⚠⚠ 两条路径的值必须逐位相同",
            bySpec.map { it.value },
            byCanvas.map { it.value },
        )
        // ⚠⚠ 末点 = 当天合计（逐位相等）
        assertEquals(requireNotNull(dayTotalOf(rows)), requireNotNull(bySpec.last { it.value != null }.value), 0.0)
        assertEquals(requireNotNull(dayTotalOf(rows)), requireNotNull(byCanvas.last { it.value != null }.value), 0.0)
    }
}
