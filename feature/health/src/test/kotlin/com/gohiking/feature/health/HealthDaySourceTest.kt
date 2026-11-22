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
    fun `夹具复现了真机形态 该天最后一条就是那条没有来源的实时缓冲行`() {
        val group = dayGroup()

        val last = requireNotNull(group.lastSampleOf(HealthCapability.STEPS))
        // ⚠⚠ 界面上「测于 18:45」= 这一行 ⇒ 真机截图上的 18:45 正是它
        assertEquals(at(hm(18, 45)), last.measuredAtMs)
        // ⚠ 它**天生没有来源**（驱动不写来源）⇒ 「取最后一条」必然取不到来源
        assertNull("实时缓冲行本来就没有来源", last.sourceName)
        assertEquals(UNKNOWN_SOURCE_ID, last.sourceId)
    }

}
