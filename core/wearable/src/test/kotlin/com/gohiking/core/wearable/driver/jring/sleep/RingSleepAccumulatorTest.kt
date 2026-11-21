package com.gohiking.core.wearable.driver.jring.sleep

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import com.gohiking.core.wearable.driver.jring.RingBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * **戒指逐分钟帧 → 一夜一夜**（[RingSleepAccumulator]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **同类分钟合并成一段**（连续 + 值相同） | 改成「不合并」⇒ **失败** |
 * | 2 | **不同值 ⇒ 切段**（哪怕阶段相同） | 改成「按阶段合并」⇒ 失败 |
 * | 3 | **分钟缺口 ⇒ 断开成两段**（不把缺口连起来） | 改成「连起来」⇒ 失败（红线：不编） |
 * | 4 | **跨本地午夜按「开始时刻」归属** | 改成「按结束时刻」⇒ **失败** |
 * | 5 | **时区偏移可注入** ⇒ 换偏移归属日跟着变 | 写死系统默认时区 ⇒ 失败 |
 * | 6 | 空输入 ⇒ **不产出夜**（返回 null） | 造一个假的空夜 ⇒ 失败（红线：不编 / D-125 ② 空夜丢弃） |
 * | 7 | 同样输入两次调用**结果相同**（确定性） | 掺随机 / 掺顺序 ⇒ 失败 |
 * | 8 | 来源 wire 串与仲裁层**同一套口径** | 拼错 ⇒ 失败 |
 * | 9 | **标量方向未知** ⇒ 只给区间、**不贴阶段** | 兜底成浅睡 ⇒ 失败（红线：不编） |
 * | 10 | ⚠ **默认档位（方向未知）⇒ 不产出阶段** | 默认改成官方方向 ⇒ 失败（不猜方向） |
 * | 11 | ⚠⭐ **分夜按「时间连通分量」**（连续 ⇒ 一夜 / 有缺口 ⇒ 两夜） | 改回按日期分组 ⇒ 缺测的那一夜被劈成两半 |
 * | 12 | ⚠⭐ **连续帧序列 ⇒ 只有一夜** | 多切一刀 ⇒ 用户的睡眠历史里到处是「半截夜」 |
 * | 13 | ⚠ **没有有效分钟 ⇒ 不产出空夜** | 产出空夜 ⇒ 落库侧塞进**永远读不出来**的死行 |
 * | 14 | ⚠ **单夜视图只返回第一个分量**（⚠ 生产侧一律用 `accumulateNights`） | 忘了 ⇒ 缺口之后的夜被**静默丢掉** |
 */
class RingSleepAccumulatorTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock）

    /**
     * 造一帧 `0x11` 并**过一遍解析器**（⇒ 用的是**真实字节**，不是 mock 对象）。
     *
     * ```
     * 0x11 回包（20 字节）：
     *   [0]      0x11                 回包码
     *   [1..4]   u32 LE               本帧首分钟的绝对时间戳（epoch 秒）
     *   [5..19]  15 × u8              15 个「逐分钟睡眠值」，每值 = 1 分钟
     * ```
     */
    private fun frame(epochSeconds: Long, vararg values: Int): RingSleepFrame.Sleep {
        val bytes = ByteArray(RingSleepFrameParser.FRAME_SIZE)
        bytes[0] = 0x11
        RingBytes.writeLe32(bytes, RingSleepFrameParser.TIMESTAMP_OFFSET, epochSeconds)
        values.forEachIndexed { index, value ->
            bytes[RingSleepFrameParser.MINUTE_VALUES_OFFSET + index] = value.toByte()
        }
        val parsed = RingSleepFrameParser.parse(bytes)
        assertTrue(parsed is RingSleepFrame.Sleep)
        return parsed as RingSleepFrame.Sleep
    }

    /** 15 个同样的值（一帧 = 15 分钟）。 */
    private fun fifteen(value: Int): IntArray = IntArray(15) { value }

    /** 2026-11-19T00:00:00Z。 */
    private val epoch20261119T0000Z: Long = 1_795_046_400L

    /** 2026-11-19T15:50:00Z（= 本地 UTC+8 的 2026-11-19 23:50）。 */
    private val epoch20261119T1550Z: Long = 1_795_103_400L

    /** 2026-11-19T20:00:00Z（= 本地 UTC+8 的 2026-11-20 04:00 ⇒ **跨本地午夜**）。 */
    private val epoch20261119T2000Z: Long = 1_795_118_400L

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 设备 id。 */
    private val deviceId: String = "8f2a5c31-0d6e-4b7a-9f11-2c3d4e5f6a7b"

    /**
     * 累加器（**显式选官方方向** ⇒ 会贴阶段）。
     *
     * ⚠ 方向**必须显式给**：默认档位是「方向未知」⇒ ⇒ 默认恒不贴阶段
 *   （见「默认档位不产出阶段」那条用例）。
     * ⚠ 时区偏移**必填**（红线）⇒ ⇒ 这里**总是**显式给。
     */
    private fun accumulator(
        tz: Int = tzPlus8,
        direction: RingSleepScalarDirection = RingSleepScalarDirection.HIGHER_IS_DEEPER,
    ) = RingSleepAccumulator(
        classifier = RingSleepStageClassifier(direction = direction),
        tzOffsetMinutes = tz,
    )

    // ------------------------------------------------------------------ ① 同类分钟合并成一段

    @Test
    fun `一帧十五分钟合并成一段`() {
        val night = requireNotNull(accumulator().accumulate(listOf(frame(epoch20261119T0000Z, *fifteen(90)))))

        assertEquals(1, night.segments.size)
        assertEquals(epoch20261119T0000Z * 1000L, night.segments[0].startMs)
        assertEquals((epoch20261119T0000Z + 900L) * 1000L, night.segments[0].endMs)
        assertEquals(SleepStage.DEEP, night.segments[0].stage)
        assertEquals(15 * 60_000L, night.totalSleepMs)
    }

    @Test
    fun `两帧连续的同类分钟合并成一段`() {
        val night = requireNotNull(accumulator().accumulate(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(90)),
                frame(epoch20261119T0000Z + 900L, *fifteen(90)),
            ),
        ))

        // ⚠⚠ **反向验证点**：把「同类分钟合并」改成「不合并」⇒ 这里会变成 2 段 ⇒ **本用例必红**
        assertEquals(1, night.segments.size)
        assertEquals(epoch20261119T0000Z * 1000L, night.segments[0].startMs)
        assertEquals((epoch20261119T0000Z + 1800L) * 1000L, night.segments[0].endMs)
        assertEquals(30 * 60_000L, night.totalSleepMs)
    }

    // ------------------------------------------------------------------ ② 不同值 ⇒ 切段

    @Test
    fun `两帧异类分钟切成两段`() {
        val night = requireNotNull(accumulator().accumulate(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(90)),
                frame(epoch20261119T0000Z + 900L, *fifteen(10)),
            ),
        ))

        assertEquals(2, night.segments.size)
        assertEquals(SleepStage.DEEP, night.segments[0].stage)
        assertEquals(SleepStage.LIGHT, night.segments[1].stage)
        assertEquals(epoch20261119T0000Z * 1000L, night.segments[0].startMs)
        assertEquals((epoch20261119T0000Z + 900L) * 1000L, night.segments[1].startMs)
    }

    @Test
    fun `值不同但阶段相同也切成两段`() {
        val night = requireNotNull(accumulator().accumulate(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(1)),
                frame(epoch20261119T0000Z + 900L, *fifteen(2)),
            ),
        ))

        // ⚠ 切段按「**值**」而不是按「阶段」⇒ `1` 与 `2` 都是浅睡，**仍是两段**
        assertEquals(2, night.segments.size)
        assertEquals(SleepStage.LIGHT, night.segments[0].stage)
        assertEquals(SleepStage.LIGHT, night.segments[1].stage)
    }

    // ------------------------------------------------------------------ ③ 缺口 ⇒ 断开 ⇒ 两夜

    /**
     * ⚠⭐ **R1 · 帧序列里有缺口 ⇒ 缺口两侧是**两夜**。
     *
     * - 输入：15 分钟 +（**缺 1 分钟**）+ 15 分钟；
     * - 期望：**2 夜**（⚠ 缺口 ⇒ **两个连通分量** ⇒ ⇒ 不能并成一夜）。
     *
     * ⚠⚠ **红线**：缺口**不许**被连起来（连起来 = 编数据）
     * ⇒ ⇒ 两段**不接** ⇒ ⇒ 分成**两夜**（⚠ 而**不是**「一夜里两段」）。
     */
    @Test
    fun `分钟不连续时缺口两侧是两夜`() {
        val nights = accumulator().accumulateNights(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(90)),
                // ⚠ 故意**跳过一分钟**（第 16 分钟缺）⇒ 缺口
                frame(epoch20261119T0000Z + 16 * 60L, *fifteen(90)),
            ),
        )

        // ⚠⚠ **反向验证点**：把缺口连起来（或改回按日期分组）⇒ 这里会变成 1 夜 ⇒ **本用例必红**
        assertEquals(2, nights.size)
        assertEquals(1, nights[0].segments.size)
        assertEquals(1, nights[1].segments.size)
        assertEquals(epoch20261119T0000Z * 1000L, nights[0].segments[0].startMs)
        assertEquals((epoch20261119T0000Z + 900L) * 1000L, nights[0].segments[0].endMs)
        assertEquals((epoch20261119T0000Z + 16 * 60L) * 1000L, nights[1].segments[0].startMs)
        // ⚠ 总时长 = 各夜各段之和（**不把缺口算进去**）
        assertEquals(30 * 60_000L, nights.sumOf { it.totalSleepMs })
    }

    /**
     * ⚠⭐ **R2 · 帧序列连续 ⇒ 只有一夜**。
     *
     * - 输入：两帧**首尾相接**（15 分钟 + 15 分钟）；
     * - 期望：**1 夜**（⚠ 相接 ⇒ **同一个连通分量**）。
     */
    @Test
    fun `连续帧序列只有一夜`() {
        val nights = accumulator().accumulateNights(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(90)),
                frame(epoch20261119T0000Z + 900L, *fifteen(90)),
            ),
        )

        assertEquals(1, nights.size)
        val night = nights.single()
        assertEquals(1, night.segments.size)
        assertEquals(30 * 60_000L, night.totalSleepMs)
    }

    // ------------------------------------------------------------------ ④ 归属口径（按开始时刻）

    @Test
    fun `跨本地午夜的那一段归属开始那天`() {
        val night = requireNotNull(accumulator().accumulate(
            listOf(
                // ⚠ 本地 2026-11-19 23:50 → 2026-11-20 00:05
                frame(epoch20261119T1550Z, *fifteen(90)),
                frame(epoch20261119T1550Z + 900L, *fifteen(90)),
            ),
        ))

        // ⚠⚠ **反向验证点**：把「按开始时刻归属」改成「按结束时刻」⇒ 这里会变成 2026-11-20 ⇒ **本用例必红**
        assertEquals(LocalDate.of(2026, 11, 19), night.localDate)
        assertEquals(1, night.segments.size)
        // ⚠ 而这一段**确实**跨过了本地午夜（开始 23:50、结束次日 00:20）
        assertEquals((epoch20261119T1550Z + 1800L) * 1000L, night.segments[0].endMs)
    }

    @Test
    fun `换一个时区偏移归属日随之变化`() {
        val frames = listOf(frame(epoch20261119T2000Z, *fifteen(90)))

        // ⚠ 2026-11-19T20:00Z ⇒ 东八区是**次日** 04:00 ⇒ 归属 11-20
        assertEquals(
            LocalDate.of(2026, 11, 20),
            requireNotNull(accumulator(tz = tzPlus8).accumulate(frames)).localDate,
        )
        // ⚠ 同一批字节、UTC ⇒ 归属 11-19 ⇒ ⇒ **证明归属日不是写死的**
        assertEquals(
            LocalDate.of(2026, 11, 19),
            requireNotNull(accumulator(tz = 0).accumulate(frames)).localDate,
        )
    }

    // ------------------------------------------------------------------ ⑤ 空夜 / 确定性

    @Test
    fun `空输入不产出夜`() {
        // ⚠⚠ **审查修复：SPC-3-07** —— 公开 API **不许**产出**空夜**
        //   （D-125 ②「空夜直接丢弃」/ PRD §6.11.7 ③「没有有效区间的夜不落库」）
        //   ⇒ ⇒ **没有有效分钟 ⇒ 返回 null**（不是「入睡 / 醒来 null、总时长 0」的假夜）。
        assertNull(accumulator().accumulate(emptyList()))
    }

    /**
     * ⚠ **没有有效分钟 ⇒ 两个入口都不产出空夜**（⚠ 空夜 = **永远读不出来的死行**）。
     *
     * ⚠ 落库口要求 `fallAsleepAtMs` / `wakeUpAtMs` **非空**、且**没有合法段的夜不落库**
     * ⇒ ⇒ 累加器**不许**造一个「0 分钟的夜」出来（审查修复：SPC-3-07）。
     */
    @Test
    fun `没有有效分钟时不产出空夜`() {
        assertTrue(accumulator().accumulateNights(emptyList()).isEmpty())
        // ⚠ 单夜入口同样**不许**造空夜（返回 null）
        assertNull(accumulator().accumulate(emptyList()))
    }

    @Test
    fun `同样输入两次调用结果相同`() {
        val frames = listOf(
            frame(epoch20261119T0000Z, *fifteen(90)),
            frame(epoch20261119T0000Z + 900L, *fifteen(10)),
            frame(epoch20261119T0000Z + 1800L, *fifteen(0)),
        )

        val first = requireNotNull(accumulator().accumulate(frames))
        val second = requireNotNull(accumulator().accumulate(frames))

        assertEquals(first, second)
        assertEquals(first.localDate, second.localDate)
        assertEquals(first.segments, second.segments)
    }

    @Test
    fun `乱序喂帧也能拼出同一夜`() {
        val ordered = listOf(
            frame(epoch20261119T0000Z, *fifteen(90)),
            frame(epoch20261119T0000Z + 900L, *fifteen(10)),
        )

        val forward = requireNotNull(accumulator().accumulate(ordered))
        val backward = requireNotNull(accumulator().accumulate(ordered.reversed()))

        assertEquals(forward, backward)
    }

    @Test
    fun `重复喂同一帧只算一次`() {
        val one = frame(epoch20261119T0000Z, *fifteen(90))

        val night = requireNotNull(accumulator().accumulate(listOf(one, one)))

        // ⚠ 防御：设备重推 / 调用方重复喂 ⇒ **不许**算两遍
        assertEquals(1, night.segments.size)
        assertEquals(15 * 60_000L, night.totalSleepMs)
    }

    // ------------------------------------------------------------------ ⑥ 入睡 / 醒来 / 来源

    @Test
    fun `入睡取第一段开始且醒来取最后一段结束`() {
        val night = requireNotNull(accumulator().accumulate(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(90)),
                frame(epoch20261119T0000Z + 900L, *fifteen(10)),
            ),
        ))

        assertNotNull(night.fallAsleepAtMs)
        assertEquals(epoch20261119T0000Z * 1000L, night.fallAsleepAtMs)
        assertEquals((epoch20261119T0000Z + 1800L) * 1000L, night.wakeUpAtMs)
    }

    @Test
    fun `来源wire串与仲裁层口径一致`() {
        val sourceId = RingSleepAccumulator.sourceIdOf(deviceId)

        assertEquals("WEARABLE|jring|$deviceId|sleep", sourceId)
        // ⚠ 能被仲裁层的 `fromWire` 原样解回来 ⇒ **同一份口径**
        val parsed = DataSourceId.fromWire(sourceId)
        assertNotNull(parsed)
        assertEquals(SourceKind.WEARABLE, requireNotNull(parsed).kind)
        assertEquals("jring", parsed.vendorId)
        assertEquals(deviceId, parsed.deviceId)
        assertEquals("sleep", parsed.channel)
    }

    @Test
    fun `一夜的来源wire串就是累加器给的那一个`() {
        val night = requireNotNull(accumulator().accumulate(
            listOf(frame(epoch20261119T0000Z, *fifteen(90))),
            deviceId = deviceId,
            sourceName = "JRing",
        ))

        assertEquals(RingSleepAccumulator.sourceIdOf(deviceId), night.sourceId)
        assertEquals("JRing", night.sourceName)
    }

    // ------------------------------------------------------------------ ⑦ 方向未知 ⇒ 只给区间

    @Test
    fun `标量方向未知时只给区间不贴阶段`() {
        // ⚠⚠ 「值越大 = 睡得越深」方向【未知】⇒ ⇒ 想保守 ⇒ 注入 UNKNOWN 方向的分类器
        val blind = RingSleepAccumulator(
            classifier = RingSleepStageClassifier(direction = RingSleepScalarDirection.UNKNOWN),
            tzOffsetMinutes = tzPlus8,
        )

        val night = requireNotNull(blind.accumulate(listOf(frame(epoch20261119T0000Z, *fifteen(90)))))

        // ⚠ 区间**照给**（时长、入睡、醒来都在）
        assertEquals(1, night.segments.size)
        assertEquals(15 * 60_000L, night.totalSleepMs)
        assertNotNull(night.fallAsleepAtMs)
        // ⚠ 但阶段**恒缺省** ⇒ ⇒ 界面走降级形态（**不许**编一个浅睡出来）
        assertTrue(night.segments.all { it.stage == null })
        assertEquals(SleepStageCoverage.NONE, night.stageCoverage)
    }

    @Test
    fun `默认档位不产出阶段`() {
        // ⚠⚠ **不传方向**就构造累加器 ⇒ ⇒ 走的是「方向未知」的默认档位
        //   ⇒ ⇒ **恒不产出阶段**（区间照给、阶段缺省）⇒ ⇒ **不猜方向**（红线：不编数据）。
        val byDefault = RingSleepAccumulator(tzOffsetMinutes = tzPlus8)

        val night = requireNotNull(byDefault.accumulate(listOf(frame(epoch20261119T0000Z, *fifteen(90)))))

        assertEquals(1, night.segments.size)
        assertEquals(15 * 60_000L, night.totalSleepMs)
        assertNotNull(night.fallAsleepAtMs)
        assertTrue(night.segments.all { it.stage == null })
        assertEquals(SleepStageCoverage.NONE, night.stageCoverage)
    }

    // ------------------------------------------------------------------ ⑧ 分夜入口 vs 单夜视图

    /**
     * ⚠ **R3 · 默认档位（不传方向）⇒ 区间照给、阶段恒 null、覆盖度 NONE**（回归护栏）。
     *
     * ⚠ 走**多夜入口**也要一样（⚠ 分夜**不许**顺手给阶段贴标签 ⇒ ⇒ **不猜方向**）。
     */
    @Test
    fun `默认档位在多夜入口下也不产出阶段`() {
        // ⚠⚠ **不传方向** ⇒ ⇒ 走的是「方向未知」的默认档位 ⇒ ⇒ **恒不产出阶段**
        val byDefault = RingSleepAccumulator(tzOffsetMinutes = tzPlus8)

        val nights = byDefault.accumulateNights(
            listOf(
                frame(epoch20261119T0000Z, *fifteen(90)),
                frame(epoch20261119T0000Z + 900L, *fifteen(10)),
            ),
        )

        assertEquals(1, nights.size)
        val night = nights.single()
        // ⚠ 区间**照给**（两段：值不同 ⇒ 切段；⚠ 但时间相接 ⇒ 仍是同一夜）
        assertEquals(2, night.segments.size)
        assertEquals(30 * 60_000L, night.totalSleepMs)
        assertNotNull(night.fallAsleepAtMs)
        assertNotNull(night.wakeUpAtMs)
        // ⚠ 阶段**恒缺省** ⇒ ⇒ 界面走降级形态（**不许**编一个浅睡出来）
        assertTrue(night.segments.all { it.stage == null })
        assertEquals(SleepStageCoverage.NONE, night.stageCoverage)
    }

    /**
     * ⚠⚠ **单夜视图只返回第一个连通分量**（⚠ **生产侧一律用 `accumulateNights`**）。
     *
     * ⚠ 这条钉死「**单夜视图会丢掉第二个及以后的分量**」⇒ ⇒
     * ⇒ 落库 / 展示 / 融合**一律**走多夜入口。
     */
    @Test
    fun `单夜视图只返回第一个连通分量`() {
        val frames = listOf(
            frame(epoch20261119T0000Z, *fifteen(90)),
            // ⚠ **缺一分钟** ⇒ ⇒ 两个连通分量
            frame(epoch20261119T0000Z + 16 * 60L, *fifteen(90)),
        )

        val single = requireNotNull(accumulator().accumulate(frames))

        // ⚠ 单夜视图 = **第一个分量**（⚠ 第二个分量**被丢掉** ⇒ ⇒ 这就是「生产侧别用单夜视图」的原因）
        assertEquals(1, single.segments.size)
        assertEquals(15 * 60_000L, single.totalSleepMs)
        // ⚠ 而多夜入口给的是**两个分量**（一个都不许丢）
        assertEquals(2, accumulator().accumulateNights(frames).size)
    }
}
