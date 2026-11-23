package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **阶段组装层（解析器）**的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **未标定 ⇒ 所有段的 `stage` 都是 `null`** | 改成「产出 LIGHT」⇒ **红** |
 * | 2 | **未标定 ⇒ 阶段覆盖度 = `NONE`**（界面走降级形态） | 改成 `PARTIAL` ⇒ 红 |
 * | 3 | **跨本地午夜按「开始时刻」归属** | 改成按结束时刻 ⇒ **红** |
 * | 4 | **换时区偏移 ⇒ 归属随之变化** | 写死偏移 ⇒ **红** |
 * | 5 | **区间外的分钟不产特征** | 区间外也产 ⇒ 红 |
 * | 6 | **确定性**（同输入两次结果相同） | 用了集合迭代顺序 ⇒ 红 |
 * | 7 | **标定后能产出阶段** | 分档断了 ⇒ 红 |
 * | 8 | ⚠ **分夜 = 时间连通分量**（不再按本地日期分组） | 改回按日期分组 ⇒ 红 |
 * | 9 | ⚠ **空夜不产出**（D-125 ②） | 又造一个空夜 ⇒ 红 |
 * | 10 | ⚠ **生产入口**（[SleepStageResolver.resolveStagedNights]）能打出阶段 | 入口没接线 ⇒ 红 |
 */
class SleepStageResolverTest {

    // ------------------------------------------------------------------ 夹具

    /** 2026-11-19T00:00:00Z。 */
    private val utcMidnight1119: Long = 1_795_046_400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 23:10）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    /** 2026-11-19T16:30:00Z（= 本地 UTC+8 的 2026-11-20 00:30 ⇒ **跨本地午夜**）。 */
    private val utc1630Local: Long = utcMidnight1119 + 16 * 3600 + 30 * 60

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 来源 wire 串。 */
    private val sourceId = "KIND|HUAWEI_WATCH|test-device|sleep"

    /** 一条在睡区间。 */
    private fun segment(start: Long, end: Long) = SleepStateSegment(
        startEpochSeconds = start,
        endEpochSeconds = end,
        unknownFieldA = 0,
        unknownFieldB = 0,
    )

    /** 一个 `sleep_data.bin` 的解析结果（**无数据** ⇒ 体动与 HRV 都不可用）。 */
    private fun emptyData() = SleepDataParseResult(
        accRecords = emptyList(),
        ppgRecords = emptyList(),
        unknownTypeCount = 0,
        failureOffset = null,
        failureReason = null,
        consumedBytes = 0,
    )

    /** 一份「已标定」的配置。 */
    private fun calibrated() = SleepStageCalibration.uncalibrated().copy(
        state = SleepCalibrationState.CALIBRATED,
        weights = SleepDepthWeights(
            baseScore = 50,
            activityWeight = 40.0,
            rmssdWeight = 20.0,
            heartRateWeight = 20.0,
            rmssdReferenceMs = 50.0,
            heartRateReferenceBpm = 80.0,
        ),
        thresholds = SleepStageThresholds(deepThreshold = 80, lightThreshold = 1),
    )

    /**
     * 解包 [SleepStageResolver.resolveNight] 的结果。
     *
     * ⚠ 审查修复后该方法返回 `SleepStageResolution?`（**没有合法段 ⇒ null**，
     * 不再造一个 1970-01-01 的空夜）⇒ 测试里逐个 `!!` 既违反 detekt 规则，
     * 也会把「本该有夜却拿到 null」变成 NPE 而不是清晰的断言失败。
     */
    private fun requireNight(
        segments: List<SleepStateSegment>,
        data: SleepDataParseResult = emptyData(),
        calibration: SleepStageCalibration = SleepStageCalibration.uncalibrated(),
        tzOffsetMinutes: Int = tzPlus8,
    ): SleepStageResolution {
        val resolution = SleepStageResolver.resolveNight(
            segments = segments,
            data = data,
            calibration = calibration,
            tzOffsetMinutes = tzOffsetMinutes,
            sourceId = sourceId,
        )
        return requireNotNull(resolution) { "给定的在睡区间应当解析出一夜，实际返回 null" }
    }

    // ------------------------------------------------------------------ ① 未标定

    @Test
    fun `未标定时所有段的阶段都是睡眠中`() {
        // ⚠⚠ **反向验证**：把「未标定 ⇒ 只产 ASLEEP」改成「产出 LIGHT / DEEP」
        //   ⇒ ⇒ **这条测试必须红**（⚠ 那才是断言深浅 = 编数据）
        val resolution = requireNight(
            segments = listOf(segment(utc2310Local, utc2310Local + 3600)),
        )

        assertTrue(resolution.night.segments.isNotEmpty())
        assertTrue(
            "未标定 ⇒ 每一段的 stage 都必须是 ASLEEP（不许深睡 / 浅睡 / REM / 清醒）",
            resolution.night.segments.all { it.stage == SleepStage.ASLEEP },
        )
    }

    @Test
    fun `未标定时阶段覆盖度是FULL`() {
        val resolution = requireNight(
            segments = listOf(segment(utc2310Local, utc2310Local + 3600)),
        )

        assertEquals(SleepStageCoverage.FULL, resolution.night.stageCoverage)
    }

    @Test
    fun `未标定时标量全部不可用`() {
        val resolution = requireNight(
            segments = listOf(segment(utc2310Local, utc2310Local + 3600)),
        )

        assertTrue(resolution.scalars.isNotEmpty())
        assertTrue(resolution.scalars.all { it.value == null })
        assertTrue(
            resolution.scalars.all { it.reason == SleepScalarUnavailableReason.NOT_CALIBRATED },
        )
    }

    // ------------------------------------------------------------------ ② 归属

    @Test
    fun `跨本地午夜的分段按开始时刻归属到那一天`() {
        // ⚠ 23:10 → 第二天 07:05（本地 UTC+8）⇒ **跨本地午夜**
        val resolution = requireNight(
            segments = listOf(segment(utc2310Local, utc2310Local + 28500)),
        )

        // ⚠⚠ **按开始时刻归属** ⇒ 11-19
        //    （若改成按结束时刻 ⇒ 会变成 11-20 ⇒ **这条测试会红**）
        assertEquals("2026-11-19", resolution.night.localDate.toString())
    }

    @Test
    fun `换时区偏移后归属日期随之变化`() {
        // ⚠ 2026-11-19T16:30Z ⇒ UTC+8 是 **11-20 00:30**；UTC 是 **11-19 16:30**
        val segments = listOf(segment(utc1630Local, utc1630Local + 1800))

        val plus8 = requireNight(
            segments = segments,
        )
        val utc = requireNight(
            segments = segments,
            tzOffsetMinutes = 0,
        )

        assertEquals("2026-11-20", plus8.night.localDate.toString())
        assertEquals("2026-11-19", utc.night.localDate.toString())
    }

    @Test
    fun `中间有空档的两段分成两夜`() {
        // ⚠⚠ **审查修复：STD-4-04 / SPC-4-06** —— 原来的 `resolveByLocalDate` API **已删除**
        //   （它把「按本地日期分组 = 分夜」钉成了契约 ⇒ 与 DEV §9.3 **D-125** ②③ 矛盾：
        //   **一个连通分量 = 一夜** ⇒ 跨午夜的一夜**不许**被切成两夜）。
        // ⇒ ⇒ 现在改用**连通分量**口径（生产入口 [SleepStageResolver.resolveStagedNights]）。
        val nights = SleepStageResolver.resolveStagedNights(
            segments = listOf(
                segment(utc2310Local, utc2310Local + 1800),
                segment(utc1630Local, utc1630Local + 1800),
            ),
            data = emptyData(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        // ⚠ 两段之间**有空档** ⇒ ⇒ 两个连通分量 ⇒ ⇒ 两夜（⚠ 这是**有意的**）
        assertEquals(2, nights.size)
        assertEquals("2026-11-19", nights[0].localDate.toString())
        assertEquals("2026-11-20", nights[1].localDate.toString())
    }

    @Test
    fun `跨午夜但连续的一段只算一夜`() {
        // ⚠⚠ **反向验证点**：改回「按本地日期分组」⇒ 这里会被切成两夜 ⇒ **本用例必红**
        //   （23:10 → 次日 00:30 **本地** ⇒ 跨了午夜，但**时间上连续** ⇒ 同一夜）
        val nights = SleepStageResolver.resolveStagedNights(
            segments = listOf(
                segment(utc2310Local, utc2310Local + 1800),
                segment(utc2310Local + 1800, utc2310Local + 3600),
            ),
            data = emptyData(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        assertEquals("时间连通 ⇒ 只有一夜", 1, nights.size)
        assertEquals("2026-11-19", nights.single().localDate.toString())
    }

    /**
     * ⚠⚠ **分钟网格级落库：区间被**完整覆盖**（审查修复：**D-150**）。
     *
     * ⚠⚠ **旧口径**的问题（这三条各自都会红）：
     * ① 区间的**头部**（`startMs` → 第一个整分钟）**整段丢失**（最多 59 秒/段）；
     * ② 两段相接时 ⇒ 中间出现**人为空洞**（界面读成「中途醒来」）；
     * ③ ⇒ 落库**总时长偏少**、入睡时刻**被推后**。
     *
     * ⚠ **本例**：两段相接 `[100s, 200s)` + `[200s, 300s)`（⚠ 起点都不在整分钟上）
     *   ⇒ ⇒ 落库分段必须**首尾相接、无空洞、覆盖完整 200 秒**。
     */
    @Test
    fun `分钟网格级落库完整覆盖区间且段间无空洞`() {
        val nights = SleepStageResolver.resolveStagedNights(
            segments = listOf(
                segment(100L, 200L),
                segment(200L, 300L),
            ),
            data = emptyData(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        val segments = nights.single().segments
        // ⚠⚠ **总时长 = 区间总长**（200 秒）⇒ 既不丢头部、也不出空洞
        assertEquals("总时长必须等于区间总长（200 秒）", 200_000L, nights.single().totalSleepMs)
        // ⚠⚠ **分段首尾相接**（不许有空洞）
        segments.zipWithNext { a, b ->
            assertEquals("分段之间不许有空洞", a.endMs, b.startMs)
        }
        // ⚠⚠ **第一段必须从区间起点开始**（头部不许被截掉）
        assertEquals("头部不许被截掉", 100_000L, segments.first().startMs)
        // ⚠⚠ **最后一段必须到区间末尾**
        assertEquals("尾部不许被截掉", 300_000L, segments.last().endMs)
    }

    // ------------------------------------------------------------------ ③ 特征与段

    @Test
    fun `区间外的分钟不产特征`() {
        val resolution = requireNight(
            segments = listOf(
                segment(utc2310Local, utc2310Local + 180),
                segment(utc2310Local + 3600, utc2310Local + 3660),
            ),
        )

        // ⚠ 3 分钟 + 1 分钟 = 4（⚠ 中间那 57 分钟**不产**）
        assertEquals(4, resolution.features.size)
        assertTrue(resolution.features.all { it.startMs % 60_000L == 0L })
    }

    @Test
    fun `分段按开始时刻升序且不重叠`() {
        val resolution = requireNight(
            segments = listOf(
                segment(utc2310Local + 3600, utc2310Local + 3660),
                segment(utc2310Local, utc2310Local + 180),
            ),
        )

        val starts = resolution.night.segments.map { it.startMs }
        assertEquals(starts.sorted(), starts)
        for (index in 1 until resolution.night.segments.size) {
            assertTrue(
                "分段不许重叠",
                resolution.night.segments[index].startMs >= resolution.night.segments[index - 1].endMs,
            )
        }
    }

    // ------------------------------------------------------------------ ④ 标定后

    @Test
    fun `标定后能产出阶段`() {
        val resolution = requireNight(
            segments = listOf(segment(utc2310Local, utc2310Local + 180)),
            calibration = calibrated(),
        )

        assertTrue(resolution.night.segments.isNotEmpty())
        assertTrue(
            "标定后不应再有 null 阶段",
            resolution.night.segments.none { it.stage == null },
        )
        assertEquals(SleepStageCoverage.FULL, resolution.night.stageCoverage)
        // ⚠⚠ **永不 REM**
        assertTrue(resolution.night.segments.none { it.stage == SleepStage.REM })
    }

    // ------------------------------------------------------------------ ⑤ 确定性

    @Test
    fun `同样输入两次结果相同`() {
        val segments = listOf(segment(utc2310Local, utc2310Local + 180))
        val data = SleepDataParseResult(
            accRecords = listOf(
                SleepAccRecord(utc2310Local, 0xFFFF, 6),
                SleepAccRecord(utc2310Local + 64, 0x8000, 6),
            ),
            ppgRecords = emptyList(),
            unknownTypeCount = 0,
            failureOffset = null,
            failureReason = null,
            consumedBytes = 0,
        )

        val first = requireNight(
            segments = segments,
            data = data,
            calibration = calibrated(),
        )
        val second = requireNight(
            segments = segments,
            data = data,
            calibration = calibrated(),
        )

        assertEquals(first.night, second.night)
        assertEquals(first.features, second.features)
        assertEquals(first.scalars, second.scalars)
    }

    @Test
    fun `没有区间时不产出夜`() {
        // ⚠⚠ **审查修复：SPC-4-09** —— 原用例断言「没有区间时**产出一夜**但没有分段」
        //   ⇒ ⇒ 与「**空夜一律丢弃**」（DEV §9.3 **D-125** ② / PRD §6.11.7 ③）**方向相反**
        //   ⇒ ⇒ 改写为「**空夜不产出**」：生产入口对空输入返回**空列表**。
        val nights = SleepStageResolver.resolveStagedNights(
            segments = emptyList(),
            data = emptyData(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        assertTrue("没有区间 ⇒ 不产出任何夜", nights.isEmpty())
    }

    // ------------------------------------------------------------------ ⑥ 生产入口

    @Test
    fun `生产入口能给一夜打上阶段`() {
        // ⚠⚠ **审查修复：SPC-3-01** —— 阶段自算链路**接上线**（此前**零生产调用方**）
        //   ⇒ ⇒ 表侧睡眠不再永远 `stage = null`。
        val nights = SleepStageResolver.resolveStagedNights(
            segments = listOf(segment(utc2310Local, utc2310Local + 180)),
            data = emptyData(),
            calibration = calibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        assertEquals(1, nights.size)
        val night = nights.single()
        assertTrue(night.segments.isNotEmpty())
        assertEquals(SleepStageCoverage.FULL, night.stageCoverage)
        // ⚠⚠ **永不产 REM**
        assertTrue(night.segments.none { it.stage == SleepStage.REM })
    }

    @Test
    fun `生产入口在未标定时阶段恒为睡眠中`() {
        val nights = SleepStageResolver.resolveStagedNights(
            segments = listOf(segment(utc2310Local, utc2310Local + 180)),
            data = emptyData(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        assertEquals(1, nights.size)
        assertTrue(nights.single().segments.all { it.stage == SleepStage.ASLEEP })
        assertEquals(SleepStageCoverage.FULL, nights.single().stageCoverage)
    }

    // ------------------------------------------------------------------ ⑦ 缺失即缺失

    @Test
    fun `单夜入口在空输入时返回null而不是1970年的一夜`() {
        // ⚠⚠ **审查修复**：原实现用 `earliestStart(intervals) ?: 0L` 兜底 ⇒ 空输入会造出
        //   `localDate = 1970-01-01`、`totalSleepMs = 0`、`segments = []` 的「一夜」。
        //   那正是本文件 KDoc 承诺「没有合法段 ⇒ 空列表」的反面，也是 `SleepNights` 里
        //   说的「永远读不出来的死行」（1970 归属日）。
        val resolution = SleepStageResolver.resolveNight(
            segments = emptyList(),
            data = emptyData(),
            calibration = SleepStageCalibration.uncalibrated(),
            tzOffsetMinutes = tzPlus8,
            sourceId = sourceId,
        )

        assertNull("没有在睡区间 ⇒ 必须返回 null（绝不编一个 1970 年的夜）", resolution)
    }

    @Test
    fun `单夜入口与生产入口对空输入的口径一致`() {
        // 两个入口对「空输入」必须给同一个答案：生产入口 = 空列表，单夜入口 = null。
        assertTrue(
            SleepStageResolver.resolveStagedNights(
                segments = emptyList(),
                data = emptyData(),
                calibration = SleepStageCalibration.uncalibrated(),
                tzOffsetMinutes = tzPlus8,
                sourceId = sourceId,
            ).isEmpty(),
        )
        assertNull(
            SleepStageResolver.resolveNight(
                segments = emptyList(),
                data = emptyData(),
                calibration = SleepStageCalibration.uncalibrated(),
                tzOffsetMinutes = tzPlus8,
                sourceId = sourceId,
            ),
        )
    }
}
