package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * **「派生量没有来源行」**的回归单测（所有者 2026-11-19 真机截图）。
 *
 * ## ⚠ 真机现象（0.9.5）
 *
 * | 指标行 | 截图上显示 |
 * |---|---|
 * | 心率 | `73 bpm` + 来源：HUAWEI WATCH GT 3 Pro-02D ✓ |
 * | 血氧 | `96 %` + 来源：HUAWEI WATCH GT 3 Pro-02D ✓ |
 * | **步数** | `828 步`（测于 18:45）⇒ ⚠ **没有来源行** ✗ |
 * | **活动距离 / 活动卡路里** | ⇒ ⚠ **同样没有来源行** ✗ |
 *
 * ## ⚠⚠ 根因（真机库 `gohiking.db` 复核，见交付说明）
 *
 * - **落库的窗口行是有来源的**：`health_sample` 里 2026-11-19 的 `STEPS` **8 个窗口行**
 *   全部带 `sourceName = 'HUAWEI WATCH GT 3 Pro-02D'`；
 * - ⚠ 但**该天最后一条样本**是**本次会话的实时缓冲行**（18:45 那一行）
 *   ⇒ 华为驱动**故意不写来源**（`sourceId = "unknown"` / `sourceName = null`，
 *   来源由数据层在**落库时**补）⇒ 实时缓冲行**天生没有来源**；
 * - ⇒ 于是「取最后一条样本的来源」⇒ **来源为空** ⇒ **来源行整行消失**；
 * - ⚠ 而界面上那个 `828 步` = **8 个窗口行增量之和**（25+48+34+28+116+265+11+301）
 *   ⇒ **值与来源不同源**。
 *
 * ## ⇒ 修法（[sourceOfDayValue]）
 *
 * **来源必须与「界面上那个值所依据的那批行」同源** ⇒
 * **有窗口行 ⇒ 取窗口行的来源**；没有窗口行 ⇒ 才回退到「其它样本」。
 *
 * ## ⚠⚠ 2026-11-19 补充裁定（**健康页不再逐项写来源**）
 *
 * 健康页有**页级图例**（颜色 → 来源名）⇒ 指标行后面**不再**出现「来源：xxx」
 * ⇒ ⇒ [buildDayEntries] 产出的条目 `source` **恒为 `null`**（见下面的用例）。
 *
 * ⚠⚠ **但 [sourceOfDayValue] 本身仍然有效**（它回答的是「这个值依据的是哪批行」⇒ **数据口径**问题）
 * ⇒ ⇒ 本文件里关于它的断言**照旧成立**
 * ⇒ ⇒ ⚠ 记录详情页那条路径**自己组装条目**（不经过 [buildDayEntries]）⇒ **逐项来源照旧**。
 *
 * ## ⚠ 这份夹具是**真机形态**
 *
 * - **8 个窗口行**（带来源；2026-11-19 11:00~18:00 的 30 分钟窗口）；
 * - **75 行老原始行**（05:00~06:14；窗口列为 NULL；**来源为空**）；
 * - **实时缓冲的分钟行**（09:00~18:45；**来源为空**；**时间最新** ⇒ 正是「最后一条」）。
 */
class HealthDaySourceTest {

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

    /** 真机库里的来源标识（`WEARABLE|厂商|设备 id|通道`）。 */
    private val wearableSourceId = "WEARABLE|huawei-watch|c71dcbfe-e54c-33c6-81ea-e9c97b966fd4|steps"

    /** 真机库里的来源显示名快照。 */
    private val wearableSourceName = "HUAWEI WATCH GT 3 Pro-02D"

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /** 一条**窗口行**（落库的聚合行；带来源）。 */
    private fun windowRow(
        capability: HealthCapability,
        atMs: Long,
        value: Double,
        sourceId: String = wearableSourceId,
        sourceName: String? = wearableSourceName,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = sourceName,
        windowStartMs = atMs,
        windowEndMs = atMs + halfHour,
        sampleCount = 30,
    )

    /**
     * 一条**实时缓冲 / 老原始行**（窗口列为 NULL；`value` = **会话累计值**；**来源为空**）。
     *
     * ⚠ **来源为空**才是真机形态：华为驱动**不写来源**（KDoc：来源由数据层在落库时补）
     * ⇒ 内存里的实时缓冲行天生 `sourceId = "unknown"` / `sourceName = null`。
     */
    private fun rawRow(
        capability: HealthCapability,
        atMs: Long,
        value: Double,
        sourceId: String = UNKNOWN_SOURCE_ID,
        sourceName: String? = null,
    ) = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = sourceName,
    )

    /** 真机库里的**步数窗口行**（增量；当天合计 **828**）。 */
    private val stepsWindows = listOf(
        hm(11, 0) to 25.0,
        hm(12, 30) to 48.0,
        hm(15, 0) to 34.0,
        hm(15, 30) to 28.0,
        hm(16, 0) to 116.0,
        hm(16, 30) to 265.0,
        hm(17, 0) to 11.0,
        hm(18, 0) to 301.0,
    )

    /** 真机库里的**活动距离窗口行**（当天合计 **644**）。 */
    private val distanceWindows = listOf(
        hm(11, 0) to 21.0,
        hm(12, 30) to 38.0,
        hm(15, 0) to 29.0,
        hm(15, 30) to 29.0,
        hm(16, 0) to 90.0,
        hm(16, 30) to 199.0,
        hm(17, 0) to 11.0,
        hm(18, 0) to 227.0,
    )

    /** 真机库里的**活动卡路里窗口行**（当天合计 **55.1**）。 */
    private val caloriesWindows = listOf(
        hm(11, 0) to 0.51,
        hm(12, 30) to 1.02,
        hm(15, 0) to 1.45,
        hm(15, 30) to 5.43,
        hm(16, 0) to 4.72,
        hm(16, 30) to 8.57,
        hm(17, 0) to 5.08,
        hm(18, 0) to 28.32,
    )

    /** 真机库里的**心率窗口行**（窗口均值）。 */
    private val heartRateWindows = listOf(
        hm(17, 30) to 76.9,
        hm(18, 0) to 84.36842105263158,
        hm(18, 30) to 82.125,
        hm(19, 0) to 76.71428571428571,
    )

    /** 真机库里的**血氧窗口行**（窗口均值）。 */
    private val spo2Windows = listOf(
        hm(17, 30) to 96.0,
        hm(18, 0) to 96.0,
    )

    /** **75 行老原始行**（05:00~06:14；**来源为空**；不与窗口起点撞键）。 */
    private val legacyRawRows: List<HealthSample> = (0 until 75).map { index ->
        rawRow(HealthCapability.STEPS, at(hm(5, 0) + index), 1000.0 + index)
    }

    /**
     * **实时缓冲的分钟行**（本次会话收到的；**时间最新** ⇒ 正是「该天最后一条」）。
     *
     * @param fromMinute 起始分钟。
     * @param toMinute 结束分钟（**含**）。
     * @param sourced true ⇒ 行**也带来源**（= 数据层入口补过之后的新形态）。
     */
    private fun liveMinuteRows(
        capability: HealthCapability,
        fromMinute: Int,
        toMinute: Int,
        startValue: Double,
        perMinute: Double,
        sourced: Boolean = false,
    ): List<HealthSample> = (fromMinute..toMinute).map { minute ->
        rawRow(
            capability = capability,
            atMs = at(minute),
            value = startValue + (minute - fromMinute) * perMinute,
            sourceId = if (sourced) wearableSourceId else UNKNOWN_SOURCE_ID,
            sourceName = if (sourced) wearableSourceName else null,
        )
    }

    /** **库里那一批**（= 真机落库后的样子）。 */
    private fun storedSamples(): Map<HealthCapability, List<HealthSample>> = mapOf(
        HealthCapability.STEPS to
            stepsWindows.map { (minute, value) -> windowRow(HealthCapability.STEPS, at(minute), value) } +
            legacyRawRows,
        HealthCapability.DISTANCE to
            distanceWindows.map { (minute, value) -> windowRow(HealthCapability.DISTANCE, at(minute), value) },
        HealthCapability.CALORIES to
            caloriesWindows.map { (minute, value) -> windowRow(HealthCapability.CALORIES, at(minute), value) },
        HealthCapability.HEART_RATE to
            heartRateWindows.map { (minute, value) -> windowRow(HealthCapability.HEART_RATE, at(minute), value) },
        HealthCapability.SPO2 to
            spo2Windows.map { (minute, value) -> windowRow(HealthCapability.SPO2, at(minute), value) },
    )

    /**
     * **本次会话的实时缓冲**（分钟级会话累计值；最新一条在 **18:45**）。
     *
     * @param sourced true ⇒ 行**也带来源**（= 数据层入口补过来源之后的**新形态**）。
     */
    private fun liveSamples(sourced: Boolean = false): Map<HealthCapability, List<HealthSample>> = mapOf(
        HealthCapability.STEPS to liveMinuteRows(
            capability = HealthCapability.STEPS,
            fromMinute = hm(9, 0),
            toMinute = hm(18, 45),
            startValue = 1200.0,
            perMinute = 3.0,
            sourced = sourced,
        ),
        HealthCapability.DISTANCE to liveMinuteRows(
            capability = HealthCapability.DISTANCE,
            fromMinute = hm(9, 0),
            toMinute = hm(18, 45),
            startValue = 300.0,
            perMinute = 1.0,
            sourced = sourced,
        ),
        HealthCapability.CALORIES to liveMinuteRows(
            capability = HealthCapability.CALORIES,
            fromMinute = hm(9, 0),
            toMinute = hm(18, 45),
            startValue = 20.0,
            perMinute = 0.1,
            sourced = sourced,
        ),
        // ⚠⚠ 心率 / 血氧**也有实时缓冲行**（同样是「最后一条」、同样没有来源）
        //   ⇒ 修好之前，心率的来源是靠**实时快照**兜底才显示出来的（**不是**跟着那天的行走）
        HealthCapability.HEART_RATE to liveMinuteRows(
            capability = HealthCapability.HEART_RATE,
            fromMinute = hm(9, 0),
            toMinute = hm(18, 45),
            startValue = 70.0,
            perMinute = 0.1,
            sourced = sourced,
        ),
        HealthCapability.SPO2 to liveMinuteRows(
            capability = HealthCapability.SPO2,
            fromMinute = hm(9, 0),
            toMinute = hm(18, 45),
            startValue = 96.0,
            perMinute = 0.0,
            sourced = sourced,
        ),
    )

    /** 跑完整条管线：`buildDayGroups` → 取 2026-11-19 那一组。 */
    private fun dayGroup(
        stored: Map<HealthCapability, List<HealthSample>> = storedSamples(),
        live: Map<HealthCapability, List<HealthSample>> = liveSamples(),
    ): HealthDayGroup {
        val groups = buildDayGroups(stored = stored, live = live)
        assertEquals("只有 2026-11-19 这一组", 1, groups.size)
        assertEquals(LocalDate.of(2026, 11, 19), groups[0].day)
        return groups[0]
    }

    // ————————————————————————————————— 断言 —————————————————————————————————

    @Test
    fun `派生量的来源取自窗口行 不是那条没有来源的实时缓冲行`() {
        val group = dayGroup()

        val source = sourceOfDayValue(group, HealthCapability.STEPS)

        assertNotNull("有值就必须有来源（PRD F-WEAR-44 ⑥）", source)
        assertEquals("HUAWEI WATCH GT 3 Pro-02D", source!!.sourceName)
        assertEquals(wearableSourceId, source.sourceId)
    }

    @Test
    fun `夹具复现了真机形态 该天最后一条就是那条没有来源的实时缓冲行`() {
        val group = dayGroup()

        val last = group.lastSampleOf(HealthCapability.STEPS)!!
        // ⚠⚠ 界面上「测于 18:45」= 这一行 ⇒ 真机截图上的 18:45 正是它
        assertEquals(at(hm(18, 45)), last.measuredAtMs)
        // ⚠ 它**天生没有来源**（驱动不写来源）⇒ 「取最后一条」必然取不到来源
        assertNull("实时缓冲行本来就没有来源", last.sourceName)
        assertEquals(UNKNOWN_SOURCE_ID, last.sourceId)
    }

    @Test
    fun `派生量的来源与当天合计出自同一批窗口行`() {
        val group = dayGroup()

        val steps = group.samples.getValue(HealthCapability.STEPS)
        // ⚠ 界面上的那个数 = Σ 窗口行增量 = 828（真机截图上的「828 步」）
        assertEquals(828.0, dayTotalOf(steps)!!, 1e-9)
        // ⚠⚠ 来源必须与**这批**窗口行同源 ⇒ 取窗口行的来源
        val windowRows = windowRowsOf(steps)
        assertEquals(8, windowRows.size)
        assertEquals(
            "来源必须等于窗口行上的来源",
            windowRows.last().sourceName,
            sourceOfDayValue(group, HealthCapability.STEPS)?.sourceName,
        )
    }

    @Test
    fun `五个指标行都有来源`() {
        val group = dayGroup()

        listOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
            HealthCapability.STEPS,
            HealthCapability.DISTANCE,
            HealthCapability.CALORIES,
        ).forEach { capability ->
            assertEquals(
                "$capability 必须有来源",
                wearableSourceName,
                sourceOfDayValue(group, capability)?.sourceName,
            )
        }
    }

    @Test
    fun `界面上派生量那三行不再逐项写来源 但值一个字都没改`() {
        val group = dayGroup()

        // ⚠⚠ 复刻 `HealthScreen.DayPage` 的接线：来源先过 `wearSourceLabel`
        //   （⚠ 这里传的是 **WEARABLE** 的 wire 串 ⇒ 不是手机传感器链
        //   ⇒ `wearSourceLabel` 直接返回**来源名快照**本身 ⇒ 纯逻辑侧可等价断言）
        fun label(capability: HealthCapability): String? {
            val source = sourceOfDayValue(group, capability)
            return source?.sourceName?.takeIf { it.isNotBlank() }
        }

        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(
                stepsUnit = "步",
                distanceUnit = "米",
                caloriesUnit = "千卡",
                stepsSource = label(HealthCapability.STEPS),
                distanceSource = label(HealthCapability.DISTANCE),
                caloriesSource = label(HealthCapability.CALORIES),
            ),
        )
        val steps = entries.single { it.metric == MetricClass.STEPS }
        val distance = entries.single { it.metric == MetricClass.DISTANCE }
        val calories = entries.single { it.metric == MetricClass.CALORIES }

        // ⚠ 值照旧（**不改当天合计的口径**）
        assertEquals("828", steps.value)
        assertEquals("644", distance.value)
        assertEquals("55.1", calories.value)
        // ⚠⚠⚠ **不再逐项写来源**（所有者 2026-11-19 裁定：健康页有**页级图例**
        //   ⇒ 指标行后面不再出现「来源：xxx」⇒ 而且逐项来源**本来就不准确**
        //   ⇒ 一个指标当天可能有多个来源的行 ⇒ 一行一个来源名描述不了那张图）
        assertNull("步数不再有来源行", steps.source)
        assertNull("活动距离不再有来源行", distance.source)
        assertNull("活动卡路里不再有来源行", calories.source)
    }

    @Test
    fun `一个窗口行都没有时 回退到其它样本的来源`() {
        // ⚠ 反向夹具：那天**只有原始行**（老数据 / 实时缓冲）⇒ 没有窗口行可依
        //   ⇒ 来源回退到「其它样本」（率值类的值就是最后一条样本的值 ⇒ 来源跟着那一条走）
        val group = dayGroup(
            stored = mapOf(
                HealthCapability.HEART_RATE to listOf(
                    rawRow(HealthCapability.HEART_RATE, at(hm(9, 0)), 70.0, sourceId = "unknown", sourceName = null),
                    rawRow(
                        HealthCapability.HEART_RATE,
                        at(hm(9, 1)),
                        73.0,
                        sourceId = "WEARABLE|huawei-watch|w1|heart-rate",
                        sourceName = "HUAWEI WATCH GT 3 Pro",
                    ),
                ),
            ),
            live = emptyMap(),
        )

        assertTrue("那天没有窗口行 ⇒ 不能从窗口行取来源", windowRowsOf(group.samples.getValue(HealthCapability.HEART_RATE)).isEmpty())
        assertEquals(
            "回退到其它样本的来源",
            "HUAWEI WATCH GT 3 Pro",
            sourceOfDayValue(group, HealthCapability.HEART_RATE)?.sourceName,
        )
    }

    @Test
    fun `整批窗口行都没有来源时不显示来源行 绝不编造`() {
        // ⚠ 老数据：窗口行已落库、但来源是空的 ⇒ 取不到就**不显示来源那一行**
        //   （⚠ 绝不返回「未知来源」这种断言 —— `wearSourceLabel` 的 KDoc）
        val group = dayGroup(
            stored = mapOf(
                HealthCapability.STEPS to stepsWindows.map { (minute, value) ->
                    windowRow(
                        HealthCapability.STEPS,
                        at(minute),
                        value,
                        sourceId = UNKNOWN_SOURCE_ID,
                        sourceName = null,
                    )
                },
            ),
            live = emptyMap(),
        )

        assertNull("取不到来源就不显示来源行", sourceOfDayValue(group, HealthCapability.STEPS))
    }

    @Test
    fun `窗口行里有些行没有来源时 取最后一条带来源的`() {
        // ⚠ 老数据的混合形态：最后一行的来源是空的 ⇒ 换一个**更可靠**的（同一批行里往前找）
        val rows = stepsWindows.map { (minute, value) ->
            val isLast = minute == hm(18, 0)
            windowRow(
                HealthCapability.STEPS,
                at(minute),
                value,
                sourceId = if (isLast) UNKNOWN_SOURCE_ID else wearableSourceId,
                sourceName = if (isLast) null else wearableSourceName,
            )
        }
        val group = dayGroup(stored = mapOf(HealthCapability.STEPS to rows), live = emptyMap())

        assertEquals(
            "同一批窗口行里换一条更可靠的来源",
            wearableSourceName,
            sourceOfDayValue(group, HealthCapability.STEPS)?.sourceName,
        )
    }

    @Test
    fun `来源必须取窗口行那一批 不许被原始行的来源串掉`() {
        // ⚠⚠ 「同一批行」的红线：值 = Σ **窗口行**增量 ⇒ 来源必须来自**窗口行**
        //   ⇒ 即便原始行（会话累计值）也带着来源，**也不许**用它（否则界面会自相矛盾：
        //   「值是 A 表算的、来源却写 B 表」）。
        val group = dayGroup(
            stored = mapOf(
                HealthCapability.STEPS to stepsWindows.map { (minute, value) ->
                    windowRow(HealthCapability.STEPS, at(minute), value)
                },
            ),
            live = mapOf(
                HealthCapability.STEPS to listOf(
                    rawRow(
                        HealthCapability.STEPS,
                        at(hm(18, 45)),
                        9999.0,
                        sourceId = "WEARABLE|other-watch|w2|steps",
                        sourceName = "别的表",
                    ),
                ),
            ),
        )

        assertEquals(
            "来源必须来自窗口行那一批",
            wearableSourceName,
            sourceOfDayValue(group, HealthCapability.STEPS)?.sourceName,
        )
    }

    @Test
    fun `数据层补过来源后 实时缓冲行也带来源 来源与值仍然同源`() {
        // ⚠⚠ **新形态**（数据层入口补过来源之后 —— `HealthRepositoryImpl.startCollecting`）：
        //   实时缓冲行**也**带来源 ⇒ 「该天最后一条」不再是「无来源行」
        //   ⇒ 但来源**仍然取自窗口行那一批** ⇒ 值（Σ 窗口行）与来源**同一批行**（换设备时也不会串）。
        val group = dayGroup(live = liveSamples(sourced = true))

        // ⚠ 实时缓冲行确实带上了来源（数据层补的那一步生效了）
        assertEquals(wearableSourceName, group.lastSampleOf(HealthCapability.STEPS)?.sourceName)
        // ⚠⚠ 但来源**取自窗口行那一批**（不是最后那条）
        val windowRows = windowRowsOf(group.samples.getValue(HealthCapability.STEPS))
        assertEquals(
            "来源必须与产生该值的窗口行同一批",
            windowRows.last().sourceName,
            sourceOfDayValue(group, HealthCapability.STEPS)?.sourceName,
        )
        // ⚠ 数值口径一个字没动（当天合计仍是 828）
        assertEquals(828.0, dayTotalOf(group.samples.getValue(HealthCapability.STEPS))!!, 1e-9)
    }

    @Test
    fun `该天没有样本时取不到来源`() {
        val group = dayGroup()

        assertNull(
            "该天没有体温样本 ⇒ 取不到来源",
            sourceOfDayValue(group, HealthCapability.TEMPERATURE),
        )
    }
}
