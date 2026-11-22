package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.patrykandpatrick.vico.core.common.data.MutableExtraStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * **「固定横轴域 + 面积填充 + 颜色按来源 + 图例」的纯逻辑回归**（2026-11-19 所有者裁定）。
 *
 * ## ⚠ 这份测试钉死的九件事
 *
 * 1. **域**：当天 = `[当天 00:00, 当前时刻]`；历史天 = `[当天 00:00, 当天 23:59:59.999]`
 *    （⚠ **历史天的右端不是「现在」** ⇒ 否则那天 23:00~24:00 的数据永远画不出来）；
 * 2. ⚠ **横轴不再钉死**：range provider **原样透传**模型自己的 minX / maxX（= 数据范围），
 *    **不是**域的两端；⚠ y 轴**基线 = 0**（面积填充有底）、上界仍跟着模型；
 * 3. **喂给 Vico 的 x 里不出现域外的时间**；
 * 4. **缺测处断线**（一段一条线；段数 = 连续同源段数）；
 * 5. ⚠ **来源变了也断线**（两种来源 ⇒ 两条线 ⇒ 不许连成一条）；
 * 6. ⚠ **颜色按设备**（不是按指标、也不是按 channel）：同一台设备 ⇒ 同一个颜色下标（**跨指标一致**）；
 * 7. ⚠ **稳定哈希**：黄金值钉死（**不是** `String.hashCode()` ⇒ 跨设备恒定）；
 * 8. **样本 → 点**保留来源（`HealthSample` → 本组件的点类型）；
 * 9. **空点 / 非法域 ⇒ 不抛异常**、不喂任何序列给 Vico。
 */
class HealthChartCanvasTest {

    private val zone: ZoneId = ZoneId.systemDefault()

    /** 2026-11-19（真机验收那天）。 */
    private val day: LocalDate = LocalDate.of(2026, 11, 19)

    /** 该天 00:00（本地时区）的毫秒。 */
    private val dayStart: Long = day.atStartOfDay(zone).toInstant().toEpochMilli()

    /** 距零点的分钟数 → 毫秒。 */
    private fun at(minuteOfDay: Int): Long = dayStart + minuteOfDay * oneMinute

    /** 时:分 → 距零点的分钟数。 */
    private fun hm(hour: Int, minute: Int): Int = hour * 60 + minute

    private val oneMinute = 60_000L
    private val halfHour = 30 * oneMinute

    /** 来源 A（真机的手表）。 */
    private val sourceA = "WEARABLE|huawei-watch|w1|steps"

    /** 来源 B（另一个来源 ⇒ 另一个颜色）。 */
    private val sourceB = "WEARABLE|huawei-watch|w2|steps"

    /**
     * 一条**窗口行**（落库的聚合行）。
     */
    private fun windowRow(
        capability: HealthCapability = HealthCapability.HEART_RATE,
        atMs: Long,
        value: Double,
        sourceId: String = sourceA,
        sourceName: String? = "HUAWEI WATCH GT 3 Pro",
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
     * **真机形态的心率窗口行**（2026-11-19；30 分钟窗口）。
     *
     * ⚠ 形态照抄真机：00:00 / 00:30 有数 ⇒ 10:30~17:30 之前**缺一整段**
     * ⇒ 切出来是**两段**（00:00~00:30 与 10:30~17:30）。
     */
    private val heartRateSlots = mapOf(
        0 to 85.125,
        1 to 94.0,
        21 to 80.4,
        22 to 76.08,
        23 to 75.83,
        24 to 71.82,
        25 to 68.65,
        26 to 70.875,
        27 to 72.2,
        28 to 73.31,
        29 to 70.65,
        30 to 72.25,
        31 to 83.32,
        32 to 75.93,
        33 to 79.0,
        34 to 79.06,
        35 to 76.9,
    )

    /** 距零点的**半小时**数 → 毫秒。 */
    private fun atSlot(slot: Int): Long = at(slot * 30)

    /** 该天的心率窗口行（时间升序）。 */
    private val heartRateRows: List<HealthSample> = heartRateSlots.map { (slot, value) ->
        windowRow(atMs = atSlot(slot), value = value)
    }

    // ————————————————————————————————— 断言 —————————————————————————————————

    @Test
    fun `当天的域是 当天零点整 到 当前时刻`() {
        val nowMs = at(hm(19, 30))

        val domain = chartDomainOf(day, nowMs = nowMs, zone = zone)

        assertEquals("左端 = 当天 00:00", dayStart, domain.startMs)
        assertEquals("右端 = 当前时刻", nowMs, domain.endMs)
    }

    @Test
    fun `历史天的域是 当天零点整 到 当天最后一毫秒 不是到现在`() {
        // ⚠ 「现在」在 11-19，而要看的是 **11-15**
        val nowMs = at(hm(19, 30))
        val past = LocalDate.of(2026, 11, 15)

        val domain = chartDomainOf(past, nowMs = nowMs, zone = zone)

        assertEquals(
            "左端 = 那天 00:00",
            past.atStartOfDay(zone).toInstant().toEpochMilli(),
            domain.startMs,
        )
        // ⚠ **独立**的期望值（不抄实现的写法）：那天**最后一毫秒**
        assertEquals(
            "右端 = 那天 23:59:59.999",
            past.atTime(LocalTime.MAX).atZone(zone).toInstant().toEpochMilli(),
            domain.endMs,
        )
        assertEquals(
            // ⚠ `LocalTime.of(h, m, s, nano)` 的第 4 个参数是**纳秒** ⇒ 999 毫秒 = 999_000_000 纳秒
            "右端落在那天的 23:59:59.999",
            LocalTime.of(23, 59, 59, 999_000_000),
            Instant.ofEpochMilli(domain.endMs).atZone(zone).toLocalTime(),
        )
        // ⚠⚠ **历史天的右端不许是「现在」** ⇒ 否则那天 23:00~24:00 的数据永远画不出来
        assertTrue("历史天的右端必须早于现在", domain.endMs < nowMs)
    }

    @Test
    fun `横轴不再钉死 原样透传模型自己的x范围 y轴基线是0 上界跟着模型`() {
        val provider = chartRangeProviderOf(1_000L, 2_000L)
        val store = MutableExtraStore()

        // ⚠⚠ 模型自己的 x 范围故意给成 10..20（与域完全不同）⇒ 证明「**数据说了算**」
        //   （真机反馈：横轴不许再钉死整天 ⇒ 数据要铺满整张图）
        assertEquals("minX = 模型自己的 minX", 10.0, provider.getMinX(10.0, 20.0, store), 0.0)
        assertEquals("maxX = 模型自己的 maxX", 20.0, provider.getMaxX(10.0, 20.0, store), 0.0)
        // ⚠ **y 轴基线 = 0**（不是模型自己的 minY = 50）⇒ 面积填充有底
        assertEquals("minY = 0（x 轴基线）", 0.0, provider.getMinY(50.0, 80.0, store), 0.0)
        // ⚠ **上界跟着模型**（= 自动上界）⇒ 没有改成「自动缩放」
        assertEquals("maxY = 模型自己的 maxY", 80.0, provider.getMaxY(50.0, 80.0, store), 0.0)
    }

    @Test
    fun `样本转点 保留来源和值`() {
        val row = windowRow(atMs = at(hm(10, 30)), value = 80.4)

        val point = row.toChartSourcePoint()

        assertEquals("时刻 = 测量时刻", at(hm(10, 30)), point.timestampMs)
        assertEquals("值", 80.4, requireNotNull(point.value), 0.0)
        assertEquals("来源标识", sourceA, point.sourceId)
        assertEquals("来源名", "HUAWEI WATCH GT 3 Pro", point.sourceName)
    }

    @Test
    fun `喂给 Vico 的 x 序列里 不出现域外的时间`() {
        // ⚠ 域只到 12:00 ⇒ 数据里的 12:30~17:30 **必须被裁掉**
        val domain = chartDomainOf(day, nowMs = at(hm(12, 0)), zone = zone)

        val lines = buildChartSourceLines(
            samples = heartRateRows,
            metric = MetricClass.HEART_RATE,
            stepMs = halfHour,
            domainStartMs = domain.startMs,
            domainEndMs = domain.endMs,
        )

        assertTrue("应该有可画的来源", lines.isNotEmpty())
        lines.forEach { line ->
            line.series.forEach { series ->
                series.xs.forEach { x ->
                    assertTrue("x=$x 不能早于域的左端", x >= domain.startMs)
                    assertTrue("x=$x 不能晚于域的右端", x <= domain.endMs)
                }
            }
        }
        // ⚠ 数据最晚到 17:30 ⇒ 裁剪后最晚只到 12:00
        val allX = lines.flatMap { line -> line.series.flatMap { it.xs } }
        assertEquals("最晚的点 = 12:00", at(hm(12, 0)).toDouble(), allX.max(), 0.0)
    }

    @Test
    fun `缺测处断线 一段一条线`() {
        val domain = chartDomainOf(day, nowMs = at(hm(23, 0)), zone = zone)

        val lines = buildChartSourceLines(
            samples = heartRateRows,
            metric = MetricClass.HEART_RATE,
            stepMs = halfHour,
            domainStartMs = domain.startMs,
            domainEndMs = domain.endMs,
        )

        // ⚠ 真机形态：00:00~00:30 一段、10:30~17:30 一段 ⇒ **两段**
        assertEquals("只有一个来源", 1, lines.size)
        assertEquals("缺测处切成两段", 2, lines.first().series.size)
        // ⚠⚠ **每条线完全落在某一段里**（绝不跨段 ⇒ 绝不把缺测连成直线）
        val segments = heartRateRows.map { requireNotNull(it.measuredAtMs) }.sorted()
        val runs = lines.first().series.map { series ->
            series.xs.map { it.toLong() }
        }
        assertEquals("第一段 = 00:00~00:30", listOf(atSlot(0), atSlot(1)), runs[0])
        assertEquals("第二段 = 10:30~17:30", 15, runs[1].size)
        assertTrue("第二段起点 = 10:30", runs[1].first() == atSlot(21))
        // ⚠ 缺口（01:00~10:00）里**不许**有点
        val allX = runs.flatten()
        assertTrue(
            "缺口里不能有点",
            allX.none { it in at(hm(1, 0))..at(hm(10, 0)) },
        )
        assertEquals("两段合起来的点数 = 真机的 17 个", 17, allX.size)
        assertEquals("真机数据一共 17 行", 17, segments.size)
    }

    @Test
    fun `来源变了就断线 两个来源分成两条线`() {
        // ⚠ 前 3 个窗口来自 A、后 3 个来自 B ⇒ **中间必然断口**
        val mixed = listOf(
            windowRow(atMs = atSlot(0), value = 80.0, sourceId = sourceA),
            windowRow(atMs = atSlot(1), value = 81.0, sourceId = sourceA),
            windowRow(atMs = atSlot(2), value = 82.0, sourceId = sourceA),
            windowRow(atMs = atSlot(3), value = 90.0, sourceId = sourceB),
            windowRow(atMs = atSlot(4), value = 91.0, sourceId = sourceB),
            windowRow(atMs = atSlot(5), value = 92.0, sourceId = sourceB),
        )
        val domain = chartDomainOf(day, nowMs = at(hm(23, 0)), zone = zone)

        val lines = buildChartSourceLines(
            samples = mixed,
            metric = MetricClass.HEART_RATE,
            stepMs = halfHour,
            domainStartMs = domain.startMs,
            domainEndMs = domain.endMs,
        )

        assertEquals("两个来源 ⇒ 两条线", 2, lines.size)
        assertEquals("来源 A", sourceA, lines[0].sourceId)
        assertEquals("来源 B", sourceB, lines[1].sourceId)
        // ⚠ 每个来源**一段**（各 3 个点 ⇒ 画得出来）
        assertEquals("来源 A 一段", 1, lines[0].series.size)
        assertEquals("来源 B 一段", 1, lines[1].series.size)
        assertEquals("来源 A 的点数", 3, lines[0].series.first().xs.size)
        assertEquals("来源 B 的点数", 3, lines[1].series.first().xs.size)
    }

    @Test
    fun `同一来源的所有段都在同一条线上`() {
        // ⚠ 同一个来源、中间缺一大段 ⇒ 两段 ⇒ **但仍是一条线**（一个颜色）
        val domain = chartDomainOf(day, nowMs = at(hm(23, 0)), zone = zone)

        val lines = buildChartSourceLines(
            samples = heartRateRows,
            metric = MetricClass.HEART_RATE,
            stepMs = halfHour,
            domainStartMs = domain.startMs,
            domainEndMs = domain.endMs,
        )

        assertEquals("只有一个来源 ⇒ 一条线", 1, lines.size)
        assertEquals("但它有两段", 2, lines.first().series.size)
    }

    @Test
    fun `来源的稳定哈希是黄金值 不是 String hashCode`() {
        // ⚠⚠ **黄金值** ⇒ 把「FNV-1a 32 位、UTF-16 码元」这个算法钉死
        //   （换设备 / 换运行时 ⇒ 颜色**不变** ⇒ 这就是「跨指标一致」的根）
        assertEquals("手表步数", 978417628, chartSourceHashOf(sourceA))
        assertEquals("手表心率", 1835184670, chartSourceHashOf("WEARABLE|huawei-watch|w1|heart_rate"))
        assertEquals("手表 w2", -1971331139, chartSourceHashOf(sourceB))
        assertEquals("未知来源", -1686790215, chartSourceHashOf("unknown"))
        // ⚠⚠ **绝不能是 `String.hashCode()`**（那是 JVM 实现细节 ⇒ 跨设备不保证一致）
        assertNotEquals(
            "不许用 String.hashCode()",
            sourceA.hashCode(),
            chartSourceHashOf(sourceA),
        )
    }

    @Test
    fun `同一台设备在任何指标里都拿到同一个颜色下标`() {
        // ⚠⚠ 颜色只由**设备级 key**决定 ⇒ **与指标（channel）无关**
        //   ⇒ 手表的心率图和步数图里**同一台表 ⇒ 同一个颜色**
        val stepsIndex = chartSourceColorIndexOf(sourceA, 8)
        val heartIndex = chartSourceColorIndexOf("WEARABLE|huawei-watch|w1|heart_rate", 8)

        assertEquals("重复调用必须一样", stepsIndex, chartSourceColorIndexOf(sourceA, 8))
        assertTrue("下标必须在调色板范围内", stepsIndex in 0 until 8)
        assertTrue("下标必须在调色板范围内", heartIndex in 0 until 8)
        // ⚠⚠ **同一台设备 ⇒ 下标必须一样**（真机反馈：4 个 channel 不该是 4 种颜色）
        assertEquals("同一台设备的不同 channel ⇒ 同一个颜色", stepsIndex, heartIndex)
        // ⚠ 调色板变了 ⇒ 下标跟着变（这是**唯一**允许变的量）
        assertNotEquals("调色板长度变了下标就变", stepsIndex, chartSourceColorIndexOf(sourceA, 7))
        // ⚠ 调色板为空 ⇒ 不许崩
        assertEquals("空调色板 ⇒ 0", 0, chartSourceColorIndexOf(sourceA, 0))
    }

    @Test
    fun `不同设备大概率落到不同颜色上`() {
        // ⚠ 不保证「一定不同」（哈希碰撞是可能的）⇒ 这里只钉「不是全部撞在一起」
        val ids = listOf(sourceA, sourceB, "unknown", "PHONE|accel|com.gohiking.phone")
        val indexes = ids.map { chartSourceColorIndexOf(it, 8) }.toSet()
        assertTrue("4 个设备不该全挤进同一个颜色（实际=$indexes）", indexes.size >= 2)
    }

    @Test
    fun `空点列表不抛异常 也不喂任何序列给 Vico`() {
        assertTrue(chartSourcePointsOf(emptyList(), halfHour).isEmpty())
        assertTrue(chartSourceCumulativePointsOf(emptyList(), halfHour).isEmpty())
        assertTrue(chartSourceLinesOf(emptyList(), 0L, 100L).isEmpty())
        assertTrue(
            buildChartSourceLines(
                samples = emptyList(),
                metric = MetricClass.HEART_RATE,
                stepMs = halfHour,
                domainStartMs = 0L,
                domainEndMs = 100L,
            ).isEmpty(),
        )
    }

    @Test
    fun `域不合法时 返回空序列 不抛异常`() {
        val points = heartRateRows.map { it.toChartSourcePoint() }
        // ⚠ 右端 == 左端 / 右端早于左端 ⇒ 没有可画的东西
        assertTrue(chartSourceLinesOf(points, 100L, 100L).isEmpty())
        assertTrue(chartSourceLinesOf(points, 100L, 50L).isEmpty())
    }

    @Test
    fun `整段都在域外的那一段被丢掉`() {
        // ⚠ 域只覆盖 00:00~01:00 ⇒ 第 2 段（10:30~）整段在域外 ⇒ 只剩 1 段
        val domainStart = dayStart
        val domainEnd = at(hm(1, 0))

        val lines = chartSourceLinesOf(
            heartRateRows.map { it.toChartSourcePoint() },
            domainStartMs = domainStart,
            domainEndMs = domainEnd,
        )

        assertEquals("只剩第一段", 1, lines.size)
        assertEquals("只剩一段", 1, lines.first().series.size)
        assertEquals("00:30", at(hm(0, 30)), lines.first().series.first().xs.last().toLong())
    }

    @Test
    fun `只剩一个点的段画不出来 喂给 Vico 之前被丢掉`() {
        // ⚠ 三个孤点（中间各缺一段）⇒ 切成 3 段、每段只有 1 个点
        val points = listOf(
            HealthChartSourcePoint(at(0), 1.0, sourceA, "手表"),
            HealthChartSourcePoint(at(30), null, sourceA, "手表"),
            HealthChartSourcePoint(at(60), 2.0, sourceA, "手表"),
            HealthChartSourcePoint(at(90), null, sourceA, "手表"),
            HealthChartSourcePoint(at(120), 3.0, sourceA, "手表"),
        )

        val lines = chartSourceLinesOf(points, dayStart, at(hm(23, 0)))

        // ⚠⚠ **单点段喂给 Vico 之前丢掉**（Vico 一个点画不出线 ⇒ 留着只是白喂）
        assertTrue("单点段必须被丢掉", lines.isEmpty())
    }

    @Test
    fun `可累加类的合计按每个窗口选一行 跨来源照常计入`() {
        // ⚠ 步数：来源 A 两行（10 + 20）、来源 B 一行（5）⇒ **三个窗口各一行** ⇒ 全部计入 = 35
        val rows = listOf(
            windowRow(HealthCapability.STEPS, atSlot(0), 10.0, sourceId = sourceA),
            windowRow(HealthCapability.STEPS, atSlot(1), 20.0, sourceId = sourceA),
            windowRow(HealthCapability.STEPS, atSlot(2), 5.0, sourceId = sourceB),
        )

        // ⚠⚠⚠ **新口径**（PRD `F-WEAR-44` ⑰；所有者 2026-11-19 裁定）：
        //   **每个窗口选一行**（最新落库那条赢）⇒ **换策略之前的旧来源行照常计入**
        //   ⇒ **不再只算「生效来源」那批行**（真机：步数 58 而不是 116）。
        assertEquals("三个窗口各一行 ⇒ 全部计入", 35.0, requireNotNull(dayTotalOf(rows)), 0.0)
        // ⚠⚠ **曲线末点 = 行上那个「当天合计」**（**逐位相等** ⇒ 界面内部自洽）
        assertEquals(
            35.0,
            requireNotNull(cumulativeChartSeriesOf(rows, halfHour).last { it.value != null }.value),
            0.0,
        )
        // ⚠⚠ 每一个点都带着它的来源（画布层按「来源切换处切段、每段用该来源色」）
        assertEquals(
            listOf(sourceA, sourceA, sourceB),
            selectedWindowRowsOf(rows).map { it.sourceId },
        )
    }

    @Test
    fun `可累加类只有一个来源时 曲线照旧是那一条`() {
        // ⚠ 单来源 ⇒ 与旧行为完全一致（**零行为变化**）
        val rows = listOf(
            windowRow(HealthCapability.STEPS, atSlot(0), 10.0, sourceId = sourceA),
            windowRow(HealthCapability.STEPS, atSlot(1), 20.0, sourceId = sourceA),
            windowRow(HealthCapability.STEPS, atSlot(2), 5.0, sourceId = sourceA),
        )

        val points = chartSourceCumulativePointsOf(rows, halfHour)

        assertEquals("只有来源 A", setOf(sourceA), points.map { it.sourceId }.toSet())
        assertEquals(listOf(10.0, 30.0, 35.0), points.mapNotNull { it.value })
        assertEquals(35.0, requireNotNull(dayTotalOf(rows)), 0.0)
    }
}
