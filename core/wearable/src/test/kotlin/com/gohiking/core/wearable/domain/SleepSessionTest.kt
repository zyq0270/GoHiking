package com.gohiking.core.wearable.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * **统一睡眠结构**（[SleepNight] / [SleepSegment] / [SleepStage]）+ **阶段优先级**的单元测试
 * （**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | 入睡 / 醒来 / 总时长**由分段推导** | 改成写死 ⇒ 失败 |
 * | 2 | **跨本地午夜按「开始时刻」归属** | 改成按**结束**时刻 ⇒ **失败** |
 * | 3 | **时区偏移可注入** | 写死偏移 ⇒ **失败** |
 * | 4 | **非法段（0 / 负长）被剔掉** | 不剔 ⇒ 失败 |
 * | 5 | **阶段覆盖度三态** | 改成布尔 ⇒ 编译失败 |
 * | 6 | 默认优先级 = **深睡优先** | 换个顺序 ⇒ 失败 |
 * | 7 | **「无阶段」优先级最低** | 把它当浅睡 ⇒ **失败** |
 * | 8 | ⚠ **醒来 = 各段结束时刻的**最大值 | 取「最后一段的结束」⇒ **失败**（分段重叠时会早于真正的醒来） |
 * | 9 | ⚠ 优先级比较是**纯函数**（**没有**进程级覆盖口子） | 加回全局可变状态 ⇒ **失败**（同样输入必须同样输出） |
 *
 * ## ⚠【2026-11-20】删掉的一条用例
 *
 * ⚠ 「按开始时刻分组后每一夜的分段只属于那一天」测的是 **`SleepNights.groupByLocalDate`**
 *   （**按本地日期分组**的旧口径）⇒ ⇒ 该函数**无任何生产调用方** ⇒ ⇒ 已删除 ⇒ ⇒ 本条一并删掉；
 * ⚠⚠ **覆盖没丢**：生产侧口径（`groupByConnectedComponent`）的同场景
 *   （23:10 起的一段 + 00:30 起的一段 ⇒ 两夜、归属日 11-19 / 11-20）
 *   已由 **`SleepNightsTest`** 的「归属日按分量首段起点的本地日期算且可注入偏移」钉死。
 */
class SleepSessionTest {

    // ------------------------------------------------------------------ 夹具（时间常量）

    /** 2026-11-19T00:00:00Z（epoch 秒）。 */
    private val utcMidnight1119Sec: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）。 */
    private val utc2310LocalSec: Long = utcMidnight1119Sec + 15 * 3600 + 10 * 60

    /** 2026-11-19T16:30:00Z（= 本地 UTC+8 的 **2026-11-20 00:30** ⇒ **跨本地午夜**）。 */
    private val utc1630LocalSec: Long = utcMidnight1119Sec + 16 * 3600 + 30 * 60

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 2026-11-19。 */
    private val date1119: LocalDate = LocalDate.parse("2026-11-19")

    /** 秒 → 毫秒。 */
    private fun ms(epochSeconds: Long): Long = epochSeconds * 1000L

    /** 一段（毫秒）。 */
    private fun seg(startMs: Long, endMs: Long, stage: SleepStage?): SleepSegment =
        SleepSegment(startMs = startMs, endMs = endMs, stage = stage)

    // ------------------------------------------------------------------ ① 结构

    @Test
    fun `入睡与醒来由分段推导`() {
        val night = SleepNight.of(
            localDate = date1119,
            segments = listOf(
                seg(1_000L, 2_000L, SleepStage.LIGHT),
                seg(5_000L, 9_000L, SleepStage.DEEP),
            ),
            sourceId = "WEARABLE|jring|ring-1|sleep",
        )

        assertEquals(1_000L, night.fallAsleepAtMs)
        assertEquals(9_000L, night.wakeUpAtMs)
        // ⚠ 总时长 = 各段时长之和（**不是首尾跨度** ⇒ 中间 3 s 的空档不计时）
        assertEquals(1_000L + 4_000L, night.totalSleepMs)
        assertEquals(2, night.segments.size)
    }

    @Test
    fun `总时长等于各段时长之和而不是首尾跨度`() {
        val night = SleepNight.of(
            localDate = date1119,
            segments = listOf(
                seg(0L, 1_000L, null),
                seg(10_000L, 11_000L, null),
            ),
            sourceId = "src",
        )

        assertEquals(2_000L, night.totalSleepMs)
        assertEquals(0L, night.fallAsleepAtMs)
        assertEquals(11_000L, night.wakeUpAtMs)
    }

    @Test
    fun `没有分段时入睡与醒来为空且总时长为零`() {
        val night = SleepNight.of(
            localDate = date1119,
            segments = emptyList(),
            sourceId = "src",
        )

        assertNull(night.fallAsleepAtMs)
        assertNull(night.wakeUpAtMs)
        assertEquals(0L, night.totalSleepMs)
        assertEquals(SleepStageCoverage.NONE, night.stageCoverage)
    }

    @Test
    fun `非法段被剔掉`() {
        val night = SleepNight.of(
            localDate = date1119,
            segments = listOf(
                seg(0L, 1_000L, SleepStage.LIGHT),
                seg(2_000L, 2_000L, SleepStage.DEEP),   // ⚠ 零长
                seg(5_000L, 4_000L, SleepStage.DEEP),   // ⚠ 负长
            ),
            sourceId = "src",
        )

        assertEquals(1, night.segments.size)
        assertEquals(1_000L, night.totalSleepMs)
        assertEquals(1_000L, night.wakeUpAtMs)
    }

    @Test
    fun `醒来时刻取各段结束时刻的最大值`() {
        // ⚠⚠ 分段**重叠**时（「按开始时刻」排序后的）**最后一段不是最晚结束的**
        //   ⇒ ⇒ 「醒来」必须取**最大结束时刻**（否则醒来时刻会**早于**真正的醒来 ⇒ 界面显示错）
        val night = SleepNight.of(
            localDate = date1119,
            segments = listOf(
                seg(0L, 200L, SleepStage.LIGHT),      // ⚠ 结束于 200
                seg(50L, 100L, SleepStage.DEEP),       // ⚠ 结束于 100（**更早**）
            ),
            sourceId = "src",
        )

        assertEquals(0L, night.fallAsleepAtMs)
        // ⚠⚠ **200**（不是「最后一段的结束」100）
        assertEquals(200L, night.wakeUpAtMs)
    }

    @Test
    fun `乱序的分段会被按开始时刻排序`() {
        val night = SleepNight.of(
            localDate = date1119,
            segments = listOf(
                seg(5_000L, 6_000L, null),
                seg(0L, 1_000L, null),
            ),
            sourceId = "src",
        )

        assertEquals(0L, night.segments[0].startMs)
        assertEquals(5_000L, night.segments[1].startMs)
        assertEquals(0L, night.fallAsleepAtMs)
    }

    // ------------------------------------------------------------------ ② 归属口径

    @Test
    fun `跨本地午夜的分段按开始时刻归属到那一天`() {
        // ⚠ 2026-11-19 23:10 → 2026-11-20 07:05（本地 UTC+8）⇒ **跨本地午夜**
        val segment = seg(ms(utc2310LocalSec), ms(utc2310LocalSec + 28_500L), null)

        val night = SleepNights.nightOf(
            segments = listOf(segment),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        assertNotNull(night)
        // ⚠⚠ **按开始时刻归属** ⇒ 11-19（若改成按结束时刻 ⇒ 会变成 11-20 ⇒ **这条测试会红**）
        assertEquals("2026-11-19", requireNotNull(night).localDate.toString())
        assertEquals(ms(utc2310LocalSec), night.fallAsleepAtMs)
        assertEquals(ms(utc2310LocalSec + 28_500L), night.wakeUpAtMs)
    }

    @Test
    fun `换时区偏移后归属日期随之变化`() {
        // ⚠ 2026-11-19T16:30Z ⇒ UTC+8 是 **11-20 00:30**；UTC 是 **11-19 16:30**
        val segment = seg(ms(utc1630LocalSec), ms(utc1630LocalSec + 1_800L), null)

        val plus8 = SleepNights.nightOf(listOf(segment), "src", tzOffsetMinutes = tzPlus8)
        val utc = SleepNights.nightOf(listOf(segment), "src", tzOffsetMinutes = 0)

        // ⚠⚠ **换偏移 ⇒ 结果跟着变** ⇒ 证明换算**不是写死的**
        assertEquals("2026-11-20", requireNotNull(plus8).localDate.toString())
        assertEquals("2026-11-19", requireNotNull(utc).localDate.toString())
    }

    @Test
    fun `没有合法段时不造空夜`() {
        val night = SleepNights.nightOf(
            segments = listOf(seg(10L, 10L, null), seg(20L, 10L, null)),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        assertNull(night)
        // ⚠⚠ **生产侧**的分夜（`groupByConnectedComponent`）在「没有合法段 ⇒ 空列表」上的钉死
        //   在 `SleepNightsTest`（A3「全是非法段时返回空列表」）⇒ ⇒ 这里不再重复一份。
    }

    // ------------------------------------------------------------------ ③ 阶段与优先级

    @Test
    fun `阶段覆盖度是三态`() {
        val none = SleepNight.of(date1119, listOf(seg(0L, 1L, null)), "src")
        val partial = SleepNight.of(
            date1119,
            listOf(seg(0L, 1L, null), seg(1L, 2L, SleepStage.DEEP)),
            "src",
        )
        val full = SleepNight.of(
            date1119,
            listOf(seg(0L, 1L, SleepStage.LIGHT), seg(1L, 2L, SleepStage.DEEP)),
            "src",
        )

        assertEquals(SleepStageCoverage.NONE, none.stageCoverage)
        assertEquals(SleepStageCoverage.PARTIAL, partial.stageCoverage)
        assertEquals(SleepStageCoverage.FULL, full.stageCoverage)
    }

    @Test
    fun `默认优先级是深睡优先`() {
        // ⚠⚠ 「睡眠中（深浅未分）」排**最后**（= 最弱）—— 审查修复：D-148
        //   ⇒ ⇒ 融合时**永远让位**给更具体的阶段（⚠ 不会用「在睡」盖掉「深睡」）
        assertEquals(
            listOf(
                SleepStage.DEEP,
                SleepStage.LIGHT,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
            DEFAULT_SLEEP_STAGE_PRIORITY,
        )
        // ⚠ 下标越小优先级越高
        assertTrue(SleepStagePriority.rankOf(SleepStage.DEEP) < SleepStagePriority.rankOf(SleepStage.LIGHT))
        assertTrue(SleepStagePriority.rankOf(SleepStage.LIGHT) < SleepStagePriority.rankOf(SleepStage.REM))
        assertTrue(SleepStagePriority.rankOf(SleepStage.REM) < SleepStagePriority.rankOf(SleepStage.AWAKE))
        assertTrue(SleepStagePriority.isHigher(SleepStage.DEEP, SleepStage.AWAKE))
    }

    @Test
    fun `没有阶段的优先级最低会让位`() {
        // ⚠⚠ 「无阶段」比**任何**真实阶段都低（红线：不编数据 ⇒ 不许把它当成浅睡）
        assertTrue(SleepStagePriority.isHigher(SleepStage.DEEP, null))
        assertTrue(SleepStagePriority.isHigher(SleepStage.AWAKE, null))
        assertTrue(SleepStagePriority.isHigher(SleepStage.LIGHT, null))
        // ⚠ 两个「无阶段」相等（⇒ 不会分出胜负 ⇒ 结果确定）
        assertEquals(0, SleepStagePriority.compare(null, null))
        assertEquals(Int.MAX_VALUE, SleepStagePriority.rankOf(null))
    }

    @Test
    fun `优先级比较是纯函数不受进程级状态影响`() {
        // ⚠⚠ **没有**进程级覆盖口子了（那套 `overrideWith` / `clearOverride` 已删）
        //   ⇒ ⇒ 优先级表恒为领域常量 [DEFAULT_SLEEP_STAGE_PRIORITY]
        //   ⇒ ⇒ 需要别的顺序 ⇒ **显式传** `order`（调用点自己看得见、自己负责）。
        val custom = listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.REM, SleepStage.DEEP)

        // ⚠ 显式传表 ⇒ 纯函数：同样输入 ⇒ 同样输出
        assertTrue(SleepStagePriority.isHigher(SleepStage.AWAKE, SleepStage.DEEP, custom))
        assertFalse(SleepStagePriority.isHigher(SleepStage.DEEP, SleepStage.AWAKE, custom))

        // ⚠ 默认口径恒为领域常量 ⇒ 调多少次都一样（**不受任何外部状态影响**）
        repeat(3) {
            assertEquals(0, SleepStagePriority.rankOf(SleepStage.DEEP))
            assertEquals(3, SleepStagePriority.rankOf(SleepStage.AWAKE))
            assertTrue(SleepStagePriority.isHigher(SleepStage.DEEP, SleepStage.AWAKE))
        }
    }
}
