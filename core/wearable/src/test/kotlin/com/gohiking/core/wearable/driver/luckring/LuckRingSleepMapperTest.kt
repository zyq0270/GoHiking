package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠载荷 → 领域分段**（[LuckRingSleepMapper]）的单元测试（**纯 JVM**）。
 *
 * ⚠ **夹具一律走真实字节**（[LuckRingSleepParser.parse]）⇒ ⇒ 测的是**真实链路**，
 * 不是绕过解析器直接造出来的对象。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **码 4（醒来）不产段** | 让它产段 ⇒ 库里多出「清醒段」⇒ **失败**（固件无该阶段） |
 * | 2 | ⚠ **码 0（未定义）产段、但阶段缺省** | 丢掉该段 ⇒ **时间覆盖凭空少一截** ⇒ **失败**；兜底成浅睡 ⇒ **失败**（编数据） |
 * | 3 | ⚠ **区间 `(t_{i-1}, t_i]` 归「前一个事件的码」** | 改成归当前事件的码 ⇒ 整条时间线错位一段 ⇒ **失败** |
 * | 4 | ⚠ **码 1 已折算为码 3**（首段 = 浅睡） | 忘了折算 ⇒ 首段阶段映射错 ⇒ **失败** |
 * | 5 | ⚠ **秒 → 毫秒**换算 | 少乘 1000 ⇒ 全部时间早了一千倍 ⇒ **失败** |
 * | 6 | ⚠ **非法段（`endMs <= startMs`）被丢弃** | 保留 ⇒ 落库出现零长段 / 负长段 ⇒ **失败** |
 * | 7 | ⚠ **段按 `startMs` 升序输出** | 不排序 ⇒ 分夜与融合的切片顺序不保证 ⇒ **失败** |
 * | 8 | ⚠ **永不产 AWAKE** | 兜底成清醒 ⇒ **失败**（固件阶段码表里没有「清醒」这一档） |
 */
class LuckRingSleepMapperTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock、不用随机数）

    /**
     * 造一个「**可变步长**」载荷（1 段、若干条目）。
     *
     * ```
     * [0..1] 保留
     * [2]    段数（0 条目时 = 0）
     * [3]    本段条目数 count
     * [4..]  每条目 = 1 字节阶段码 + 4 字节小端 epoch 秒
     * ```
     *
     * @param entries (阶段码, epoch 秒) 列表（⚠ 顺序即字节里的顺序）。
     */
    private fun payloadOf(vararg entries: Pair<LuckRingSleepCode, Long>): ByteArray {
        // ⚠ 布局：3 字节头 + **1 字节条目数** + 每条目 5 字节（⚠ **零条目 ⇒ 只有 3 字节头**）
        val size = if (entries.isEmpty()) {
            LuckRingSleepParser.HEADER_BYTES
        } else {
            LuckRingSleepParser.HEADER_BYTES + 1 + entries.size * LuckRingSleepParser.ENTRY_BYTES
        }
        val out = ByteArray(size)
        out[LuckRingSleepParser.SEGMENT_COUNT_OFFSET] = if (entries.isEmpty()) 0 else 1
        if (entries.isEmpty()) return out
        out[LuckRingSleepParser.HEADER_BYTES] = entries.size.toByte()
        entries.forEachIndexed { index, entry ->
            val entryOffset = LuckRingSleepParser.HEADER_BYTES + 1 + LuckRingSleepParser.ENTRY_BYTES * index
            out[entryOffset] = entry.first.wire().toByte()
            LuckRingBytes.u32LeToBytes(entry.second).copyInto(destination = out, destinationOffset = entryOffset + 1)
        }
        return out
    }

    /** 造字节 + **过一遍解析器** ⇒ 拿到真实解析结果。 */
    private fun parseOf(vararg entries: Pair<LuckRingSleepCode, Long>): LuckRingSleepPayload =
        requireNotNull(LuckRingSleepParser.parse(payloadOf(*entries)))

    // ------------------------------------------------------------------ ① 码 4 不产段

    @Test
    fun `码四不产段`() {
        // ⚠ 夹具：码 4 之后还有事件 ⇒ 那一段的前一个事件是码 4 ⇒ **不许产段**
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.WAKEUP to 1600L,
            LuckRingSleepCode.DEEP to 2200L,
            LuckRingSleepCode.WAKEUP to 2800L,
        )

        val segments = LuckRingSleepMapper.segmentsOf(payload)

        // ⚠⚠ **反向验证点**：让码 4 产段 ⇒ 这里会多出一段「清醒」⇒ **本用例必红**
        assertEquals(1, segments.size)
        assertEquals(1000L * 1000L, segments[0].startMs)
        assertEquals(1600L * 1000L, segments[0].endMs)
    }

    @Test
    fun `码四产出的段被防御性跳过`() {
        // ⚠ **防御性**：即使上游（或将来某个版本）真的给出一段码 4，映射层也**不许**把它变成「清醒段」
        val stages = listOf(LuckRingSleepStageSegment(LuckRingSleepCode.WAKEUP, 1000L, 2000L))

        assertTrue(LuckRingSleepMapper.segmentsOfStages(stages).isEmpty())
    }

    @Test
    fun `码四的阶段映射为空`() {
        assertNull(LuckRingSleepMapper.stageOf(LuckRingSleepCode.WAKEUP))
    }

    // ------------------------------------------------------------------ ② 码 0 产段、阶段缺省

    @Test
    fun `码零产段但阶段缺省`() {
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.NONE to 1600L,
            LuckRingSleepCode.WAKEUP to 2000L,
        )

        val segments = LuckRingSleepMapper.segmentsOf(payload)

        // ⚠⚠ **反向验证点**：丢掉码 0 产出的段 ⇒ 时间覆盖凭空少一截 ⇒ **本用例必红**
        assertEquals(2, segments.size)
        assertEquals(SleepStage.LIGHT, segments[0].stage)
        // ⚠ 而码 0 的那段：**保留时间覆盖、阶段缺省**（⚠ 绝不兜底成浅睡 —— 那是在编数据）
        assertNull(segments[1].stage)
        assertEquals(1600L * 1000L, segments[1].startMs)
        assertEquals(2000L * 1000L, segments[1].endMs)
    }

    @Test
    fun `码零的阶段映射为空`() {
        assertNull(LuckRingSleepMapper.stageOf(LuckRingSleepCode.NONE))
    }

    // ------------------------------------------------------------------ ③ 阶段码映射

    @Test
    fun `阶段码映射到领域阶段`() {
        assertEquals(SleepStage.LIGHT, LuckRingSleepMapper.stageOf(LuckRingSleepCode.START))
        assertEquals(SleepStage.DEEP, LuckRingSleepMapper.stageOf(LuckRingSleepCode.DEEP))
        assertEquals(SleepStage.LIGHT, LuckRingSleepMapper.stageOf(LuckRingSleepCode.LIGHT))
        assertEquals(SleepStage.REM, LuckRingSleepMapper.stageOf(LuckRingSleepCode.REM))
    }

    @Test
    fun `永不产清醒阶段`() {
        // ⚠⚠ **反向验证点**：兜底成清醒 ⇒ **本用例必红**（固件阶段码表里**没有**「清醒」这一档）
        LuckRingSleepCode.entries.forEach { code ->
            assertNotEquals(SleepStage.AWAKE, LuckRingSleepMapper.stageOf(code))
        }
    }

    // ------------------------------------------------------------------ ④ 区间归属（真实字节）

    @Test
    fun `区间归属前一个事件的码`() {
        // ⚠ 夹具：`[(1,t0), (3,t1), (2,t2), (4,t3)]` ⇒ 走**真实字节**过解析器
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.LIGHT to 1600L,
            LuckRingSleepCode.DEEP to 2200L,
            LuckRingSleepCode.WAKEUP to 2800L,
        )

        val segments = LuckRingSleepMapper.segmentsOf(payload)

        // ⚠⚠ **反向验证点**：改成「归当前事件的码」⇒ 三段的阶段整体错位一段 ⇒ **本用例必红**
        assertEquals(3, segments.size)
        // (1000, 1600] ← 码 1 折算成码 3（浅睡）
        assertEquals(SleepSegment(1_000_000L, 1_600_000L, SleepStage.LIGHT), segments[0])
        // (1600, 2200] ← 前一个事件码 3（浅睡）
        assertEquals(SleepSegment(1_600_000L, 2_200_000L, SleepStage.LIGHT), segments[1])
        // (2200, 2800] ← 前一个事件码 2（深睡）；⚠ 终点仍是码 4 的时刻
        assertEquals(SleepSegment(2_200_000L, 2_800_000L, SleepStage.DEEP), segments[2])
    }

    // ------------------------------------------------------------------ ⑤ 单位换算 / 非法段 / 排序

    @Test
    fun `秒换算成毫秒`() {
        val payload = parseOf(
            LuckRingSleepCode.START to 1_700_000_000L,
            LuckRingSleepCode.WAKEUP to 1_700_000_600L,
        )

        val segments = LuckRingSleepMapper.segmentsOf(payload)

        assertEquals(1, segments.size)
        // ⚠⚠ **反向验证点**：少乘 1000 ⇒ 全部时间早了一千倍 ⇒ **本用例必红**
        assertEquals(1_700_000_000_000L, segments[0].startMs)
        assertEquals(1_700_000_600_000L, segments[0].endMs)
    }

    @Test
    fun `零长段被丢弃`() {
        // ⚠ 两条事件**同一时刻** ⇒ 区间 (t, t] = 零长 ⇒ 非法
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.LIGHT to 1000L,
        )

        assertTrue(LuckRingSleepMapper.segmentsOf(payload).isEmpty())
    }

    @Test
    fun `负长段被丢弃`() {
        val stages = listOf(LuckRingSleepStageSegment(LuckRingSleepCode.DEEP, 2000L, 1000L))

        assertTrue(LuckRingSleepMapper.segmentsOfStages(stages).isEmpty())
    }

    @Test
    fun `段按起点升序输出`() {
        val stages = listOf(
            LuckRingSleepStageSegment(LuckRingSleepCode.DEEP, 3000L, 4000L),
            LuckRingSleepStageSegment(LuckRingSleepCode.LIGHT, 1000L, 2000L),
        )

        val segments = LuckRingSleepMapper.segmentsOfStages(stages)

        assertEquals(2, segments.size)
        assertEquals(1000L * 1000L, segments[0].startMs)
        assertEquals(3000L * 1000L, segments[1].startMs)
    }
}
