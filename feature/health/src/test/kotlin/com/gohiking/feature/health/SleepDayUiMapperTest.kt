package com.gohiking.feature.health

import com.gohiking.core.data.repository.SleepNightRecord
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠的「窗口 → 融合 → 归属 → 界面模型」单测**（健康页睡眠读路径；PRD `F-WEAR-44` ㉔）。
 *
 * ## ⭐⭐ 这份测试钉死的是**新口径**（所有者裁定 2026-11-20「支持多个睡眠段、多个来源」）
 *
 * | # | 场景 | 钉死的事 |
 * |---|---|---|
 * | D1 | 窗口内 = 夜间觉 23:10(D-1)→07:05(D) + 白天补觉 13:00→14:00，页面 = D | **两段觉都在**、总时长 = 两者之和、两端标注 = 图的域 |
 * | D2 | 只有 23:10(D)→07:05(D+1)，页面 = D | **`null`**（⚠ 它归 D+1） |
 * | D3 | 只有 23:10(D-1)→07:05(D)，页面 = D | **有值**（⚠ 证明**不是**按归属日过滤） |
 * | D4 | 两个源**重叠**（一源无阶段、一源 DEEP） | 重叠区 stage = **DEEP**；总时长 = **并集**（⚠ 不是各源之和 / 不是某一源的值 / 不是首尾跨度） |
 * | D5 | 两个源**不重叠** | 两源的段都在；总时长 = **两源之和** |
 * | D6 | 窗口内无任何夜 | **`null`** |
 * | D7 | 旧的「取最新落库那条」（`latestSleepRecordOf`） | ⚠ **已删除**（⚠ 择一 = 丢掉第二个来源 ⇒ 违反裁定）⇒ 它的单测一并删 |
 *
 * ## ⚠⚠ 反向验证（改实现 ⇒ 这些测试必须失败）
 *
 * - 把归属改回「**入睡那天**」⇒ D1 / D2 / D3 **必须失败**；
 * - 把「区间融合」改回「**择一**」（挑最新落库那条）⇒ D4 / D5 **必须失败**；
 * - 在界面层**再裁一次**重叠段 ⇒ D4 **必须失败**（⚠ 裁一次 = 丢一段阶段 = 界面编数据）。
 */
class SleepDayUiMapperTest {

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /** 那一晚的**时区**（东八区）。 */
    private val tz: ZoneOffset = ZoneOffset.ofTotalSeconds(480 * 60)

    /** 那一晚的**时区偏移**（分钟；⚠ 落库时记下来的那个）。 */
    private val tzOffsetMinutes: Int = 480

    /** 页面当前那一页的日期（**D**）。 */
    private val day: LocalDate = LocalDate.of(2026, 11, 20)

    /** **D-1**（昨天）。 */
    private val previousDay: LocalDate = LocalDate.of(2026, 11, 19)

    /** **D+1**（明天）。 */
    private val nextDay: LocalDate = LocalDate.of(2026, 11, 21)

    /** 某个当地时刻 → epoch 毫秒。 */
    private fun msOf(date: LocalDate, hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).toInstant(tz).toEpochMilli()

    // ⚠ 夜间觉：**23:10(D-1) → 07:05(D)**（⚠ 跨本地午夜 ⇒ ⚠ 旧口径按「归属日」根本读不到）
    private val nightFallMs: Long = msOf(previousDay, 23, 10)
    private val nightWakeMs: Long = msOf(day, 7, 5)

    // ⚠ 白天补觉：**13:00(D) → 14:00(D)**
    private val napFallMs: Long = msOf(day, 13, 0)
    private val napWakeMs: Long = msOf(day, 14, 0)

    // ⚠ 跨到明天的那一夜：**23:10(D) → 07:05(D+1)**（⚠ 它归 **D+1**）
    private val nextNightFallMs: Long = msOf(day, 23, 10)
    private val nextNightWakeMs: Long = msOf(nextDay, 7, 5)

    // ⚠ D4 用：**源 A = 22:00(D-1) → 05:00(D)**（无阶段）、**源 B = 01:00(D) → 07:00(D)**（DEEP）
    private val aFallMs: Long = msOf(previousDay, 22, 0)
    private val aWakeMs: Long = msOf(day, 5, 0)
    private val bFallMs: Long = msOf(day, 1, 0)
    private val bWakeMs: Long = msOf(day, 7, 0)

    /** 造一段（阶段可空 ⇒ 降级形态）。 */
    private fun segment(
        startMs: Long,
        endMs: Long,
        stage: SleepStage? = null,
    ): SleepSegment = SleepSegment(startMs = startMs, endMs = endMs, stage = stage)

    /** 造一条落库记录（⚠ 默认 = **没有阶段** ⇒ 华为表那种形态）。 */
    private fun record(
        segments: List<SleepSegment>,
        localDate: LocalDate = day,
        sourceId: String = "WEARABLE|huawei-watch|dev-1|sleep",
        tzOffsetMinutes: Int = this.tzOffsetMinutes,
        updatedAtMs: Long = 1_000L,
    ): SleepNightRecord = SleepNightRecord(
        night = SleepNight.of(
            localDate = localDate,
            segments = segments,
            sourceId = sourceId,
            sourceName = "HUAWEI WATCH GT 3 Pro",
        ),
        tzOffsetMinutes = tzOffsetMinutes,
        updatedAtMs = updatedAtMs,
    )

    /** 某一时刻落在哪一段上 ⇒ 那段的阶段（⚠ 落在空档里 ⇒ null）。 */
    private fun SleepDayUiModel.stageAt(timeMs: Long): SleepStage? =
        segments.firstOrNull { it.startMs <= timeMs && timeMs < it.endMs }?.stage

    // ——————————————————————————— ① D1：多段觉都归这一天 ———————————————————————————

    @Test
    fun `窗口内的夜间觉与白天补觉都归这一天`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                // ⚠ 夜间觉：**开始时刻在 D-1**（⚠ 旧口径按「归属日」⇒ 它算 11-19）
                record(
                    segments = listOf(segment(nightFallMs, nightWakeMs)),
                    localDate = previousDay,
                    sourceId = "WEARABLE|huawei-watch|dev-1|sleep",
                ),
                // ⚠ 白天补觉：**完全在 D 里**
                record(
                    segments = listOf(segment(napFallMs, napWakeMs)),
                    localDate = day,
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        )

        assertNotNull("⚠ 夜间觉 + 补觉都归这一天 ⇒ 有值", model)
        assertEquals(
            "⚠ 两段觉的**全部段**都在（⚠ 画在一条时间轴上）",
            listOf(nightFallMs, nightWakeMs, napFallMs, napWakeMs),
            requireNotNull(model).segments.flatMap { listOf(it.startMs, it.endMs) },
        )
        assertEquals(
            "⚠ 总时长 = 夜间觉 + 补觉（⚠ 各分量互不重叠 ⇒ 之和 = 并集）",
            (nightWakeMs - nightFallMs) + (napWakeMs - napFallMs),
            model.totalSleepDurationMs,
        )
        assertEquals("⚠ 入睡 = 最早入睡（夜间觉那一头）", nightFallMs, model.fallAsleepAtMs)
        assertEquals("⚠ 醒来 = 最晚醒来（补觉那一头）", napWakeMs, model.wakeUpAtMs)
    }

    @Test
    fun `两端标注与图的域逐字一致`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(segments = listOf(segment(nightFallMs, nightWakeMs)), localDate = previousDay),
                record(
                    segments = listOf(segment(napFallMs, napWakeMs)),
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        val domain = sleepTimelineDomainOf(model.segments, model.fallAsleepAtMs, model.wakeUpAtMs)
        assertNotNull("⚠ 有段 ⇒ 有域", domain)
        assertEquals(
            "⚠⚠ 左端标注必须与图的域**逐字一致**（不许「右端标 07:05 而图延伸到 14:00」）",
            model.fallAsleepAtMs,
            domain?.first,
        )
        assertEquals(
            "⚠⚠ 右端标注必须与图的域**逐字一致**",
            model.wakeUpAtMs,
            domain?.last,
        )
    }

    // ——————————————————————————— ② D2：跨到明天的夜不归这一天 ———————————————————————————

    @Test
    fun `只读到跨到明天的那一夜时这一天是空的`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(segments = listOf(segment(nextNightFallMs, nextNightWakeMs)), localDate = day),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        )

        assertNull(
            "⚠ 23:10(D) → 07:05(D+1) 的醒来时刻在 D+1 ⇒ **不归 D** ⇒ 这一页是空态",
            model,
        )
    }

    // ——————————————————————————— ③ D3：不是按归属日过滤 ———————————————————————————

    @Test
    fun `不是按归属日过滤`() {
        // ⚠ 这一夜的「归属日」按旧口径（按开始时刻）= **D-1**
        //   ⇒ ⇒ 若还按归属日过滤，页面 D 上**读不到它** ⇒ 这里必须**有值**
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(segments = listOf(segment(nightFallMs, nightWakeMs)), localDate = previousDay),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        )

        assertNotNull("⚠⚠ 夜间觉（开始于 D-1）必须归 D（⚠ 证明不是按归属日过滤）", model)
        assertEquals("⚠ 醒来 = 07:05(D)", nightWakeMs, requireNotNull(model).wakeUpAtMs)
        assertEquals("⚠ 入睡 = 23:10(D-1)", nightFallMs, model.fallAsleepAtMs)
    }

    // ——————————————————————————— ④ D4：两源重叠 ———————————————————————————

    @Test
    fun `两个来源重叠时重叠区按阶段优先级`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                // ⚠ 源 A：**没有阶段**（华为表那种形态）
                record(
                    segments = listOf(segment(aFallMs, aWakeMs)),
                    sourceId = "WEARABLE|huawei-watch|dev-1|sleep",
                ),
                // ⚠ 源 B：**有阶段**（戒指那种形态）
                record(
                    segments = listOf(segment(bFallMs, bWakeMs, SleepStage.DEEP)),
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        )

        assertNotNull(model)
        assertEquals(
            "⚠⚠ 重叠区归**深睡**那一侧（⚠ 「无阶段」= 最低档 ⇒ 让位）",
            SleepStage.DEEP,
            requireNotNull(model).stageAt(bFallMs),
        )
        assertNull(
            "⚠ 非重叠的那头原样保留（⚠ 源 A 的那截仍是无阶段）",
            model.stageAt(aFallMs),
        )
    }

    /**
     * ⚠⚠ **传进来的阶段优先级真的生效**（审查整改：**D-151**）。
     *
     * ⚠ **背景**：「数据仲裁」页让用户排「睡眠阶段优先级」⇒ ⇒ 读路径必须把**那一份**
     *   传进合并侧 ⇒ ⇒ 否则那个旋钮就是**假旋钮**。
     * ⚠ 本例：缺省顺序（深睡优先）⇒ 取深睡；⚠ 用户把「浅睡」排前面 ⇒ 取浅睡。
     */
    @Test
    fun `传进来的阶段优先级真的改变重叠区的择优`() {
        val records = listOf(
            record(
                segments = listOf(segment(aFallMs, aWakeMs, SleepStage.DEEP)),
                sourceId = "WEARABLE|huawei-watch|dev-1|sleep",
            ),
            record(
                segments = listOf(segment(bFallMs, bWakeMs, SleepStage.LIGHT)),
                sourceId = "WEARABLE|ring|ring-1|sleep",
            ),
        )

        val byDefault = sleepDayUiModelOfWindow(
            records = records,
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        )
        val byUserOrder = sleepDayUiModelOfWindow(
            records = records,
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
            stagePriority = listOf(
                SleepStage.LIGHT,
                SleepStage.DEEP,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
        )

        assertEquals(
            "缺省顺序（深睡优先）⇒ 重叠区取深睡",
            SleepStage.DEEP,
            requireNotNull(byDefault).stageAt(bFallMs),
        )
        assertEquals(
            "用户把浅睡排到深睡前面 ⇒ 重叠区取浅睡（⚠ 旋钮真的有用）",
            SleepStage.LIGHT,
            requireNotNull(byUserOrder).stageAt(bFallMs),
        )
    }

    @Test
    fun `两个来源重叠时总时长是并集不是各源之和`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(segments = listOf(segment(aFallMs, aWakeMs))),
                record(
                    segments = listOf(segment(bFallMs, bWakeMs, SleepStage.DEEP)),
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                ),
                // ⚠ 第三个来源 = **白天补觉**（⚠ 与前两个**有空档** ⇒ 另一个分量）
                record(
                    segments = listOf(segment(napFallMs, napWakeMs)),
                    sourceId = "WEARABLE|huawei-watch|dev-1|sleep",
                    updatedAtMs = 2_000L,
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        // ⚠ 两个重叠的源 ⇒ 融合后的**并集** = [22:00(D-1), 07:00(D)]（⚠ 重叠区只算一次）
        val overlapUnionMs = bWakeMs - aFallMs
        assertEquals(
            "⚠⚠ 总时长 = **融合后的并集**（⚠ 重叠区只算一次 + 补觉那段也算）",
            overlapUnionMs + (napWakeMs - napFallMs),
            model.totalSleepDurationMs,
        )
        assertTrue(
            "⚠⚠ 绝不是**各源之和**（⚠ 那样重叠区被计两次）",
            model.totalSleepDurationMs !=
                (aWakeMs - aFallMs) + (bWakeMs - bFallMs) + (napWakeMs - napFallMs),
        )
        assertTrue(
            "⚠⚠ 绝不是**某一源的值**（⚠ 界面绝不显示某一来源的值）",
            model.totalSleepDurationMs != aWakeMs - aFallMs &&
                model.totalSleepDurationMs != bWakeMs - bFallMs &&
                model.totalSleepDurationMs != napWakeMs - napFallMs,
        )
        assertTrue(
            "⚠⚠ 绝不是**首尾跨度**（⚠ 那样会把白天空档也计时）",
            model.totalSleepDurationMs != napWakeMs - aFallMs,
        )
    }

    // ——————————————————————————— ⑤ D5：两源不重叠 ———————————————————————————

    @Test
    fun `两个来源不重叠时各按各的`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(segments = listOf(segment(nightFallMs, nightWakeMs)), localDate = previousDay),
                record(
                    segments = listOf(segment(napFallMs, napWakeMs)),
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        )

        assertNotNull(model)
        assertEquals(
            "⚠ 不冲突 ⇒ **两源的段都在**（⚠ 一段都不许丢）",
            listOf(nightFallMs, nightWakeMs, napFallMs, napWakeMs),
            requireNotNull(model).segments.flatMap { listOf(it.startMs, it.endMs) },
        )
        assertEquals(
            "⚠ 不冲突 ⇒ 总时长 = **两源之和**",
            (nightWakeMs - nightFallMs) + (napWakeMs - napFallMs),
            model.totalSleepDurationMs,
        )
    }

    // ——————————————————————————— ⑥ D6：窗口内空 ———————————————————————————

    @Test
    fun `窗口内没有任何夜就是空的`() {
        assertNull(
            "⚠ 窗口内没有任何夜 ⇒ null（⇒ 界面显示无数据 + 空态占位）",
            sleepDayUiModelOfWindow(emptyList(), day, tzOffsetMinutesNow = tzOffsetMinutes),
        )
    }

    // ——————————————————————————— ⑦ 阶段：原样透传 ———————————————————————————

    @Test
    fun `没有阶段时阶段原样为 null`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(record(segments = listOf(segment(nightFallMs, nightWakeMs)))),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        model.segments.forEach { segment ->
            assertNull("⚠ 没有阶段必须原样为 null（绝不编成浅睡）", segment.stage)
        }
        assertEquals(
            "⚠ 整晚没有阶段 ⇒ 覆盖度 = NONE（⇒ 组件走降级形态）",
            SleepStageCoverage.NONE,
            sleepStageCoverageOf(model.segments),
        )
    }

    @Test
    fun `四个阶段逐个透传`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(
                    segments = listOf(
                        segment(nightFallMs, nightFallMs + 1_000L, SleepStage.DEEP),
                        segment(nightFallMs + 1_000L, nightFallMs + 2_000L, SleepStage.LIGHT),
                        segment(nightFallMs + 2_000L, nightFallMs + 3_000L, SleepStage.REM),
                        segment(nightFallMs + 3_000L, nightWakeMs, SleepStage.AWAKE),
                    ),
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        assertEquals(
            listOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM, SleepStage.AWAKE),
            model.segments.map { it.stage },
        )
        assertEquals(
            "⚠ 全都有阶段 ⇒ 覆盖度 = FULL",
            SleepStageCoverage.FULL,
            sleepStageCoverageOf(model.segments),
        )
    }

    @Test
    fun `一半有阶段一半没有时覆盖度是 PARTIAL`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(
                    segments = listOf(
                        segment(nightFallMs, nightFallMs + 1_000L, SleepStage.DEEP),
                        segment(nightFallMs + 1_000L, nightWakeMs, null),
                    ),
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        assertEquals(
            "⚠ 部分有阶段 ⇒ 覆盖度 = PARTIAL（界面要说「部分时段未提供阶段」）",
            SleepStageCoverage.PARTIAL,
            sleepStageCoverageOf(model.segments),
        )
    }

    @Test
    fun `阶段枚举五档全覆盖且原样透传`() {
        // ⚠⚠⚥ **领域枚举** = 界面的枚举（⚠ **只有一份** ⇒ 没有映射 ⇒ 不可能写错）
        assertEquals(
            "⚠ 阶段就五档（深睡 / 浅睡 / 快速眼动 / 清醒 / 睡眠中）",
            5,
            SleepStage.entries.size,
        )
        assertEquals(
            "⚠ 五档就是图例与纵轴顺序的那五档（⚠ 一份枚举 ⇒ 天然一致）",
            SleepStage.entries.toSet(),
            SLEEP_STAGE_LEGEND_ORDER.toSet(),
        )
        SleepStage.entries.forEach { stage ->
            val model = sleepDayUiModelOfWindow(
                records = listOf(
                    record(segments = listOf(segment(nightFallMs, nightWakeMs, stage))),
                ),
                day = day,
                tzOffsetMinutesNow = tzOffsetMinutes,
            ).let { requireNotNull(it) }
            assertEquals(
                "⚠ 阶段原样透传（绝不重映射）",
                stage,
                model.segments.single().stage,
            )
        }
    }

    // ——————————————————————————— ⑧ 时区 ———————————————————————————

    @Test
    fun `时区偏移取拥有窗口首段的那个夜`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(
                    segments = listOf(segment(nightFallMs, nightWakeMs)),
                    localDate = previousDay,
                    tzOffsetMinutes = 480,
                ),
                record(
                    segments = listOf(segment(napFallMs, napWakeMs)),
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                    tzOffsetMinutes = 60,
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        assertEquals(
            "⚠ 渲染本地时刻用**拥有窗口首段的那个夜**的偏移（⚠ 历史不被改时区篡改）",
            480,
            model.tzOffsetMinutes ?: -1,
        )
    }

    /**
     * ⚠⚠ **审查修复：SPC-5-09** —— **两端各用自己所属那一夜的偏移**。
     *
     * ⚠⚠ **为什么不能一律用页级偏移**：一天里可能有「夜间觉」与「白天补觉」两段
     *   ⇒ ⇒ 两段**可能来自不同的夜**（⚠ 甚至不同的时区偏移）
     *   ⇒ ⇒ 共用一份偏移 ⇒ **其中一段的本地时刻会错**。
     *
     * ⚠ 本例：夜间觉（偏移 480）+ 白天补觉（偏移 60）
     *   ⇒ ⇒ **入睡**属于夜间觉 ⇒ 480；**醒来**属于补觉 ⇒ 60
     *   ⇒ ⇒ 而页级偏移仍是「拥有窗口首段的那个夜」= 480 ⇒ **三个值各不相同** ⇒ 钉死。
     */
    @Test
    fun `入睡与醒来各用自己所属那一夜的偏移`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(
                    segments = listOf(segment(nightFallMs, nightWakeMs)),
                    localDate = previousDay,
                    tzOffsetMinutes = 480,
                ),
                record(
                    segments = listOf(segment(napFallMs, napWakeMs)),
                    sourceId = "WEARABLE|ring|ring-1|sleep",
                    tzOffsetMinutes = 60,
                ),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        assertEquals(
            "入睡属于夜间觉 ⇒ 用夜间觉那一夜的偏移",
            480,
            model.fallAsleepTzOffsetMinutes ?: -1,
        )
        assertEquals(
            "醒来属于白天补觉 ⇒ 用补觉那一夜的偏移",
            60,
            model.wakeUpTzOffsetMinutes ?: -1,
        )
        assertEquals(
            "页级偏移仍是「拥有窗口首段的那个夜」",
            480,
            model.tzOffsetMinutes ?: -1,
        )
    }

    @Test
    fun `给了偏移就用偏移没给就用系统时区`() {
        assertEquals(
            "⚠ 给了偏移 ⇒ 用那一晚的偏移",
            ZoneOffset.ofTotalSeconds(480 * 60),
            sleepZoneOf(480),
        )
        assertEquals(
            "⚠ 没给 ⇒ 退回系统时区",
            ZoneId.systemDefault(),
            sleepZoneOf(null),
        )
    }

    @Test
    fun `偏移非法时退回系统时区而不是崩掉`() {
        assertEquals(
            "⚠ 库里存了坏偏移也不能让整页崩掉",
            ZoneId.systemDefault(),
            sleepZoneOf(100_000),
        )
    }

    @Test
    fun `跨午夜时入睡与醒来看上去是两天`() {
        val model = sleepDayUiModelOfWindow(
            records = listOf(
                record(segments = listOf(segment(nightFallMs, nightWakeMs)), localDate = previousDay),
            ),
            day = day,
            tzOffsetMinutesNow = tzOffsetMinutes,
        ).let { requireNotNull(it) }

        val fallAsleepLocal = Instant.ofEpochMilli(requireNotNull(model.fallAsleepAtMs)).atZone(tz).toLocalDateTime()
        val wakeUpLocal = Instant.ofEpochMilli(requireNotNull(model.wakeUpAtMs)).atZone(tz).toLocalDateTime()
        assertEquals(
            "⚠ 用那一晚的偏移 ⇒ 入睡是当地 23:10",
            LocalDateTime.of(2026, 11, 19, 23, 10),
            fallAsleepLocal,
        )
        assertEquals(
            "⚠ 醒来是当地 07:05（**第二天**）",
            LocalDateTime.of(2026, 11, 20, 7, 5),
            wakeUpLocal,
        )
    }

    // ——————————————————————————— ⑨ 指标行的取值 ———————————————————————————

    @Test
    fun `睡眠那一行的值是时长文案且不写来源`() {
        val group = HealthDayGroup(day = day, samples = emptyMap())
        val entries = buildDayEntries(
            group = group,
            display = MetricDisplay(),
            sleepDurationText = "8 小时 49 分钟",
        )
        val sleepEntry = entries.first { it.metric == MetricClass.SLEEP }

        assertEquals("值 = 时长文案", "8 小时 49 分钟", sleepEntry.value)
        assertNull("⚠ 时长文案自带量词 ⇒ 单位不再另加", sleepEntry.unit)
        assertNull("⚠ 健康页指标行不再逐项显示来源", sleepEntry.source)
        assertTrue("有值 ⇒ 这一项算「有数据」", sleepEntry.hasData)
    }

    @Test
    fun `那天没有睡眠时那一行的值是 null`() {
        val group = HealthDayGroup(day = day, samples = emptyMap())
        val entries = buildDayEntries(group = group, display = MetricDisplay())
        val sleepEntry = entries.first { it.metric == MetricClass.SLEEP }

        assertNull("⚠ 没有那一夜 ⇒ 不编一个时长出来", sleepEntry.value)
        assertTrue("没有值 ⇒ 这一项算「无数据」", !sleepEntry.hasData)
    }
}
