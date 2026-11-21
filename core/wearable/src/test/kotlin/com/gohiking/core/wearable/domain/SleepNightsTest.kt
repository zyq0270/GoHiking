package com.gohiking.core.wearable.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * **按「时间连通分量」分夜**（[SleepNights.groupByConnectedComponent]）的单元测试
 * （**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | A1 | ⚠ **相接的段算同一夜**（`[0,100)` + `[100,150)` = 一夜） | 改成按日期分组 ⇒ 失败 |
 * | A2 | ⚠ **中间有空档 ⇒ 两夜** | 合并成一夜 ⇒ 失败 |
 * | A3 | ⚠ **全非法段 ⇒ 空列表**（**不产出空夜**） | 产出一个空夜 ⇒ 失败 |
 * | A4 | ⚠ **与输入顺序无关** | 依赖输入次序 ⇒ **失败** |
 * | A5 | ⚠ 夜的**入睡 / 醒来 / 总时长** = 各段起点最小值 / **各段终点最大值** / 各段时长之和 | 取首尾跨度 ⇒ 失败 |
 * | A6 | ⚠⚠ **重叠段** ⇒ 「醒来」仍取**各段终点的最大值** | 取「末段终点」⇒ 失败 |
 *
 * ## ⚠⚠ 为什么必须有这一组测试（而不是继续用「按本地日期分组」）
 *
 * ⚠⚠ **同一物理夜的不同来源，可能算出不同的归属日**：
 * - 表侧 23:10 → 07:05 ⇒ 整段算 **11-19**；
 * - 戒指侧 00:10 → 01:00 ⇒ 算 **11-20**；
 *
 * ⇒ ⇒ 按日期分组 ⇒ **跨源同夜永远融不到一起** ⇒ ⇒ 库里落**两行**
 * ⇒ ⇒ 界面上「同一夜」出现**两遍**、时长看着像**重复计了**。
 *
 * ⇒ ⇒ **判据钉死在这里**：**重叠或相接 = 同一分量 = 同一夜**；**中间有空档 = 不同夜**。
 * ⚠ 该判据与 [mergeSleepNights] 的连通分量**完全一致**（⚠ 两条路必须同口径 ⇒ 不然读出来对不上）。
 */
class SleepNightsTest {

    // ------------------------------------------------------------------ 夹具

    /** 东八区（分钟）—— ⚠ **可注入**（⚠ 不读系统默认时区）。 */
    private val tzPlus8: Int = 480

    /** epoch 0（毫秒）= 1970-01-01T00:00:00Z。 */
    private val epoch0: Long = 0L

    /** epoch 0 在 UTC+8 下的本地日期（= 1970-01-01 08:00）。 */
    private val date19700101: LocalDate = LocalDate.parse("1970-01-01")

    /** 一段（毫秒）。 */
    private fun seg(startMs: Long, endMs: Long, stage: SleepStage? = null): SleepSegment =
        SleepSegment(startMs = startMs, endMs = endMs, stage = stage)

    // ------------------------------------------------------------------ A1 相接 = 同一夜

    @Test
    fun `相接的段算同一夜且有空档的算另一夜`() {
        // ⚠⚠ 判据：**重叠或相接 ⇒ 同一分量**；**中间有空档 ⇒ 不同分量**
        val nights = SleepNights.groupByConnectedComponent(
            segments = listOf(
                seg(0L, 100L),
                seg(100L, 150L),   // ⚠ **与上一段相接**（100 = 100）⇒ 同一夜
                seg(200L, 300L),   // ⚠ 中间**有空档**（150 → 200）⇒ 另一夜
            ),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ **两夜**（不是三夜、也不是一夜）
        assertEquals(2, nights.size)
        // ⚠ 第一夜 = `[0, 100)` + `[100, 150)`（相接 ⇒ 合成一夜）
        assertEquals(2, nights[0].segments.size)
        assertEquals(0L, nights[0].segments[0].startMs)
        assertEquals(150L, nights[0].segments[1].endMs)
        // ⚠ 第二夜 = `[200, 300)`
        assertEquals(1, nights[1].segments.size)
        assertEquals(200L, nights[1].segments[0].startMs)
        assertEquals(300L, nights[1].segments[0].endMs)
        // ⚠ `localDate` = **分量首段起点**的本地日期（⚠ 既有归属口径不变）
        assertEquals(date19700101, nights[0].localDate)
        assertEquals(date19700101, nights[1].localDate)
    }

    // ------------------------------------------------------------------ A2 空档 = 两夜

    @Test
    fun `中间有空档时分成两夜`() {
        val nights = SleepNights.groupByConnectedComponent(
            segments = listOf(
                seg(0L, 100L),
                seg(150L, 250L),
            ),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        assertEquals(2, nights.size)
        assertEquals(100L, nights[0].totalSleepMs)
        assertEquals(100L, nights[1].totalSleepMs)
        // ⚠ 两夜的**归属日可以相同**（⚠ 归属日不再决定分夜 ⇒ 只用于展示）
        assertEquals(nights[0].localDate, nights[1].localDate)
    }

    // ------------------------------------------------------------------ A3 空夜

    @Test
    fun `全是非法段时返回空列表`() {
        val nights = SleepNights.groupByConnectedComponent(
            segments = listOf(
                seg(50L, 50L),   // ⚠ 零长
                seg(80L, 60L),   // ⚠ 负长
            ),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠⚠ **不产出空夜**（⚠ 区间读法永远读不到没有区间的行 ⇒ 那是**死行**）
        assertTrue(nights.isEmpty())
    }

    // ------------------------------------------------------------------ A4 与输入顺序无关

    @Test
    fun `乱序输入与排序输入逐字相同`() {
        val segments = listOf(
            seg(0L, 100L),
            seg(100L, 150L),
            seg(200L, 300L),
        )

        val ordered = SleepNights.groupByConnectedComponent(segments, "src", tzOffsetMinutes = tzPlus8)
        val shuffled = SleepNights.groupByConnectedComponent(
            listOf(segments[2], segments[0], segments[1]),
            "src",
            tzOffsetMinutes = tzPlus8,
        )
        val reversed = SleepNights.groupByConnectedComponent(
            listOf(segments[1], segments[2], segments[0]),
            "src",
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠⚠ **逐字相同**（⇒ 不依赖输入次序）
        assertEquals(ordered, shuffled)
        assertEquals(ordered, reversed)
    }

    // ------------------------------------------------------------------ A5 夜的三个数

    @Test
    fun `入睡醒来与总时长分别取各段起点最小值各段终点最大值与各段之和`() {
        val nights = SleepNights.groupByConnectedComponent(
            segments = listOf(
                seg(0L, 100L),
                seg(100L, 150L),
                seg(200L, 300L),
            ),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ 第一夜：入睡 = 0、醒来 = 150、总时长 = 100 + 50 = 150（⚠ **不是**首尾跨度之外的东西）
        assertEquals(0L, nights[0].fallAsleepAtMs)
        assertEquals(150L, nights[0].wakeUpAtMs)
        assertEquals(150L, nights[0].totalSleepMs)
        // ⚠ 第二夜：入睡 = 200、醒来 = 300、总时长 = 100
        assertEquals(200L, nights[1].fallAsleepAtMs)
        assertEquals(300L, nights[1].wakeUpAtMs)
        assertEquals(100L, nights[1].totalSleepMs)
        // ⚠ 归属日 = **首段起点**的本地日期（⚠ 可注入偏移 ⇒ 不读系统默认时区）
        assertEquals(SleepNights.localDateOf(epoch0, tzPlus8), nights[0].localDate)
    }

    // ------------------------------------------------------------------ A6 重叠段

    @Test
    fun `重叠段时醒来取各段终点的最大值而不是末段终点`() {
        // ⚠⚠ **审查修复：SPC-4-08** —— 连通分量内**允许重叠段**（D-125 ③ 判据 = 重叠**或**相接）
        //   ⇒ ⇒ 「醒来」**必须**取**各段结束时刻的最大值**
        //   ⇒ ⇒ 取「末段终点」会把醒来**算早**（⚠ 与 `SleepSessionTest` 钉死的口径冲突）。
        val nights = SleepNights.groupByConnectedComponent(
            segments = listOf(
                // ⚠ 第一段结束得**更晚**（300），第二段结束得更早（250）⇒ 排序后「末段」≠ 最晚结束
                seg(0L, 300L),
                seg(100L, 250L),
            ),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        assertEquals(1, nights.size)
        val night = nights.single()
        assertEquals("入睡 = 各段起点最小值", 0L, night.fallAsleepAtMs)
        assertEquals("醒来 = 各段终点最大值（= 300，不是「末段终点」250）", 300L, night.wakeUpAtMs)
    }

    // ------------------------------------------------------------------ 归属日按「开始时刻」

    @Test
    fun `归属日按分量首段起点的本地日期算且可注入偏移`() {
        // ⚠ 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）
        val utc2310Local: Long = 1_795_046_400_000L + (15 * 3600 + 10 * 60) * 1000L
        // ⚠ 2026-11-19T16:30:00Z（= 本地 UTC+8 的 **2026-11-20 00:30** ⇒ **跨本地午夜**）
        val utc1630Local: Long = 1_795_046_400_000L + (16 * 3600 + 30 * 60) * 1000L

        val nights = SleepNights.groupByConnectedComponent(
            segments = listOf(
                seg(utc2310Local, utc2310Local + 1_800_000L),
                seg(utc1630Local, utc1630Local + 1_800_000L),
            ),
            sourceId = "src",
            tzOffsetMinutes = tzPlus8,
        )

        // ⚠ 两段中间**有空档**（23:40 → 00:30）⇒ ⇒ **两夜**（⚠ 夜里醒了一次）
        assertEquals(2, nights.size)
        // ⚠ 归属日 = **首段起点**那天（23:10 ⇒ 11-19）⇒ ⇒ 既有归属口径不变
        assertEquals(LocalDate.parse("2026-11-19"), nights[0].localDate)
        // ⚠ 第二夜的首段起点是 00:30 ⇒ 11-20
        assertEquals(LocalDate.parse("2026-11-20"), nights[1].localDate)
    }
}
