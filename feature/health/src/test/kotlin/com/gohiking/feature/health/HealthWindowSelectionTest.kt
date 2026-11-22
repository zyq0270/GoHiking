package com.gohiking.feature.health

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
 * **「每个窗口选一行」的选取口径**（PRD `F-WEAR-44` ⑰）。
 *
 * ## ⚠⚠ 为什么要有这份测试（所有者 2026-11-19 原话裁定）
 *
 * > 「**(a) 保持「取最大」。** 但**为什么会不计入已有数据**？**已经落盘的数据直接读取就行啊**，
 * > **按原来的数据来源画图表就行**，**都可以叫汇总**。」
 *
 * ⇒ 此前「当天合计」与「累计曲线」都只算「**生效来源**」（= 当天**最新一条**窗口行的来源）
 * ⇒ ⇒ 用户把步数策略从「取中位数」改成「取最大值」后，**当天上午那些手表来源的行被整个丢掉**
 * ⇒ ⇒ 合计变小（**真机：步数 58 而不是 116**）⇒ ⇒ **这不对**。
 *
 * ## ⭐ 本类钉死的九件事
 *
 * 1. ⚠⚠ **同一个窗口、两个来源的行 ⇒ `mergeHistory` 之后只剩一行**（实测结论，见下面的夹具）；
 * 2. ⚠⚠ **每个窗口只留一行** ⇒ **同一窗口不双倍**；
 * 3. ⚠⚠⚠ **上午只有手表来源的窗口照常计入**（所有者最在意的点 ⇒ 真机 58 ⇒ 174）；
 * 4. ⚠ **原始行**（会话累计值）**一律不参与**；
 * 5. ⚠ **值为 null / 非有限的行不参与**（null = 设备没报 ⇒ 不是 0）；
 * 6. ⚠ **输出时间升序**（= 累计的累加顺序 ⇒ 合计与曲线末点**逐位相等**）；
 * 7. ⚠ **每一点带着它的来源**（画布层按来源切换处切段 ⇒ **这一份是唯一出处**）；
 * 8. ⚠ **tie-break 钉死**（接收时刻 → 测量时刻 → 列表顺序）⇒ 同一份数据永远选出同一行；
 * 9. ⚠ **单来源时与旧口径逐位不变**（**零行为变化** ⇒ 既有真机数据不受影响）。
 */
class HealthWindowSelectionTest {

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
    private val watchSourceId = "WEARABLE|huawei-watch|w1|steps"

    /** **融合源**（多源取中位数 / 取最大值 ⇒ 自成一个来源；`core:wearable` 的 `FusedSource`）。 */
    private val fusedSourceId = "FUSED|fused||median"

    /**
     * 一条**窗口行**（落库的聚合行；`value` = **窗口增量**）。
     *
     * @param receivedAtMs 接收 / 落库时刻（⚠ **真实数据里它 = 窗口起点**；
     *   这里可显式改，只为把 tie-break 钉死）。
     * @param measuredAtMs 测量时刻（⚠ **真实数据里它 = 窗口起点**；同上）。
     */
    private fun windowRow(
        atMs: Long,
        value: Double,
        sourceId: String = watchSourceId,
        sourceName: String? = "HUAWEI WATCH GT 3 Pro",
        windowMs: Long = halfHour,
        receivedAtMs: Long = atMs,
        measuredAtMs: Long = atMs,
        capability: HealthCapability = HealthCapability.STEPS,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = measuredAtMs,
        receivedAtMs = receivedAtMs,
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
        sourceId: String = watchSourceId,
    ) = HealthSample(
        capability = HealthCapability.STEPS,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = "HUAWEI WATCH GT 3 Pro",
    )

    /**
     * ⚠⚠ **真机形态**：**同一个窗口**、两个来源的两行（**测量时刻完全相同**）。
     *
     * - 手表来源 **301.0**（先落库）；
     * - 融合源 **150.5**（**后落库** ⇒ 换策略后落下的新行）。
     */
    private val sameWindowTwoSources = listOf(
        windowRow(atMs = at(hm(11, 0)), value = 301.0, sourceId = watchSourceId),
        windowRow(
            atMs = at(hm(11, 0)),
            value = 150.5,
            sourceId = fusedSourceId,
            sourceName = null,
        ),
    )

    // ——————————————————————————————— ① mergeHistory 的实测结论 ———————————————————————————————

    @Test
    fun `mergeHistory 之后同一个窗口只剩一行 后到的那条赢`() {
        // ⚠⚠⚠ 这条断言钉住「选取规则其实由 mergeHistory 决定」这个事实：
        //   窗口行的去重键 = `measuredAtMs` = **窗口起点**
        //   ⇒ **同一个窗口**的两条不同来源的行**测量时刻完全相同** ⇒ ⇒ **在这里就被合并掉了**。
        val merged = mergeHistory(stored = sameWindowTwoSources, live = emptyList())

        assertEquals("⚠ 同一个窗口 ⇒ 只剩一行", 1, merged.size)
        assertEquals(
            "⚠ 后落库的那条赢（= 列表里较后的那条）",
            fusedSourceId,
            merged.single().sourceId,
        )
        assertEquals(150.5, requireNotNull(merged.single().value), 0.0)
    }

    @Test
    fun `窗口行不会被同一时刻的实时分钟行顶掉`() {
        // ⚠⚠ 既有红线（真机「派生量没有曲线」的根因）：窗口行 = 落库口径 ⇒ 不许被会话累计值顶掉
        val merged = mergeHistory(
            stored = listOf(windowRow(atMs = at(hm(11, 0)), value = 301.0)),
            live = listOf(rawRow(atMs = at(hm(11, 0)), value = 9999.0)),
        )

        assertEquals(1, merged.size)
        assertEquals("窗口行必须活下来", 301.0, requireNotNull(merged.single().value), 0.0)
    }

    // ——————————————————————————————— ② 每个窗口只留一行 ———————————————————————————————

    @Test
    fun `同一个窗口的两条行只选中一条 不双倍`() {
        val rows = selectedWindowRowsOf(sameWindowTwoSources)

        assertEquals("⚠ 同一个窗口 ⇒ 只留一行", 1, rows.size)
        assertEquals("留的是最新落库那条", fusedSourceId, rows.single().sourceId)
        assertEquals(150.5, rows.single().delta, 0.0)
    }

    @Test
    fun `同一个窗口不双倍 合计不是两行之和`() {
        val total = requireNotNull(dayTotalOf(sameWindowTwoSources))

        assertEquals("只算一行", 150.5, total, 0.0)
        assertNotEquals(
            "⚠⚠ 绝不能是两行之和（= 双倍计数）",
            301.0 + 150.5,
            total,
            0.0,
        )
    }

    // ——————————————————————————————— ③ 所有者最在意的那条 ———————————————————————————————

    @Test
    fun `上午只有手表来源的窗口照常计入`() {
        // ⚠⚠⚠ **真机形态**：上午只有手表来源的行（**116**），下午换成了融合源（**58**）
        //   ⇒ 旧口径（只算「生效来源」= 融合源）⇒ **58**（上午那行被整个丢掉）
        //   ⇒ ⇒ 新口径 ⇒ **174**（两个窗口都计入）。
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 116.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(15, 0)),
                value = 58.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        val selected = selectedWindowRowsOf(rows)

        assertEquals("两个窗口各一行", 2, selected.size)
        assertEquals(
            "⚠⚠ 上午的手表行**不许**被丢掉（所有者最在意的点）",
            174.0,
            requireNotNull(dayTotalOf(rows)),
            0.0,
        )
    }

    @Test
    fun `下午换成融合源之后 上午的行仍然带着自己的来源`() {
        // ⚠ 画布层要按「来源切换处切段、每段用该来源色」⇒ 每一点必须带着它的来源
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 116.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(15, 0)),
                value = 58.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        assertEquals(
            listOf(watchSourceId, fusedSourceId),
            selectedWindowRowsOf(rows).map { it.sourceId },
        )
    }

    // ——————————————————————————————— ④⑤ 不参与的行 ———————————————————————————————

    @Test
    fun `原始行的会话累计值一律不参与`() {
        val total = dayTotalOf(
            listOf(
                rawRow(atMs = at(hm(9, 0)), value = 1000.0),
                rawRow(atMs = at(hm(9, 1)), value = 1500.0),
                windowRow(atMs = at(hm(11, 0)), value = 116.0),
            ),
        )

        assertEquals("⚠⚠ 原始行是会话累计值 ⇒ 一律不参与", 116.0, requireNotNull(total), 0.0)
    }

    @Test
    fun `一个窗口行都没有就不给值`() {
        assertNull(
            dayTotalOf(
                listOf(
                    rawRow(atMs = at(hm(9, 0)), value = 1000.0),
                    rawRow(atMs = at(hm(9, 1)), value = 1500.0),
                ),
            ),
        )
    }

    @Test
    fun `值为空的窗口行不参与 也不会顶掉同窗口有值的行`() {
        // ⚠ 设备没报这个量 ⇒ null（**不是 0**）⇒ 不参与
        //   ⇒ ⚠ 而且它**不许**把同窗口那条**有值**的行顶掉（顶掉 ⇒ 那个窗口凭空消失）
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 25.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(11, 0)),
                value = 48.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ).copy(value = null),
        )

        val selected = selectedWindowRowsOf(rows)

        assertEquals("无值的那行不参与 ⇒ 只剩有值的那一行", 1, selected.size)
        assertEquals(watchSourceId, selected.single().sourceId)
        assertEquals(25.0, requireNotNull(dayTotalOf(rows)), 0.0)
    }

    @Test
    fun `非有限值的窗口行不参与`() {
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 25.0),
            windowRow(atMs = at(hm(11, 30)), value = Double.NaN),
            windowRow(atMs = at(hm(12, 0)), value = Double.POSITIVE_INFINITY),
            windowRow(atMs = at(hm(12, 30)), value = 34.0),
        )

        assertEquals(listOf(25.0, 34.0), selectedWindowRowsOf(rows).map { it.delta })
        assertEquals(59.0, requireNotNull(dayTotalOf(rows)), 1e-9)
    }

    // ——————————————————————————————— ⑥ 顺序 ———————————————————————————————

    @Test
    fun `输出按时间升序`() {
        val rows = listOf(
            windowRow(atMs = at(hm(15, 0)), value = 3.0),
            windowRow(atMs = at(hm(11, 0)), value = 1.0),
            windowRow(atMs = at(hm(12, 30)), value = 2.0),
        )

        assertEquals(
            listOf(at(hm(11, 0)), at(hm(12, 30)), at(hm(15, 0))),
            selectedWindowRowsOf(rows).map { it.atMs },
        )
    }

    @Test
    fun `当天合计等于被选中行的和 且与累计曲线末点逐位相等`() {
        // ⚠⚠ 浮点加法不满足结合律 ⇒ 顺序必须钉死 ⇒ **逐位相等**（不是「约等于」）
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 0.51),
            windowRow(atMs = at(hm(11, 30)), value = 1.02),
            windowRow(
                atMs = at(hm(12, 0)),
                value = 5.43,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
            windowRow(atMs = at(hm(12, 30)), value = 8.57),
        )

        val total = requireNotNull(dayTotalOf(rows))
        val last = requireNotNull(cumulativeChartSeriesOf(rows, halfHour).last { it.value != null }.value)

        assertEquals(total, last, 0.0)
        assertEquals(15.53, total, 1e-9)
    }

    // ——————————————————————————————— ⑦ 每一点带着来源 ———————————————————————————————

    @Test
    fun `选中行带着来源标识与来源名快照`() {
        val rows = listOf(
            windowRow(
                atMs = at(hm(11, 0)),
                value = 116.0,
                sourceId = watchSourceId,
                sourceName = "HUAWEI WATCH GT 3 Pro",
            ),
            windowRow(
                atMs = at(hm(15, 0)),
                value = 58.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        val selected = selectedWindowRowsOf(rows)

        assertEquals(watchSourceId, selected[0].sourceId)
        assertEquals("HUAWEI WATCH GT 3 Pro", selected[0].sourceName)
        assertEquals(fusedSourceId, selected[1].sourceId)
        assertNull("来源名可以是 null（界面不显示名字）", selected[1].sourceName)
        assertEquals("窗口起点 = 去重键", at(hm(11, 0)), selected[0].windowStartMs)
    }

    // ——————————————————————————————— ⑧ tie-break ———————————————————————————————

    @Test
    fun `tie-break 接收时刻较晚的那条赢`() {
        // ⚠ 窗口行上 `receivedAtMs` 真实情况下 = 窗口起点（两行恒等）
        //   ⇒ 这里**故意**造出差异 ⇒ 把 tie-break 的第一级钉死。
        val rows = listOf(
            windowRow(
                atMs = at(hm(11, 0)),
                value = 10.0,
                sourceId = watchSourceId,
                receivedAtMs = at(hm(15, 0)),
                measuredAtMs = at(hm(11, 0)),
            ),
            windowRow(
                atMs = at(hm(11, 0)),
                value = 20.0,
                sourceId = fusedSourceId,
                sourceName = null,
                receivedAtMs = at(hm(16, 0)),
                measuredAtMs = at(hm(11, 0)),
            ),
        )

        assertEquals(fusedSourceId, selectedWindowRowsOf(rows).single().sourceId)
    }

    @Test
    fun `tie-break 接收时刻并列时比测量时刻`() {
        val rows = listOf(
            windowRow(
                atMs = at(hm(11, 0)),
                value = 10.0,
                sourceId = watchSourceId,
                receivedAtMs = at(hm(15, 0)),
                measuredAtMs = at(hm(11, 0)),
            ),
            windowRow(
                atMs = at(hm(11, 0)),
                value = 20.0,
                sourceId = fusedSourceId,
                sourceName = null,
                receivedAtMs = at(hm(15, 0)),
                measuredAtMs = at(hm(12, 0)),
            ),
        )

        assertEquals(fusedSourceId, selectedWindowRowsOf(rows).single().sourceId)
    }

    @Test
    fun `tie-break 全并列时取列表里较后的那条`() {
        // ⚠⚠ 这一级**才是真实数据上起作用的那一级**
        //   （窗口行的 `receivedAtMs ≡ measuredAtMs ≡ 窗口起点` ⇒ 恒等）
        //   ⇒ 「列表里较后的那条」= **后落库的那条** = [mergeHistory] 的同一套规则。
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 10.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(11, 0)),
                value = 20.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        assertEquals(fusedSourceId, selectedWindowRowsOf(rows).single().sourceId)
        assertEquals(20.0, selectedWindowRowsOf(rows).single().delta, 0.0)
    }

    // ——————————————————————————————— ⑨ 单来源 = 零行为变化 ———————————————————————————————

    @Test
    fun `单来源时与旧口径逐位不变`() {
        // ⚠ 不能被整除的小数（浮点加法不满足结合律 ⇒ 顺序必须一样 ⇒ 用小数盯死）
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 0.51),
            windowRow(atMs = at(hm(11, 30)), value = 1.02),
            windowRow(atMs = at(hm(12, 0)), value = 5.43),
            windowRow(atMs = at(hm(12, 30)), value = 8.57),
        )

        // ⚠ **旧行为**（= 全部来源 = 全部行 ⇒ 单来源时就是这一批）的独立算式
        val oldBehaviour = listOf(0.51, 1.02, 5.43, 8.57).fold(0.0) { acc, v -> acc + v }

        assertEquals(
            "单来源时必须与旧行为**逐位相等**（加法顺序不变）",
            oldBehaviour,
            requireNotNull(dayTotalOf(rows)),
            0.0,
        )
        assertEquals(4, selectedWindowRowsOf(rows).size)
    }

    // ——————————————————————————————— 反向验证 ———————————————————————————————

    @Test
    fun `反向验证 取最早那条会算出另一个数`() {
        // ⚠⚠ 这条断言是「反向验证」的**永久钉子**：
        //   若把选取规则实现成**最早**那条（= 手表 116.0）⇒ 合计会变成 58.0
        //   ⇒ 上面的「上午只有手表来源的窗口照常计入」等断言**全部失败** ⇒ 改坏了立刻被抓住。
        val rows = listOf(
            windowRow(atMs = at(hm(11, 0)), value = 116.0, sourceId = watchSourceId),
            windowRow(
                atMs = at(hm(15, 0)),
                value = 58.0,
                sourceId = fusedSourceId,
                sourceName = null,
            ),
        )

        val total = requireNotNull(dayTotalOf(rows))

        assertNotEquals(
            "⚠ 绝不能只算「生效来源」那批行（真机看到的 58 就是这么来的）",
            58.0,
            total,
            0.0,
        )
        assertNotEquals(
            "⚠ 绝不能只算最早那条（手表那批行）",
            116.0,
            total,
            0.0,
        )
        assertEquals(174.0, total, 0.0)
    }

    @Test
    fun `反向验证 合并掉同一窗口的两行之后 结果不变`() {
        // ⚠⚠ 选取规则**必须**与 [mergeHistory] 一致 ⇒ 两处喂同一份数据 ⇒ 结果必须相同
        val merged = mergeHistory(stored = sameWindowTwoSources, live = emptyList())

        assertEquals(
            "合并前后选出的是同一行（口径一致 ⇒ 永不打架）",
            selectedWindowRowsOf(sameWindowTwoSources),
            selectedWindowRowsOf(merged),
        )
        assertTrue(
            "合并后只剩一行",
            merged.size == 1,
        )
    }
}
