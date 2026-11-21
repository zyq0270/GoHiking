package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.domain.SLEEP_FUSED_SOURCE_ID
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.mergeSleepNights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/**
 * **LuckRing 夜 × 表侧夜的融合契约测试**（**纯 JVM**）。
 *
 * ⚠ 这组测试测的是**跨来源**的契约：LuckRing 侧（**有阶段**，设备固件分期）
 * 与表侧（**阶段恒 null**，官方闭源算法拿不到）落在**同一夜**上会融合成什么样。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **表侧（阶段恒 null）+ 戒指 DEEP 重叠 ⇒ 重叠区 = DEEP** | 「无阶段」当成浅睡 ⇒ 表侧会抢走 DEEP ⇒ **失败** |
 * | 2 | ⚠ **两侧阶段都 null ⇒ 重叠区仍是 null**（**不编阶段**） | 兜底成浅睡 ⇒ **失败**（红线：不编数据） |
 * | 3 | ⚠ **表侧独有的那一段仍保留、阶段仍为 null** | 把它编成某个阶段 ⇒ **失败** |
 * | 4 | ⚠ **两个来源融出的夜自成一个来源**（[SLEEP_FUSED_SOURCE_ID]） | 挂到某一方名下 ⇒ 界面谎报来源 ⇒ **失败** |
 * | 5 | ⚠ **戒指侧自己的阶段不被表侧「洗掉」** | 无条件取表侧阶段 ⇒ **失败** |
 */
class LuckRingSleepFusionTest {

    // ------------------------------------------------------------------ 夹具

    /** 造一个「**可变步长**」载荷（1 段、若干条目）⇒ **真实字节**。 */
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

    /** 造字节 + **过一遍解析器** + **过一遍累加器** ⇒ 拿到真实的戒指夜。 */
    private fun ringNight(vararg entries: Pair<LuckRingSleepCode, Long>): SleepNight {
        val payload = requireNotNull(LuckRingSleepParser.parse(payloadOf(*entries)))
        return LuckRingSleepAccumulator(tzOffsetMinutes = TZ_PLUS_8)
            .accumulateNights(payload, RING_DEVICE_ID, "LuckRing")
            .single()
    }

    /** **表侧**的一夜（⚠ 阶段**恒 null** —— 官方闭源算法，App 侧拿不到阶段）。 */
    private fun watchNight(segments: List<SleepSegment>): SleepNight = SleepNight.of(
        localDate = LocalDate.of(2023, 11, 15),
        segments = segments,
        sourceId = WATCH_SOURCE_ID,
        sourceName = "HUAWEI WATCH",
    )

    /** 找出**覆盖**给定区间的那一段（⚠ 融合后段互不重叠 ⇒ 最多一段）。 */
    private fun segmentCovering(night: SleepNight, startMs: Long, endMs: Long): SleepSegment? =
        night.segments.firstOrNull { it.startMs <= startMs && it.endMs >= endMs }

    // ------------------------------------------------------------------ 常量

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = TZ_PLUS_8

    /** 起点：2023-11-14T22:13:20Z。 */
    private val t0: Long = 1_700_000_000L

    // ------------------------------------------------------------------ ① 表侧（null）+ 戒指 DEEP 重叠

    /**
     * ⚠⭐ **表侧（阶段恒 null）与戒指 DEEP 段重叠 ⇒ 重叠区 = DEEP**。
     *
     * - 表侧：`[t0-600s, t0+600s]` **全程无阶段**；
     * - 戒指：`(t0, t0+300s]` 浅睡（码 1 折算）+ `(t0+300s, t0+600s]` **深睡**。
     *
     * ⇒ ⇒ 重叠区里**戒指的 DEEP 赢**（⚠「无阶段」永远最低档 ⇒ 让位）。
     */
    @Test
    fun `表侧无阶段与戒指深睡重叠时重叠区是深睡`() {
        val watch = watchNight(
            listOf(
                SleepSegment(
                    startMs = (t0 - 600L) * 1000L,
                    endMs = (t0 + 600L) * 1000L,
                    stage = null,
                ),
            ),
        )
        val ring = ringNight(
            LuckRingSleepCode.START to t0,
            LuckRingSleepCode.DEEP to (t0 + 300L),
            LuckRingSleepCode.WAKEUP to (t0 + 600L),
        )

        val fused = mergeSleepNights(listOf(watch, ring), tzPlus8)

        assertEquals(1, fused.size)
        val night = fused.single()
        // ⚠⚠ **反向验证点**：把「无阶段」当成浅睡 ⇒ 表侧会抢走 DEEP ⇒ 这里会变成 LIGHT ⇒ **本用例必红**
        val overlap = requireNotNull(
            segmentCovering(night, (t0 + 300L) * 1000L, (t0 + 600L) * 1000L),
        )
        assertEquals(SleepStage.DEEP, overlap.stage)
        // ⚠ 表侧**独有**的那一段仍保留、阶段仍为 null（**不编阶段**）
        val watchOnly = requireNotNull(
            segmentCovering(night, (t0 - 600L) * 1000L, t0 * 1000L),
        )
        assertNull(watchOnly.stage)
        // ⚠ 两个来源 ⇒ 融合夜**自成一个来源**（⚠ 不谎报成某一方）
        assertEquals(SLEEP_FUSED_SOURCE_ID, night.sourceId)
    }

    // ------------------------------------------------------------------ ② 两侧都 null ⇒ 重叠区仍是 null

    /**
     * ⚠⭐ **两侧阶段都 null ⇒ 重叠区仍是 null**（⚠ **绝不编阶段**）。
     *
     * - 表侧：`[t0-600s, t0+600s]` 全程无阶段；
     * - 戒指：`(t0, t0+300s]` 浅睡（码 1 折算）+ `(t0+300s, t0+900s]` **码 0（未定义）⇒ 阶段缺省**。
     *
     * ⇒ ⇒ 两边都没阶段的区间 `[t0+300s, t0+600s]` 融合后**仍是 null**。
     */
    @Test
    fun `两侧阶段都缺省时重叠区仍是缺省`() {
        val watch = watchNight(
            listOf(
                SleepSegment(
                    startMs = (t0 - 600L) * 1000L,
                    endMs = (t0 + 600L) * 1000L,
                    stage = null,
                ),
            ),
        )
        val ring = ringNight(
            LuckRingSleepCode.START to t0,
            LuckRingSleepCode.NONE to (t0 + 300L),
            LuckRingSleepCode.NONE to (t0 + 600L),
            LuckRingSleepCode.WAKEUP to (t0 + 900L),
        )

        val fused = mergeSleepNights(listOf(watch, ring), tzPlus8)

        assertEquals(1, fused.size)
        val night = fused.single()
        // ⚠⚠ **反向验证点**：兜底成浅睡 ⇒ 这里会变成 LIGHT ⇒ **本用例必红**（红线：不编数据）
        val bothMissing = requireNotNull(
            segmentCovering(night, (t0 + 300L) * 1000L, (t0 + 600L) * 1000L),
        )
        assertNull(bothMissing.stage)
        // ⚠ 戒指侧**自己**的码 0 区间也不许被编成阶段
        val ringOnly = requireNotNull(
            segmentCovering(night, (t0 + 600L) * 1000L, (t0 + 900L) * 1000L),
        )
        assertNull(ringOnly.stage)
        // ⚠ 戒指侧**真有**阶段的那一段不被表侧「洗掉」（⇒ 阶段优先级是「深 > 浅 > … > 无」）
        val ringStage = requireNotNull(
            segmentCovering(night, t0 * 1000L, (t0 + 300L) * 1000L),
        )
        assertEquals(SleepStage.LIGHT, ringStage.stage)
    }

    private companion object {
        /** 东八区（分钟）。 */
        const val TZ_PLUS_8: Int = 480

        /** 戒指设备 id（本地 UUID）。 */
        const val RING_DEVICE_ID: String = "8f2a5c31-0d6e-4b7a-9f11-2c3d4e5f6a7b"

        /** 表侧来源 wire 串。 */
        const val WATCH_SOURCE_ID: String = "WEARABLE|huawei-watch|watch-0001|sleep"
    }
}
