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
 * **「生效来源」这套口径的现状** + **「当天合计 / 累计曲线」的新口径**（PRD `F-WEAR-44` ⑰）。
 *
 * ## ⚠⚠ 为什么这份测试改了（所有者 2026-11-19 原话裁定）
 *
 * > 「**(a) 保持「取最大」。** 但**为什么会不计入已有数据**？**已经落盘的数据直接读取就行啊**，
 * > **按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *
 * ⇒ 此前「当天合计」与「当天累计曲线」都只算「**生效来源**」（= 当天**最新一条**窗口行的来源）
 * ⇒ ⇒ 用户把步数策略从「取中位数」改成「取最大值」后，**当天上午那些手表来源的行被整个丢掉**
 * ⇒ ⇒ 合计变小（**真机：步数 58 而不是 116**）⇒ ⇒ **这不对**。
 * ⇒ ⇒ ⇒ **新口径**：**每个窗口选一行**（= `selectedWindowRowsOf`；最新落库那条赢）
 *   ⇒ ⇒ 上午的旧来源行**照常计入**（**不丢**）⇒ ⇒ 同一窗口**不双倍**。
 *
 * ## ⭐ 这份测试现在钉死的六件事
 *
 * 1. ⚠ **生效来源**这个概念**还在**（= 最新那条窗口行的来源；画布层按来源分段时仍要看它）
 *    ⇒ 但它**不再决定合计**；
 * 2. ⚠⚠ **当天合计 = 每个窗口选一行之后的和**（**上午的旧来源行照常计入**）；
 * 3. ⚠⚠ **累计曲线末点 = 当天合计**（**逐位相等** ⇒ 界面内部自洽）；
 * 4. ⚠ **单来源时与旧行为逐位相等**（浮点加法**顺序不变** ⇒ **零行为变化**）；
 * 5. ⚠ **没有窗口行 ⇒ 不给值 / 不画曲线**（既有口径不许被带坏）；
 * 6. ⚠ **率值类（心率 / 血氧）照旧**：每个来源各画一条**窗口均值**线（**不涉及求和** ⇒ 没有跨源问题）。
 *
 * ## ⚠ 画布层的累计曲线（`chartSourceCumulativePointsOf`）**由另一条 lane 改**
 *
 * ⚠ 画布层要按「来源切换处切段、每段用该来源色」⇒ 它的口径由**画布 lane**接着改
 * ⇒ ⇒ 本类里与画布层相关的断言**只保留与新口径不冲突的那些**（率值类 / 单来源 / 无窗口行）。
 */
class HealthEffectiveSourceTest {

    /** 2026-11-19 当天 00:00（本地时区）的毫秒。 */
    private val dayStart: Long = LocalDate.of(2026, 11, 19)
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private val oneMinute = 60_000L
    private val halfHour = 30 * oneMinute

    /** 时:分 → 距零点的分钟数。 */
    private fun hm(hour: Int, minute: Int): Int = hour * 60 + minute

    /** 距零点的分钟数 → 毫秒。 */
    private fun at(minuteOfDay: Int): Long = dayStart + minuteOfDay * oneMinute

    /** 真机库里的**手表**来源标识。 */
    private val watchSourceId = "WEARABLE|huawei-watch|c71dcbfe-e54c-33c6-81ea-e9c97b966fd4|steps"

    /** **融合源**（多源取中位数 ⇒ 自成一个来源；`core:wearable` 的 `FusedSource`）。 */
    private val fusedSourceId = "FUSED|fused||median"

    /**
     * 一条**窗口行**（落库的聚合行；`value` = **窗口增量**）。
     *
     * @param sourceId 来源标识（⚠ 默认**手表**；融合行要显式传 [fusedSourceId]）。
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

    /** 一条**原始行**（老版本落下的 / 实时缓冲里的；`value` = **会话累计值**；**没有窗口**）。 */
    private fun rawRow(
        atMs: Long,
        value: Double,
        capability: HealthCapability = HealthCapability.STEPS,
        sourceId: String = watchSourceId,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = "HUAWEI WATCH GT 3 Pro-02D",
    )

    /**
     * ⚠⚠ **多来源的那一天**（真机形态：用户中途把步数改成「多源取中位数」）。
     *
     * - **手表**（早）：11:00 → 25.0、12:30 → 48.0
     * - ⚠ **融合源**（晚，= 生效来源）：15:00 → 0.51、15:30 → 1.02、16:00 → 5.43
     */
    private val mixedSources: List<HealthSample> = listOf(
        windowRow(atMs = at(hm(11, 0)), value = 25.0),
        windowRow(atMs = at(hm(12, 30)), value = 48.0),
        windowRow(
            atMs = at(hm(15, 0)),
            value = 0.51,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
        windowRow(
            atMs = at(hm(15, 30)),
            value = 1.02,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
        windowRow(
            atMs = at(hm(16, 0)),
            value = 5.43,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
    )

    /** 融合源那三行的和（**生效来源**那批行）；⚠ 用 fold 算（加法顺序与实现一致 ⇒ 逐位可比）。 */
    private val fusedSum: Double = listOf(0.51, 1.02, 5.43).fold(0.0) { acc, v -> acc + v }

    /** ⚠ **新口径**：每个窗口选一行之后的和（= **全部窗口**都计入 ⇒ 上午的旧来源行**不丢**）。 */
    private val selectedSum: Double =
        listOf(25.0, 48.0, 0.51, 1.02, 5.43).fold(0.0) { acc, v -> acc + v }

    // ——————————————————————————————— 生效来源 ———————————————————————————————

    @Test
    fun `生效来源是最新那条窗口行的来源`() {
        assertEquals(
            "最新那条是融合源的 ⇒ 生效来源 = 融合源",
            fusedSourceId,
            effectiveSourceIdOf(mixedSources),
        )
    }

    @Test
    fun `最新那条来自手表时 生效来源就是手表`() {
        // ⚠ 反过来：手表的那行**更晚** ⇒ 生效来源 = 手表（不认「谁先出现」）
        val rows = listOf(
            windowRow(
                atMs = at(hm(15, 0)),
                value = 0.51,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
            windowRow(atMs = at(hm(16, 0)), value = 25.0),
        )

        assertEquals(watchSourceId, effectiveSourceIdOf(rows))
    }

    @Test
    fun `一个窗口行都没有就没有生效来源`() {
        assertNull(
            effectiveSourceIdOf(
                listOf(
                    rawRow(atMs = at(hm(9, 0)), value = 1000.0),
                    rawRow(atMs = at(hm(9, 1)), value = 1500.0),
                ),
            ),
        )
    }

    @Test
    fun `值为空的窗口行不参与生效来源的判定`() {
        // ⚠ 最新那条是**融合源**、但它**没有值**（设备没报这个量）
        //   ⇒ 它不参与任何求和 ⇒ 不能拿它当「生效来源」
        //   （否则当天合计会直接变成「无数据」⇒ 把一整天凭空清空）
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 25.0),
            windowRow(
                atMs = at(hm(12, 30)),
                value = 48.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ).copy(value = null),
        )

        assertEquals("取**最后一条有值的**窗口行", watchSourceId, effectiveSourceIdOf(rows))
        assertEquals("当天合计不能凭空变成「无数据」", 25.0, dayTotalOf(rows)!!, 0.0)
    }

    // ——————————————————————————————— 当天合计 ———————————————————————————————

    @Test
    fun `当天合计按每个窗口选一行 上午的旧来源行照常计入`() {
        val total = dayTotalOf(mixedSources)!!

        assertEquals(
            "⚠⚠ 每个窗口各选一行 ⇒ 五个窗口**全都**计入（上午的手表行不丢）",
            selectedSum,
            total,
            0.0,
        )
        assertNotEquals(
            "⚠⚠ 绝不能是「只算生效来源」那批行（真机看到的 58 / 6.96 就是这么来的）",
            fusedSum,
            total,
            0.0,
        )
    }

    @Test
    fun `原始行的会话累计值仍然不参与合计`() {
        // ⚠⚠ 老原始行 = 会话累计值 ⇒ 参与求和就完全错（既有口径不许被带坏）
        val total = dayTotalOf(
            mixedSources + listOf(
                rawRow(atMs = at(hm(9, 0)), value = 1000.0),
                rawRow(atMs = at(hm(9, 1)), value = 1500.0),
            ),
        )!!

        assertEquals(selectedSum, total, 0.0)
    }

    @Test
    fun `没有窗口行就不给值`() {
        val total = dayTotalOf(
            listOf(
                rawRow(atMs = at(hm(9, 0)), value = 1000.0),
                rawRow(atMs = at(hm(9, 1)), value = 1500.0),
            ),
        )

        // ⚠ 宁可空白，也不显示一个错的数
        assertNull("只有原始行 ⇒ 推不出当天增量 ⇒ 不给值", total)
    }

    // ——————————————————————————————— 累计曲线 ———————————————————————————————

    @Test
    fun `累计曲线末点等于当天合计 逐位相等`() {
        val total = dayTotalOf(mixedSources)!!
        // ⚠⚠ 口径层（`cumulativeChartSeriesOf`）= 画布层那条累计曲线的**数据来源**
        //   ⇒ 画布层怎么切段都不影响「末点 = 合计」这个不变量。
        val last = cumulativeChartSeriesOf(mixedSources, halfHour)
            .last { it.value != null }
            .value!!

        // ⚠⚠ **逐位相等**（不是「约等于」）⇒ 界面上同一个数出现两处必须完全一样
        assertEquals(total, last, 0.0)
        assertEquals(selectedSum, last, 0.0)
    }

    @Test
    fun `累计曲线的每个点都带着它的来源`() {
        // ⚠⚠ 画布层要按「来源切换处切段、每段用该来源色」⇒ **每一点的来源必须算准**
        //   ⇒ 这一份（[selectedWindowRowsOf]）是唯一出处。
        val selected = selectedWindowRowsOf(mixedSources)

        assertEquals(
            "上午两行是手表、下午三行是融合源",
            listOf(watchSourceId, watchSourceId, fusedSourceId, fusedSourceId, fusedSourceId),
            selected.map { it.sourceId },
        )
        assertEquals(
            "累计值 = 25 → 73 → 73.51 → 74.53 → 79.96",
            listOf(25.0, 48.0, 0.51, 1.02, 5.43).runningFold(0.0) { acc, v -> acc + v }.drop(1),
            selected.runningFold(0.0) { acc, row -> acc + row.delta }.drop(1),
        )
    }

    @Test
    fun `可累加类的曲线是一条累计曲线 末点等于当天合计`() {
        // ⚠ 累计曲线**仍是一条线**（不是每个来源各一条）⇒ 只是**按来源切换处切段**
        //   ⇒ 口径层给的是**一条**序列 + 每点的来源。
        val points = cumulativeChartSeriesOf(mixedSources, halfHour)

        assertEquals(
            "五个被选中的窗口 ⇒ 五个有值的点",
            5,
            points.count { it.value != null },
        )
        // ⚠⚠ 末点 = 行上那个「当天合计」
        assertEquals(
            dayTotalOf(mixedSources)!!,
            points.last { it.value != null }.value!!,
            0.0,
        )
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
                domainEndMs = at(hm(23, 0)),
            ).isEmpty(),
        )
    }

    // ——————————————————————————————— 单来源 = 零行为变化 ———————————————————————————————

    @Test
    fun `单来源时当天合计与旧行为逐位相等`() {
        // ⚠ 不能被整除的小数（浮点加法不满足结合律 ⇒ 顺序必须一样 ⇒ 用小数盯死）
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 0.51),
            windowRow(atMs = at(hm(11, 30)), value = 1.02),
            windowRow(atMs = at(hm(12, 0)), value = 5.43),
            windowRow(atMs = at(hm(12, 30)), value = 8.57),
        )

        // ⚠ **旧行为**（全部来源 = 全部行 ⇒ 单来源时就是这一批）的独立算式
        val oldBehaviour = listOf(0.51, 1.02, 5.43, 8.57).fold(0.0) { acc, v -> acc + v }

        assertEquals(
            "单来源时必须与旧行为**逐位相等**（加法顺序不变）",
            oldBehaviour,
            dayTotalOf(rows)!!,
            0.0,
        )
        assertEquals(15.53, dayTotalOf(rows)!!, 1e-9)
    }

    @Test
    fun `单来源时累计曲线末点与当天合计逐位相等`() {
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 0.51),
            windowRow(atMs = at(hm(11, 30)), value = 1.02),
            windowRow(atMs = at(hm(12, 0)), value = 5.43),
            windowRow(atMs = at(hm(12, 30)), value = 8.57),
        )

        val total = dayTotalOf(rows)!!
        val last = chartSourceCumulativePointsOf(rows, halfHour).last { it.value != null }.value!!

        assertEquals(total, last, 0.0)
    }

    @Test
    fun `单来源时曲线照旧是一条线`() {
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 25.0),
            windowRow(atMs = at(hm(11, 30)), value = 48.0),
            windowRow(atMs = at(hm(12, 0)), value = 34.0),
        )

        val lines = buildChartSourceLines(
            samples = rows,
            metric = MetricClass.STEPS,
            stepMs = halfHour,
            domainStartMs = dayStart,
            domainEndMs = at(hm(23, 0)),
        )

        assertEquals("一个来源 ⇒ 一条线", 1, lines.size)
        assertEquals(watchSourceId, lines.first().sourceId)
    }

    // ——————————————————————————————— 率值类照旧 ———————————————————————————————

    @Test
    fun `率值类每个来源各画一条 照旧`() {
        // ⚠ 心率 / 血氧画的是**窗口均值**（**不涉及求和** ⇒ 没有跨源问题 ⇒ 照旧）
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 72.0, capability = HealthCapability.HEART_RATE),
            windowRow(atMs = at(hm(11, 30)), value = 74.0, capability = HealthCapability.HEART_RATE),
            windowRow(
                atMs = at(hm(12, 0)),
                value = 76.0,
                capability = HealthCapability.HEART_RATE,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
            windowRow(
                atMs = at(hm(12, 30)),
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
            domainEndMs = at(hm(23, 0)),
        )

        assertEquals("两个来源 ⇒ 两条线（照旧）", 2, lines.size)
        assertEquals(
            setOf(watchSourceId, fusedSourceId),
            lines.map { it.sourceId }.toSet(),
        )
    }

    // ——————————————————————————————— 反向验证 ———————————————————————————————

    @Test
    fun `反向验证 取最早那条会算出另一个数`() {
        // ⚠⚠ 这条断言是「反向验证」的**永久钉子**：
        //   若把「每个窗口选一行」实现成**只算最早那批行**（= 手表）⇒ 当天合计会变成 73.0
        //   ⇒ 上面的「当天合计按每个窗口选一行」等断言**全部失败** ⇒ 改坏了立刻被抓住。
        val earliestSourceTotal = 25.0 + 48.0

        val total = dayTotalOf(mixedSources)!!

        assertNotEquals(
            "⚠⚠ 必须计入全部被选中的窗口（只算最早那批会得到 73）",
            earliestSourceTotal,
            total,
            0.0,
        )
        assertNotEquals(
            "⚠⚠ 必须计入全部被选中的窗口（只算最早那批会得到 73）",
            earliestSourceTotal,
            cumulativeChartSeriesOf(mixedSources, halfHour).last { it.value != null }.value!!,
            0.0,
        )
        assertNotEquals(
            "⚠⚠ 绝不能退回「只算生效来源那批行」（真机看到的 58 / 6.96 就是这么来的）",
            fusedSum,
            total,
            0.0,
        )
    }
}
