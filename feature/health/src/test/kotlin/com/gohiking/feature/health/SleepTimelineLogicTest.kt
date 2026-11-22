package com.gohiking.feature.health

import androidx.compose.ui.graphics.Color
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * **睡眠时间轴的纯逻辑回归**（PRD `F-WEAR-44` ㉔ / ㉗）。
 *
 * ## ⚠⚠ 这份测试钉死的十件事
 *
 * 1. ⚠⚠ **阶段的纵轴层级**：清醒(0) < 浅睡(1) < 快速眼动(2) < 深睡(3)
 *    （⚠ **不写死成 `ordinal`** ⇒ 谁调整枚举声明顺序 ⇒ 这里必须失败 ⇒ 图不会悄悄翻面）；
 * 2. ⚠ **图例顺序** = 深睡打头（= 参考图顺序）；
 * 3. ⚠⚠⚠ **归一化**：负时长 / 零时长的段**丢掉**、乱序**排好**、
 *    ⚠⚠ **重叠的段原样保留**（⚠⚠ **不许裁剪** ⇒ 不许改写任何段的起止或阶段
 *    ⇒ 不许「界面编数据」）；
 * 4. ⚠⚠ **域名**：空 ⇒ `null`（不留空图框）；入睡晚于醒来 ⇒ **自动纠正**；
 * 5. ⚠⚠⚠ **总时长** = **各段时长之和**（⚠ **不裁** ⇒ 与落库 `SleepNight.totalSleepMs`
 *    **逐位相等** ⇒ 同一夜两处显示的数字必然相同）；
 * 6. ⚠⚠ **阶段覆盖度** = NONE / PARTIAL / FULL（⚠ 多源混合 ⇒ 不能只有布尔）；
 * 7. ⚠ **时间 → 归一化 x**：左端 `0f`、右端 `1f`、越界**夹住**、零长域 ⇒ `0f`；
 * 8. ⚠⚠ **绘制块**：**紧邻 + 同阶段 ⇒ 归并**（圆角只出现在真正的阶段切换处）、
 *    **异阶段不归并**、**有间隔不归并**（中间那段空隙保持空着 = 不编数据）、
 *    ⚠⚠ **重叠不归并**（各自成块 ⇒ 如实画重叠）；
 * 9. ⚠⚠ **配色映射**：深睡=primary / 浅睡=secondary / 快速眼动=tertiary / 清醒=error
 *    / 降级=neutral（⚠ 与健康页**同一份**调色板 ⇒ 四个阶段色**互不相同**）；
 * 10. ⚠⚠ **枚举只有一份**（⚠ 界面直接用领域 `SleepStage` / `SleepStageCoverage`
 *    ⇒ 图例 / 纵轴顺序必须覆盖领域枚举的**全部**值 ⇒ 领域侧加第五档 ⇒ 这里必须失败）。
 * 11. ⭐⚠⚠ **「不可得」= 能力 + 数据（⚠ 数据优先）**（2026-11-21「按来源能力显示」）：
 *    **灰 = 四档 − ( 可产并集 ∪ 这一晚实际有的阶段 )**
 *    ⇒ ⇒ **可产 ⇒ 不灰**；**这一晚真出现了 ⇒ 也不灰**（⚠ 能力声明属推断
 *    ⇒ ⇒ **不许拿推断的声明去藏真实数据**）；
 *    ⇒ ⇒ 两者都不成立 ⇒ **置灰 +「（不可得）」**（⚠ 图例**恒列四档**，一个都不删）；
 * 12. ⭐⚠ **泳道 = 清醒 / 浅睡 / 深睡固定** + **REM 按这一晚实际有的画**
 *    ⇒ ⇒ 固定层**永远占位**（⇒ 形状稳定）；REM 不预留空层；
 *    ⇒ ⇒ ⚠ **不可得档的泳道块 = 中性灰**（⚠ 与图例**共用同一份灰集合**）。
 *
 * ## ⚠⚠ 反向验证（改实现 ⇒ 这些测试必须失败）
 *
 * - 把 `SleepStage.level` 改成 `ordinal` 且调整枚举顺序 ⇒ 测试 1 **必须失败**；
 * - ⚠⚠⚠ 归一化里**重新加上裁剪**（把后一段的起点顶到前一段的终点）⇒ 测试 3 / 5 **必须失败**
 *   （⚠ 段被改写 ⇒ 阶段被静默丢弃 ⇒ 界面编数据；⚠ 时长被扣掉 ⇒ 与落库对不上）；
 * - 总时长里**重新加上裁剪** ⇒ 测试 5 **必须失败**（⚠ 与落库口径不一致）；
 * - 绘制块**不再归并** ⇒ 测试 8 **必须失败**（同色两块之间会出现缺口）；
 * - 把 `sleepStageColorsOf` 的深睡改成 `tertiary` ⇒ 测试 9 **必须失败**
 *   （深睡与快速眼动会撞色 ⇒ 分不出来）；
 * - ⚠⚠⚠ **「不可得」改回「只看能力」** ⇒ 测试 11 **必须失败**
 *   （⚠ 那会拿**推断的声明**去藏**真实数据** ⇒ ⇒ **编数据**）；
 * - ⚠⚠⚠ **图例改成「按能力裁档」** ⇒ 测试 11 **必须失败**
 *   （⚠ 标准数据类别**一个都不许删** ⇒ ⇒ 图例**恒列四档**）；
 * - ⚠⚠⚠ **泳道块与图例各算各的灰** ⇒ 测试 11 / 12 **必须失败**
 *   （⚠ 会出现「图例不灰、图上却是灰块」⇒ ⇒ 图与图例打架）。
 *
 * ## ⚠⚠ 领域枚举的位置（oracle 复审 2026-11-20 修正）
 *
 * ⚠ 界面**不再有第二份** `SleepStage` / `SleepStageCoverage`
 * ⇒ ⇒ 直接用 `core:wearable` 的领域类型 ⇒ ⇒ **没有映射** ⇒ **不可能把阶段名写错**。
 */
class SleepTimelineLogicTest {

    // ————————————————————————————————— 夹具 —————————————————————————————————

    /** 一个基准时刻（2026-07-27 23:44 本地时间 ≈ 毫秒）。 */
    private val baseMs: Long = 1_753_600_000_000L

    /** 一夜 = 9 小时 12 分钟（23:44 → 08:56）。 */
    private val nightMs: Long = 9L * 60L * 60L * 1000L + 12L * 60L * 1000L

    /** 造一段（阶段可空 ⇒ 降级形态）。 */
    private fun segment(
        startOffsetMs: Long,
        endOffsetMs: Long,
        stage: SleepStage? = SleepStage.LIGHT,
    ): SleepSegmentUi = SleepSegmentUi(
        startMs = baseMs + startOffsetMs,
        endMs = baseMs + endOffsetMs,
        stage = stage,
    )

    /** 一小时的毫秒。 */
    private val hourMs: Long = 60L * 60L * 1000L

    // ——————————————————————————— ① 阶段层级 ———————————————————————————

    @Test
    fun `阶段层级 清醒在上深睡在下`() {
        assertEquals("清醒在最上（层级 0）", 0, SleepStage.AWAKE.level)
        assertEquals("浅睡在第二层（层级 1）", 1, SleepStage.LIGHT.level)
        assertEquals("快速眼动在第三层（层级 2）", 2, SleepStage.REM.level)
        assertEquals("深睡在最下（层级 3）", 3, SleepStage.DEEP.level)
    }

    @Test
    fun `阶段层级 与枚举声明顺序无关`() {
        // ⚠⚠ **反直觉也要钉死**：层级是「从上到下」，不是「声明顺序」。
        //   ⇒ 领域侧的**声明顺序是「深 → 浅 → REM → 清醒」**（= 落库 / 优先级顺序）
        //   ⇒ ⇒ 层级顺序与声明顺序**故意不同** ⇒ 这里必须失败 ⇒ 图不会悄悄翻面。
        assertEquals(
            "领域侧的声明顺序（深睡 → 浅睡 → REM → 清醒 → 睡眠中）",
            listOf(
                SleepStage.DEEP,
                SleepStage.LIGHT,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
            SleepStage.entries.sortedBy { it.ordinal },
        )
        assertEquals(
            "按层级排序的结果 = 清醒→浅睡→睡眠中→REM→深睡（⚠ 与声明顺序不同 ⇒ 层级绝不是 ordinal）",
            listOf(
                SleepStage.AWAKE,
                SleepStage.LIGHT,
                SleepStage.ASLEEP,
                SleepStage.REM,
                SleepStage.DEEP,
            ),
            SleepStage.entries.sortedBy { it.level },
        )
    }

    @Test
    fun `图例顺序 深睡打头且五个阶段齐全`() {
        assertEquals(
            "图例顺序 = 参考图顺序（深睡 → 浅睡 → 快速眼动 → 清醒 → 睡眠中）",
            listOf(
                SleepStage.DEEP,
                SleepStage.LIGHT,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
            SLEEP_STAGE_LEGEND_ORDER,
        )
        assertEquals("五个阶段一个不落", 5, SLEEP_STAGE_LEGEND_ORDER.size)
        assertEquals("五个阶段互不重复", 5, SLEEP_STAGE_LEGEND_ORDER.distinct().size)
    }

    @Test
    fun `图例与纵轴顺序覆盖领域枚举的全部值`() {
        // ⚠⚠⚠ **领域枚举只有一份**（oracle 复审 2026-11-20 修正）
        //   ⇒ ⇒ 领域侧**加了第五档**时这里**必须失败** ⇒ ⇒ 逼着人回来补 UI 的两个顺序表
        //   ⇒ ⇒ 不会出现「新增的阶段没有颜色 / 没有纵轴层级」这种半吊子状态。
        assertEquals(
            "⚠ 图例顺序必须覆盖领域枚举的全部值",
            SleepStage.entries.toSet(),
            SLEEP_STAGE_LEGEND_ORDER.toSet(),
        )
        assertEquals(
            "⚠ 纵轴顺序必须覆盖领域枚举的全部值",
            SleepStage.entries.toSet(),
            SLEEP_STAGE_TOP_DOWN_ORDER.toSet(),
        )
    }

    // ——————————————————————————— ② 归一化 ———————————————————————————

    @Test
    fun `归一化 丢掉负时长与零时长的段`() {
        val result = sleepSegmentsNormalized(
            listOf(
                segment(0L, 60_000L),
                segment(120_000L, 60_000L), // ⚠ 负时长
                segment(180_000L, 180_000L), // ⚠ 零时长
            ),
        )
        assertEquals("只留合法的一段", 1, result.size)
        assertEquals("起点不变", baseMs, result[0].startMs)
        assertEquals("终点不变", baseMs + 60_000L, result[0].endMs)
    }

    @Test
    fun `归一化 乱序输入按时间排好`() {
        val result = sleepSegmentsNormalized(
            listOf(
                segment(3L * hourMs, 4L * hourMs),
                segment(0L, hourMs),
                segment(hourMs, 3L * hourMs),
            ),
        )
        assertEquals("三段都在", 3, result.size)
        assertTrue("按开始时刻升序", result[0].startMs < result[1].startMs)
        assertTrue("按开始时刻升序", result[1].startMs < result[2].startMs)
        assertEquals("第一段是 0 点那阵", baseMs, result[0].startMs)
    }

    @Test
    fun `归一化 重叠的段原样保留不改写`() {
        // ⚠⚠⚠ **不裁剪是刻意的**（oracle 复审 2026-11-20；P0「界面编数据」）
        //   ⇒ 重叠区里**后一段的阶段不能被静默丢弃** ⇒ ⇒ 起止与阶段**原样保留**。
        //   ⚠⚠ 曾经这里把后一段的起点顶到前一段的终点
        //     ⇒ DEEP 覆盖了本该 LIGHT 的那一段 ⇒ ⇒ **界面编了一个不存在的阶段**。
        val result = sleepSegmentsNormalized(
            listOf(
                segment(0L, 2L * hourMs, SleepStage.DEEP),
                segment(hourMs, 3L * hourMs, SleepStage.LIGHT), // ⚠ 与上一段重叠 1 小时
            ),
        )
        assertEquals("两段都在", 2, result.size)
        assertEquals("第一段起点不变", baseMs, result[0].startMs)
        assertEquals("第一段终点不变", baseMs + 2L * hourMs, result[0].endMs)
        assertEquals(
            "⚠⚠ 第二段起点不变（不许被顶到前一段的终点 ⇒ 那会丢掉 LIGHT 的前 1 小时）",
            baseMs + hourMs,
            result[1].startMs,
        )
        assertEquals("第二段终点不变", baseMs + 3L * hourMs, result[1].endMs)
        assertEquals("⚠⚠ 第二段的阶段也不许被改写", SleepStage.LIGHT, result[1].stage)
    }

    @Test
    fun `归一化 空列表得到空列表`() {
        assertTrue(sleepSegmentsNormalized(emptyList()).isEmpty())
    }

    // ——————————————————————————— ③ 域名 ———————————————————————————

    @Test
    fun `域名 没有任何边界时为 null`() {
        assertNull("空 ⇒ 没有可画的数据", sleepTimelineDomainOf(emptyList(), null, null))
    }

    @Test
    fun `域名 只给入睡醒来时用它`() {
        val domain = sleepTimelineDomainOf(emptyList(), baseMs, baseMs + nightMs)
        assertEquals("左端 = 入睡", baseMs, domain?.first)
        assertEquals("右端 = 醒来", baseMs + nightMs, domain?.last)
    }

    @Test
    fun `域名 入睡晚于醒来时自动纠正`() {
        // ⚠⚠ 脏数据（入睡 08:00、醒来 23:00）⇒ **不能**画出负长度的轴
        val domain = sleepTimelineDomainOf(emptyList(), baseMs + nightMs, baseMs)
        assertEquals("左端取更早的那个", baseMs, domain?.first)
        assertEquals("右端取更晚的那个", baseMs + nightMs, domain?.last)
    }

    @Test
    fun `域名 分段超出入睡醒来时包住所有边界`() {
        val domain = sleepTimelineDomainOf(
            segments = listOf(segment(-hourMs, nightMs + hourMs)),
            fallAsleepAtMs = baseMs,
            wakeUpAtMs = baseMs + nightMs,
        )
        assertEquals("左端包住最早的分段", baseMs - hourMs, domain?.first)
        assertEquals("右端包住最晚的分段", baseMs + nightMs + hourMs, domain?.last)
    }

    @Test
    fun `域名 零长时为 null`() {
        assertNull(
            "入睡 == 醒来 ⇒ 没有可画的东西",
            sleepTimelineDomainOf(emptyList(), baseMs, baseMs),
        )
    }

    // ——————————————————————————— ④ 总时长 ———————————————————————————

    @Test
    fun `总时长 各段相加`() {
        val total = sleepTotalDurationMsOf(
            listOf(
                segment(0L, 4L * hourMs, SleepStage.LIGHT),
                segment(4L * hourMs, 9L * hourMs + 12L * 60_000L, SleepStage.DEEP),
            ),
        )
        assertEquals("9 小时 12 分钟", nightMs, total)
    }

    @Test
    fun `总时长 重叠部分按各段时长之和 不裁剪`() {
        // ⚠⚠⚠ 口径 = **各段时长之和**（⚠ **不裁**）⇒ ⇒ 与落库 `SleepNight.totalSleepMs`
        //   （= 各段之和、**不裁**）**逐位相等** ⇒ ⇒ 同一夜两处显示的数字必然相同。
        //   ⚠⚠ 曾经这里「重叠只算一次」⇒ 界面比落库**少算一小时** ⇒ ⇒ 两个数字打架。
        val total = sleepTotalDurationMsOf(
            listOf(
                segment(0L, 2L * hourMs),
                segment(hourMs, 3L * hourMs), // ⚠ 重叠 1 小时
            ),
        )
        assertEquals(
            "⚠ 不裁 ⇒ 2 小时 + 2 小时 = 4 小时（⚠ 裁了就变成 3 小时 ⇒ 与落库对不上）",
            4L * hourMs,
            total,
        )
    }

    @Test
    fun `总时长 与落库口径逐位相等`() {
        // ⚠⚠⚠ **同一份数据、同一口径** ⇒ ⇒ 界面算出来的那个数 = 落库那个数（**逐位相等**）
        //   ⇒ ⇒ 这里用**领域侧**的 `SleepNight.of`（落库口径的**唯一出处**）来对表。
        val night = SleepNight.of(
            localDate = LocalDate.of(2026, 7, 27),
            segments = listOf(
                SleepSegment(baseMs, baseMs + 2L * hourMs, SleepStage.DEEP),
                // ⚠ 与上一段**重叠 1 小时**（⚠ 融合还没接上时就会出现这种数据）
                SleepSegment(baseMs + hourMs, baseMs + 3L * hourMs, SleepStage.LIGHT),
            ),
            sourceId = "WEARABLE|ring|ring-1|sleep",
        )
        val uiSegments = night.segments.map {
            SleepSegmentUi(startMs = it.startMs, endMs = it.endMs, stage = it.stage)
        }
        assertEquals(
            "⚠⚠⚠ 界面算的时长必须与落库那份**逐位相等**（⚠ 差 1 毫秒都不行）",
            night.totalSleepMs,
            sleepTotalDurationMsOf(uiSegments),
        )
    }

    @Test
    fun `总时长 没有段时为零`() {
        assertEquals("空 ⇒ 0", 0L, sleepTotalDurationMsOf(emptyList()))
        assertEquals("全是非法段 ⇒ 0", 0L, sleepTotalDurationMsOf(listOf(segment(60_000L, 0L))))
    }

    // ——————————————————————————— ⑤ 阶段覆盖度 ———————————————————————————

    @Test
    fun `覆盖度 整晚都没有阶段时是 NONE`() {
        // ⚠⚠ **华为表侧就是这一档**（阶段在闭源 libCPC.so 里 ⇒ 我们拿不到）
        assertEquals(
            SleepStageCoverage.NONE,
            sleepStageCoverageOf(
                listOf(segment(0L, hourMs, null), segment(hourMs, 2L * hourMs, null)),
            ),
        )
    }

    @Test
    fun `覆盖度 全部都有阶段时是 FULL`() {
        assertEquals(
            SleepStageCoverage.FULL,
            sleepStageCoverageOf(
                listOf(segment(0L, hourMs, SleepStage.LIGHT), segment(hourMs, 2L * hourMs, SleepStage.DEEP)),
            ),
        )
    }

    @Test
    fun `覆盖度 一半有阶段时是 PARTIAL`() {
        assertEquals(
            "多源混合（戒指有阶段 + 华为只有区间）⇒ 部分",
            SleepStageCoverage.PARTIAL,
            sleepStageCoverageOf(
                listOf(segment(0L, hourMs, SleepStage.REM), segment(hourMs, 2L * hourMs, null)),
            ),
        )
    }

    @Test
    fun `覆盖度 没有段时是 NONE`() {
        assertEquals(SleepStageCoverage.NONE, sleepStageCoverageOf(emptyList()))
    }

    // ——————————————————————————— ⑥ 时间 → 归一化 x ———————————————————————————

    @Test
    fun `归一化x 左端是0右端是1`() {
        assertEquals(0f, sleepTimeFractionOf(baseMs, baseMs, baseMs + nightMs), 1e-6f)
        assertEquals(1f, sleepTimeFractionOf(baseMs + nightMs, baseMs, baseMs + nightMs), 1e-6f)
    }

    @Test
    fun `归一化x 中间点落在中间`() {
        assertEquals(0.5f, sleepTimeFractionOf(baseMs + nightMs / 2, baseMs, baseMs + nightMs), 1e-6f)
    }

    @Test
    fun `归一化x 越界的被夹住`() {
        assertEquals(0f, sleepTimeFractionOf(baseMs - hourMs, baseMs, baseMs + nightMs), 1e-6f)
        assertEquals(1f, sleepTimeFractionOf(baseMs + nightMs + hourMs, baseMs, baseMs + nightMs), 1e-6f)
    }

    @Test
    fun `归一化x 零长域时是0`() {
        assertEquals(0f, sleepTimeFractionOf(baseMs, baseMs, baseMs), 1e-6f)
    }

    // ——————————————————————————— ⑦ 绘制块 ———————————————————————————

    @Test
    fun `绘制块 紧邻同阶段合并成一块`() {
        // ⚠⚠ 参考图：「段与段之间不留缝」⇒ 同阶段的连续段必须是**一块**
        //   ⇒ 圆角只出现在**真正的阶段切换处**（否则中间会出现一道假缺口）。
        val blocks = sleepTimelineBlocksOf(
            segments = listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.LIGHT),
            ),
            domainStartMs = baseMs,
            domainEndMs = baseMs + nightMs,
        )
        assertEquals("合成一块", 1, blocks.size)
        assertEquals("左端贴着域的左端", 0f, blocks[0].startFraction, 1e-6f)
        assertEquals("右端 = 2 小时处", 2f * hourMs / nightMs, blocks[0].endFraction, 1e-5f)
    }

    @Test
    fun `绘制块 换阶段处颜色立刻变 两块分开`() {
        val blocks = sleepTimelineBlocksOf(
            segments = listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.DEEP),
            ),
            domainStartMs = baseMs,
            domainEndMs = baseMs + nightMs,
        )
        assertEquals("两个阶段 ⇒ 两块", 2, blocks.size)
        assertEquals("第一块是浅睡", SleepStage.LIGHT, blocks[0].stage)
        assertEquals("第二块是深睡", SleepStage.DEEP, blocks[1].stage)
        assertEquals("两块紧挨着（不留缝）", blocks[0].endFraction, blocks[1].startFraction, 1e-6f)
    }

    @Test
    fun `绘制块 有间隔的同阶段不合并`() {
        // ⚠⚠ 中间那段空隙 = **没数据** ⇒ 保持空着（⚠ 绝不用一段睡眠把它填上）
        val blocks = sleepTimelineBlocksOf(
            segments = listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(2L * hourMs, 3L * hourMs, SleepStage.LIGHT),
            ),
            domainStartMs = baseMs,
            domainEndMs = baseMs + nightMs,
        )
        assertEquals("两段之间有空隙 ⇒ 不合并", 2, blocks.size)
        assertTrue("中间留了空隙", blocks[0].endFraction < blocks[1].startFraction)
    }

    @Test
    fun `绘制块 重叠的段各自成块 如实画重叠`() {
        // ⚠⚠⚠ **不裁剪** ⇒ ⇒ 两块**各自按原样**画 ⇒ ⇒ 视觉上就是**重叠**的
        //   ⇒ ⇒ 绝不为了「让图不重叠」而丢掉一块（⚠ 丢掉 = 丢阶段 = **界面编数据**）。
        val blocks = sleepTimelineBlocksOf(
            segments = listOf(
                segment(0L, 2L * hourMs, SleepStage.DEEP),
                segment(hourMs, 3L * hourMs, SleepStage.LIGHT), // ⚠ 重叠 1 小时
            ),
            domainStartMs = baseMs,
            domainEndMs = baseMs + nightMs,
        )
        assertEquals("⚠ 两块都在（不许因为重叠就丢掉一块）", 2, blocks.size)
        assertEquals("第一块是深睡", SleepStage.DEEP, blocks[0].stage)
        assertEquals("第二块是浅睡", SleepStage.LIGHT, blocks[1].stage)
        assertEquals(
            "⚠⚠ 第二块左端 = 1 小时处（⚠ 不许被顶到 2 小时处 ⇒ 那会丢掉 LIGHT 的前 1 小时）",
            1f * hourMs / nightMs,
            blocks[1].startFraction,
            1e-5f,
        )
        assertTrue("⚠ 两块在图上确实重叠（如实画）", blocks[1].startFraction < blocks[0].endFraction)
    }

    @Test
    fun `绘制块 没有阶段的段保留为 null`() {
        val blocks = sleepTimelineBlocksOf(
            segments = listOf(segment(0L, hourMs, null)),
            domainStartMs = baseMs,
            domainEndMs = baseMs + nightMs,
        )
        assertEquals("一段一块", 1, blocks.size)
        assertNull("阶段为空 ⇒ 画成中性色（降级形态）", blocks[0].stage)
    }

    @Test
    fun `绘制块 没有段时是空列表`() {
        assertTrue(
            sleepTimelineBlocksOf(emptyList(), baseMs, baseMs + nightMs).isEmpty(),
        )
    }

    @Test
    fun `绘制块 单段时铺满整条域`() {
        val blocks = sleepTimelineBlocksOf(
            segments = listOf(segment(0L, nightMs, SleepStage.DEEP)),
            domainStartMs = baseMs,
            domainEndMs = baseMs + nightMs,
        )
        assertEquals("一块", 1, blocks.size)
        assertEquals("左端贴左", 0f, blocks[0].startFraction, 1e-6f)
        assertEquals("右端贴右", 1f, blocks[0].endFraction, 1e-6f)
    }

    // ——————————————————————————— ⑧ 时长拆分 ———————————————————————————

    @Test
    fun `时长拆分 8小时49分钟`() {
        val parts = sleepDurationPartsOf(8L * hourMs + 49L * 60_000L)
        assertEquals("8 小时", 8, parts.hours)
        assertEquals("49 分钟", 49, parts.minutes)
    }

    @Test
    fun `时长拆分 不足一小时时小时为零`() {
        val parts = sleepDurationPartsOf(45L * 60_000L)
        assertEquals("小时位不显示 ⇒ 为 0", 0, parts.hours)
        assertEquals("45 分钟", 45, parts.minutes)
    }

    @Test
    fun `时长拆分 整分钟时分钟为零`() {
        val parts = sleepDurationPartsOf(8L * hourMs)
        assertEquals("8 小时", 8, parts.hours)
        assertEquals("分钟位不显示 ⇒ 为 0", 0, parts.minutes)
    }

    @Test
    fun `时长拆分 负时长按零算`() {
        val parts = sleepDurationPartsOf(-1_000L)
        assertEquals("负时长 ⇒ 0 小时", 0, parts.hours)
        assertEquals("负时长 ⇒ 0 分钟", 0, parts.minutes)
    }

    @Test
    fun `时长拆分 超长夜也照常拆`() {
        val parts = sleepDurationPartsOf(13L * hourMs + 5L * 60_000L)
        assertEquals("13 小时（> 12 小时的超长夜也不越界）", 13, parts.hours)
        assertEquals("5 分钟", 5, parts.minutes)
    }

    @Test
    fun `指标行的取值 8小时49分钟`() {
        assertEquals(
            "指标行的值 = 「8 小时 49 分钟」",
            "8 小时 49 分钟",
            sleepDurationTextOf(8L * hourMs + 49L * 60_000L, "小时", "分钟"),
        )
    }

    @Test
    fun `指标行的取值 不足一小时不写0小时`() {
        assertEquals(
            "⚠ 不出现「0 小时」这种废话",
            "45 分钟",
            sleepDurationTextOf(45L * 60_000L, "小时", "分钟"),
        )
    }

    @Test
    fun `指标行的取值 整分钟不写0分钟`() {
        assertEquals(
            "⚠ 不出现「0 分钟」这种废话",
            "8 小时",
            sleepDurationTextOf(8L * hourMs, "小时", "分钟"),
        )
    }

    @Test
    fun `指标行的取值 负时长按零算`() {
        assertEquals("负时长 ⇒ 0 分钟", "0 分钟", sleepDurationTextOf(-1_000L, "小时", "分钟"))
    }

    // ——————————————————————————— ⑨ 泳道高度 ———————————————————————————

    @Test
    fun `泳道 三条加起来正好是总高`() {
        // ⚠⚠ **固定层 = 清醒 / 浅睡 / 深睡**（⚠ **只有 REM 是数据驱动的**）
        val lanes = sleepDrawnLanesOf(listOf(segment(0L, hourMs, SleepStage.LIGHT)))
        assertEquals("常态三条泳道", 3, lanes.size)
        assertEquals(
            "常态 = 清醒 / 浅睡 / 深睡（从上到下）",
            listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.DEEP),
            lanes,
        )
        val heights = sleepLaneHeightsDpOf(SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP, lanes)
        assertEquals(
            "三条泳道加起来 = 总高",
            SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP,
            heights.sum(),
            1e-3f,
        )
    }

    @Test
    fun `泳道 没有REM数据时不画REM泳道`() {
        // ⚠⚠⚠ 所有者裁定：阶梯图**不画 REM 泳道**（⚠ REM 由**数据**驱动）
        val lanes = sleepDrawnLanesOf(
            listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.DEEP),
                segment(2L * hourMs, 3L * hourMs, SleepStage.AWAKE),
            ),
        )
        assertFalse("REM 不在里面", lanes.contains(SleepStage.REM))
        assertEquals(
            "清醒 / 浅睡 / 深睡 三层（从上到下）",
            listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.DEEP),
            lanes,
        )
    }

    @Test
    fun `泳道 数据里出现REM时自动多一层`() {
        // ⚠⚠⚠ **不是写死**的 ⇒ 将来有 REM 源 ⇒ 这条规则自动生效
        val lanes = sleepDrawnLanesOf(
            listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.REM),
            ),
        )
        assertEquals("REM 自动占一层 ⇒ 四层", 4, lanes.size)
        assertEquals(
            "顺序仍是清醒在上、深睡在下",
            listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.REM, SleepStage.DEEP),
            lanes,
        )
        val heights = sleepLaneHeightsDpOf(SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP, lanes)
        assertEquals("四层加起来 = 总高", SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP, heights.sum(), 1e-3f)
    }

    @Test
    fun `泳道 清醒永远是那根固定粗细的细条`() {
        // ⚠⚠ 清醒固定 6dp（⚠ 不随「有没有 REM 泳道」变粗）
        val three = sleepLaneHeightsDpOf(
            SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP,
            sleepDrawnLanesOf(emptyList()),
        )
        val four = sleepLaneHeightsDpOf(
            SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP,
            sleepDrawnLanesOf(listOf(segment(0L, hourMs, SleepStage.REM))),
        )
        assertEquals("三种时清醒 = 6dp", 6f, three.first(), 1e-3f)
        assertEquals("有 REM 时清醒仍是 6dp", 6f, four.first(), 1e-3f)
    }

    @Test
    fun `泳道 清醒最窄深睡最厚`() {
        val heights = sleepLaneHeightsDpOf(
            SleepTimelineDefaults.SLEEP_TIMELINE_HEIGHT_DP,
            sleepDrawnLanesOf(listOf(segment(0L, hourMs, SleepStage.LIGHT))),
        )
        assertTrue("清醒比浅睡窄（顶部那一根细条）", heights[0] < heights[1])
        assertTrue("深睡比浅睡厚", heights[2] > heights[1])
        assertTrue("深睡比清醒厚得多", heights[2] > heights[0] * 2f)
    }

    // ————————————— ⑩「不可得」的判定（判据 = **能力 + 数据**） —————————————

    @Test
    fun `块色调 不灰的档用该阶段自己的颜色`() {
        assertEquals(
            "不灰 ⇒ 用该阶段自己的颜色",
            SleepStageBlockTone.NORMAL,
            sleepStageBlockToneOf(SleepStage.REM, unavailableStages = emptySet()),
        )
    }

    @Test
    fun `块色调 没有阶段时是降级中性色`() {
        // ⚠⚠ 降级形态**优先于**「不可得」（⚠ 没有阶段的段不归任何一档）
        assertEquals(
            "没有阶段 ⇒ 降级形态",
            SleepStageBlockTone.DEGRADED,
            sleepStageBlockToneOf(null, unavailableStages = setOf(SleepStage.AWAKE)),
        )
    }

    @Test
    fun `块色调 不可得的那一档用中性灰`() {
        // ⚠⚠⚠ **不可得档的泳道 = 中性灰**（⚠ 同图例置灰色 ⇒ 图与图例对得上）
        assertEquals(
            "清醒不可得 ⇒ 中性灰",
            SleepStageBlockTone.UNAVAILABLE,
            sleepStageBlockToneOf(SleepStage.AWAKE, unavailableStages = setOf(SleepStage.AWAKE)),
        )
    }

    @Test
    fun `块色调 能力不含但这一晚有该档时是正常色不是灰块`() {
        // ⚠⚠⚠ **数据优先**（⚠ 图与图例**同一份灰集合** ⇒ 不会「图例不灰、图上却是灰块」）
        val segments = listOf(
            segment(0L, hourMs, SleepStage.LIGHT),
            segment(hourMs, 2L * hourMs, SleepStage.AWAKE),
        )
        val unavailable = sleepUnavailableStagesOf(
            segments = segments,
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT),
        )
        assertFalse("数据优先 ⇒ 清醒不灰", unavailable.contains(SleepStage.AWAKE))
        assertEquals(
            "⇒ 图上那一档也是正常色（⚠ 不是灰块）",
            SleepStageBlockTone.NORMAL,
            sleepStageBlockToneOf(SleepStage.AWAKE, unavailable),
        )
        assertEquals(
            "⇒ 同一份集合里，产不出也没出现的 REM 仍是灰块（图与图例一致）",
            SleepStageBlockTone.UNAVAILABLE,
            sleepStageBlockToneOf(SleepStage.REM, unavailable),
        )
    }

    @Test
    fun `不可得 能力含REM且这一晚没有REM段时REM不灰`() {
        // ⚠⚠⚠ **判据 = 能力 + 数据**（⚠ 能力那一半）
        //   ⇒ ⇒ LuckRing **产得出** REM ⇒ 某一晚没有 REM 段 ⇒ **也不灰**
        val unavailable = sleepUnavailableStagesOf(
            segments = listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.DEEP),
            ),
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM),
        )
        assertFalse("REM 不灰（产得出）", unavailable.contains(SleepStage.REM))
        assertEquals(
            "只有清醒与「睡眠中」不可得（产不出、这一晚也没出现）",
            setOf(SleepStage.AWAKE, SleepStage.ASLEEP),
            unavailable,
        )
    }

    @Test
    fun `不可得 能力不含清醒但这一晚有清醒段时清醒不灰`() {
        // ⚠⚠⚠ **数据优先**（★ 声明属推断 ⇒ **不许拿推断的声明去藏真实数据**）
        //   ⇒ ⇒ 例：华为标定已落地但声明表没更新 ⇒ 这一晚**真有** AWAKE 段
        //   ⇒ ⇒ 那 AWAKE **不许被灰掉**（⚠ 灰掉 = 藏掉真实数据）
        val unavailable = sleepUnavailableStagesOf(
            segments = listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.AWAKE),
            ),
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT),
        )
        assertFalse("数据优先 ⇒ 清醒不灰（这一晚真有）", unavailable.contains(SleepStage.AWAKE))
        assertEquals(
            "⇒ 只有 REM 与「睡眠中」不可得（产不出、**且**这一晚也没出现）",
            setOf(SleepStage.REM, SleepStage.ASLEEP),
            unavailable,
        )
    }

    @Test
    fun `不可得 能力不含REM时REM不可得`() {
        // ⚠ 表侧自研分期**永不产 REM** ⇒ ⇒ 表侧夜 REM 不可得
        //   ⇒ ⇒ ⚠ **两个条件都成立**：产不出 **且** 这一晚也没出现 REM 段
        val unavailable = sleepUnavailableStagesOf(
            segments = listOf(
                segment(0L, hourMs, SleepStage.LIGHT),
                segment(hourMs, 2L * hourMs, SleepStage.DEEP),
            ),
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.AWAKE),
        )
        assertTrue("REM 不可得（表侧产不出、这一晚也没有）", unavailable.contains(SleepStage.REM))
        assertEquals("只有 REM 与「睡眠中」不可得", setOf(SleepStage.REM, SleepStage.ASLEEP), unavailable)
    }

    @Test
    fun `不可得 哪个来源产不出哪一档那一档就不可得`() {
        // ⚠⚠ **旧口径已退役**：曾经写死「**只有 REM** 参与判定」
        //   ⇒ ⇒ 现在判据是**能力 + 数据** ⇒ ⇒ 产不出、**且这一晚也没出现**的那一档才不可得
        //   ⇒ ⇒ ⚠ 下面的两段数据里**没有**清醒 / REM 段 ⇒ ⇒ 两个条件都成立
        val ringNight = sleepUnavailableStagesOf(
            segments = listOf(segment(0L, hourMs, SleepStage.LIGHT)),
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.REM),
        )
        assertEquals(
            "戒指夜 ⇒ 清醒与「睡眠中」不可得（LuckRing 没有这两档、这一晚也没出现）",
            setOf(SleepStage.AWAKE, SleepStage.ASLEEP),
            ringNight,
        )

        val watchNight = sleepUnavailableStagesOf(
            segments = listOf(segment(0L, hourMs, SleepStage.LIGHT)),
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT, SleepStage.AWAKE),
        )
        assertEquals(
            "表侧夜 ⇒ REM 与「睡眠中」不可得（表侧自研分期永不产 REM、这一晚也没出现）",
            setOf(SleepStage.REM, SleepStage.ASLEEP),
            watchNight,
        )
    }

    @Test
    fun `不可得 未知来源时一档都不灰`() {
        // ⚠⚠ **fail-safe**：查不到声明 ⇒ **不作任何断言** ⇒ ⇒ 一档都不灰
        val unavailable = sleepUnavailableStagesOf(
            segments = listOf(segment(0L, hourMs, SleepStage.LIGHT)),
            producibleStages = SleepStage.entries.toSet(),
        )
        assertTrue("未知来源 ⇒ 一档都不灰", unavailable.isEmpty())
    }

    @Test
    fun `不可得 整晚没有阶段时一档都不灰`() {
        // ⚠⚠ 整晚没有阶段 ⇒ **图例不列** ⇒ ⇒ 「（不可得）」文案**也不出现**
        val unavailable = sleepUnavailableStagesOf(
            segments = listOf(segment(0L, hourMs, null)),
            producibleStages = setOf(SleepStage.DEEP, SleepStage.LIGHT),
        )
        assertTrue("无阶段 ⇒ 不灰", unavailable.isEmpty())
    }

    @Test
    fun `图例 没有阶段时不列图例`() {
        // ⚠⚠ 无阶段降级形态 ⇒ **不列四色图例** ⇒ 「不可得」文案**也不出现**
        //   （⚠ 否则用户会看到「快速眼动（不可得）」，而其实整晚都没有阶段）
        assertTrue(
            "无阶段 ⇒ 一档都不列",
            sleepLegendStagesOf(listOf(segment(0L, hourMs, null))).isEmpty(),
        )
        assertTrue(
            "完全没有分段 ⇒ 也不列",
            sleepLegendStagesOf(emptyList()).isEmpty(),
        )
    }

    @Test
    fun `图例 有阶段时恒列五档`() {
        // ⚠⚠ **恒列五档**（⚠ 睡眠阶段是**标准数据类别** ⇒ 一个都不删
        //   ⇒ ⇒ 产不出的那一档 ⇒ **置灰 +「（不可得）」**，⚠ **不是**不列）
        // ⚠⚠ **第五档 = 「睡眠中（深浅未分）」**（审查修复：D-148）
        //   ⇒ ⇒ 未标定的夜也**有档可列**（⚠ 产不出 ⇒ 置灰「不可得」）。
        assertEquals(
            "有阶段 ⇒ 五档齐全",
            5,
            sleepLegendStagesOf(listOf(segment(0L, hourMs, SleepStage.LIGHT))).size,
        )
        assertEquals(
            "部分时段有阶段 ⇒ 也列五档",
            5,
            sleepLegendStagesOf(
                listOf(
                    segment(0L, hourMs, SleepStage.LIGHT),
                    segment(hourMs, 2L * hourMs, null),
                ),
            ).size,
        )
        assertEquals(
            "⚠ 图例顺序 = 深睡打头（深睡 / 浅睡 / 快速眼动 / 清醒 / 睡眠中）",
            listOf(
                SleepStage.DEEP,
                SleepStage.LIGHT,
                SleepStage.REM,
                SleepStage.AWAKE,
                SleepStage.ASLEEP,
            ),
            sleepLegendStagesOf(listOf(segment(0L, hourMs, SleepStage.LIGHT))),
        )
    }

    // ——————————————————————————— ⑪ 配色映射 ———————————————————————————

    @Test
    fun `配色 阶段取自健康页那份调色板的四个槽位`() {
        // ⚠⚠ 假调色板：六槽位各一个颜色（顺序 = `ChartColorSlot` 的声明顺序）
        val palette = listOf(
            Color(0xFF111111), // 0 PRIMARY
            Color(0xFF222222), // 1 TERTIARY
            Color(0xFF333333), // 2 SECONDARY
            Color(0xFF444444), // 3 ERROR
            Color(0xFF555555), // 4 ON_SURFACE
            Color(0xFF666666), // 5 ON_TERTIARY_CONTAINER
        )
        val colors = sleepStageColorsOf(palette)
        assertEquals("深睡 = primary", palette[0], colors.deep)
        assertEquals("浅睡 = secondary", palette[2], colors.light)
        assertEquals("快速眼动 = tertiary", palette[1], colors.rem)
        assertEquals("清醒 = error", palette[3], colors.awake)
        assertEquals("降级形态 = neutral（onSurface）", palette[4], colors.neutral)
    }

    @Test
    fun `配色 四个阶段色互不相同`() {
        val palette = listOf(
            Color(0xFF2F80ED),
            Color(0xFF639922),
            Color(0xFF6B7280),
            Color(0xFFE24B4A),
            Color(0xFF1B1F24),
            Color(0xFF4A7318),
        )
        val colors = sleepStageColorsOf(palette)
        val four = listOf(colors.deep, colors.light, colors.rem, colors.awake)
        assertEquals("四个阶段色互不相同（浅色主题下）", 4, four.distinct().size)
        assertNotEquals("降级色也不能撞上任何一个阶段色", colors.deep, colors.neutral)
    }

    @Test
    fun `配色 取色按阶段一一对应`() {
        val colors = sleepStageColorsOf(
            listOf(
                Color(0xFF2F80ED),
                Color(0xFF639922),
                Color(0xFF6B7280),
                Color(0xFFE24B4A),
                Color(0xFF1B1F24),
                Color(0xFF4A7318),
            ),
        )
        assertEquals(colors.deep, colors.colorOf(SleepStage.DEEP))
        assertEquals(colors.light, colors.colorOf(SleepStage.LIGHT))
        assertEquals(colors.rem, colors.colorOf(SleepStage.REM))
        assertEquals(colors.awake, colors.colorOf(SleepStage.AWAKE))
    }

    @Test
    fun `配色 调色板不够长时不崩`() {
        // ⚠ 真机上不该崩 ⇒ 槽位取不到就退回第一个
        val colors = sleepStageColorsOf(listOf(Color(0xFF123456)))
        assertEquals("退回第一个颜色", Color(0xFF123456), colors.deep)
    }
}
