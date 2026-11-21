package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.domain.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * **睡眠载荷 → 一夜一夜**（[LuckRingSleepAccumulator]）的单元测试（**纯 JVM**）。
 *
 * ⚠ **夹具一律走真实字节**（[LuckRingSleepParser.parse]）⇒ ⇒ 测的是**真实链路**。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **一夜 ⇒ 一行**，且 `fallAsleepAtMs` **逐字等于**码 1 的时间戳 | 取「首段起点」的近似值 ⇒ **失败** |
 * | 2 | ⚠ `wakeUpAtMs` **逐字等于**码 4 的时间戳 | 用「最后一个事件时刻」顶替 ⇒ **失败**（没醒来 ≠ 最后一刻） |
 * | 3 | ⚠ **两段相接（`a.end == b.start`）⇒ 仍是一夜** | 改成「必须留空档」⇒ **失败**（分夜判据是「重叠**或相接**」） |
 * | 4 | ⚠ **两段之间有缺口 ⇒ 两夜** | 把缺口连起来 ⇒ **失败**（连缺口 = 编数据） |
 * | 5 | ⚠⚠ **未闭合会话 ⇒ 丢弃它的最后一段**（其余段保留） | 不丢 ⇒ 等于**编了一个没发生过的醒来** ⇒ **失败** |
 * | 6 | ⚠ **未闭合会话只剩一段 ⇒ 不产出夜** | 产出一个「半截夜」⇒ **失败**（落库侧塞进永远读不出来的死行） |
 * | 7 | ⚠ **来源 wire 串** = `WEARABLE|luckring|<deviceId>|sleep` | 拼错 vendorId / channel ⇒ **失败** |
 * | 8 | ⚠ **同一批落两次 ⇒ 结果逐字相同**（去重键幂等的前提） | 结果随调用次数变 ⇒ **失败** |
 * | 9 | ⚠ **时区偏移可注入** ⇒ 换偏移归属日跟着变 | 写死系统默认时区 ⇒ **失败** |
 * | 10 | ⚠ **空载荷 ⇒ 不产出夜** | 造一个空的假夜 ⇒ **失败**（红线：不编数据） |
 */
class LuckRingSleepAccumulatorTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock）

    /** 造一个「**可变步长**」载荷（1 段、若干条目）。 */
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

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 设备 id（**本地 UUID**，不含 MAC）。 */
    private val deviceId: String = "8f2a5c31-0d6e-4b7a-9f11-2c3d4e5f6a7b"

    /** 累加器（⚠ 时区偏移**总是显式给** ⇒ 红线：时区必填注入）。 */
    private fun accumulator(tz: Int = tzPlus8) = LuckRingSleepAccumulator(tzOffsetMinutes = tz)

    // ------------------------------------------------------------------ ① 一夜 ⇒ 一行

    @Test
    fun `一夜一行且入睡与醒来逐字相等`() {
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.LIGHT to 1600L,
            LuckRingSleepCode.DEEP to 2200L,
            LuckRingSleepCode.WAKEUP to 2800L,
        )

        val nights = accumulator().accumulateNights(payload, deviceId)

        assertEquals(1, nights.size)
        val night = nights.single()
        // ⚠⚠ **反向验证点**：入睡取「首段起点」的近似值 ⇒ 这里会偏 ⇒ **本用例必红**
        assertEquals(1000L * 1000L, night.fallAsleepAtMs)
        // ⚠ 醒来 = 码 4 的时刻（**逐字相等**）
        assertEquals(2800L * 1000L, night.wakeUpAtMs)
        assertEquals(3, night.segments.size)
        assertEquals(SleepStage.LIGHT, night.segments[0].stage)
        assertEquals(SleepStage.DEEP, night.segments[2].stage)
    }

    // ------------------------------------------------------------------ ② 分夜判据（相接 = 一夜 / 有缺口 = 两夜）

    /**
     * ⚠⭐ **两段相接（`a.end == b.start`）⇒ 仍是一夜**。
     *
     * ⚠ **判据**（`SleepNights.groupByConnectedComponent` 的实现）：**新分量的判据是
     * 「这一段的开始**晚于**当前分量的最远结束」** ⇒ ⇒ `a.end == b.start` 时**不算晚**
     * ⇒ ⇒ **同一个连通分量 ⇒ 一夜**。
     *
     * ⚠ **反向验证点**：把判据改成「必须留空档」⇒ 这里会变成 2 夜 ⇒ **本用例必红**。
     */
    @Test
    fun `两段相接仍是一夜`() {
        // ⚠ 两个会话：会话一 1000→1600、会话二 1600→2200 ⇒ 两段**首尾相接**
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.WAKEUP to 1600L,
            LuckRingSleepCode.START to 1600L,
            LuckRingSleepCode.WAKEUP to 2200L,
        )

        val nights = accumulator().accumulateNights(payload, deviceId)

        assertEquals(1, nights.size)
        val night = nights.single()
        assertEquals(2, night.segments.size)
        assertEquals(1000L * 1000L, night.fallAsleepAtMs)
        assertEquals(2200L * 1000L, night.wakeUpAtMs)
    }

    /**
     * ⚠⭐ **两段之间有缺口 ⇒ 两夜**（缺口**绝不许**被连起来 —— 连起来 = 编数据）。
     */
    @Test
    fun `两段之间有缺口是两夜`() {
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.WAKEUP to 1600L,
            LuckRingSleepCode.START to 2000L,
            LuckRingSleepCode.WAKEUP to 2600L,
        )

        val nights = accumulator().accumulateNights(payload, deviceId)

        // ⚠⚠ **反向验证点**：把缺口连起来（或改回按日期分组）⇒ 这里会变成 1 夜 ⇒ **本用例必红**
        assertEquals(2, nights.size)
        assertEquals(1000L * 1000L, nights[0].fallAsleepAtMs)
        assertEquals(1600L * 1000L, nights[0].wakeUpAtMs)
        assertEquals(2000L * 1000L, nights[1].fallAsleepAtMs)
        assertEquals(2600L * 1000L, nights[1].wakeUpAtMs)
    }

    // ------------------------------------------------------------------ ③ 未闭合会话

    /**
     * ⚠⚠ **未闭合会话 ⇒ 丢弃它的最后一段**（其余段保留）。
     *
     * ⚠ 未闭合会话的 `endSeconds` = **最后一个事件时刻**（不是「真的醒来时刻」）
     * ⇒ ⇒ 它的最后一段的终点是**假的** ⇒ ⇒ 保留 = **编了一个没发生过的醒来**。
     */
    @Test
    fun `未闭合会话丢掉最后一段`() {
        // ⚠ 没有码 4 ⇒ 会话 `closed = false` ⇒ 原始段 = [(1000,1600], (1600,2200]]
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.LIGHT to 1600L,
            LuckRingSleepCode.DEEP to 2200L,
        )

        val nights = accumulator().accumulateNights(payload, deviceId)

        assertEquals(1, nights.size)
        val night = nights.single()
        // ⚠⚠ **反向验证点**：不丢最后一段 ⇒ 这里会是 2 段、醒来 = 2200 ⇒ **本用例必红**
        assertEquals(1, night.segments.size)
        assertEquals(1000L * 1000L, night.segments[0].startMs)
        assertEquals(1600L * 1000L, night.segments[0].endMs)
        // ⚠ 醒来时刻**不是**最后一个事件时刻（2200）⇒ 而是保留下来的那一段的终点
        assertEquals(1600L * 1000L, night.wakeUpAtMs)
    }

    @Test
    fun `未闭合会话只剩一段时不产出夜`() {
        // ⚠ 丢完最后一段 ⇒ 一段都不剩 ⇒ ⇒ **不许**造一个「半截夜」出来
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.LIGHT to 1600L,
        )

        assertTrue(accumulator().accumulateNights(payload, deviceId).isEmpty())
    }

    // ------------------------------------------------------------------ ④ 来源 wire 串

    @Test
    fun `来源wire串精确`() {
        val sourceId = LuckRingSleepAccumulator.sourceIdOf(deviceId)

        assertEquals("WEARABLE|luckring|$deviceId|sleep", sourceId)
        // ⚠ 能被仲裁层的 `fromWire` 原样解回来 ⇒ **同一份口径**
        val parsed = DataSourceId.fromWire(sourceId)
        assertNotNull(parsed)
        assertEquals(SourceKind.WEARABLE, requireNotNull(parsed).kind)
        assertEquals("luckring", parsed.vendorId)
        assertEquals(deviceId, parsed.deviceId)
        assertEquals("sleep", parsed.channel)
    }

    @Test
    fun `一夜的来源wire串就是累加器给的那一个`() {
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.WAKEUP to 1600L,
        )

        val night = accumulator().accumulateNights(payload, deviceId, "LuckRing").single()

        assertEquals(LuckRingSleepAccumulator.sourceIdOf(deviceId), night.sourceId)
        assertEquals("LuckRing", night.sourceName)
    }

    // ------------------------------------------------------------------ ⑤ 幂等 / 时区 / 空载荷

    @Test
    fun `同一批落两次结果完全相同`() {
        val payload = parseOf(
            LuckRingSleepCode.START to 1000L,
            LuckRingSleepCode.LIGHT to 1600L,
            LuckRingSleepCode.DEEP to 2200L,
            LuckRingSleepCode.WAKEUP to 2800L,
        )

        val first = accumulator().accumulateNights(payload, deviceId, "LuckRing")
        val second = accumulator().accumulateNights(payload, deviceId, "LuckRing")

        // ⚠⚠ **反向验证点**：掺随机 / 掺顺序 ⇒ 这里会不等 ⇒ **本用例必红**
        //   （落库去重键 =（来源，本夜首段起点）⇒ ⇒ **首段起点必须稳定** ⇒ ⇒ 入睡时刻也稳定）
        assertEquals(first, second)
        assertEquals(first.single().fallAsleepAtMs, second.single().fallAsleepAtMs)
        assertEquals(first.single().wakeUpAtMs, second.single().wakeUpAtMs)
    }

    @Test
    fun `归属日随时区偏移变化`() {
        // ⚠ 2023-11-14T22:13:20Z ⇒ 东八区是**次日** 06:13 ⇒ 归属 11-15
        val payload = parseOf(
            LuckRingSleepCode.START to 1_700_000_000L,
            LuckRingSleepCode.WAKEUP to 1_700_000_600L,
        )

        assertEquals(
            LocalDate.of(2023, 11, 15),
            accumulator(tz = tzPlus8).accumulateNights(payload, deviceId).single().localDate,
        )
        // ⚠ 同一批字节、UTC ⇒ 归属 11-14 ⇒ ⇒ **证明归属日不是写死的**
        assertEquals(
            LocalDate.of(2023, 11, 14),
            accumulator(tz = 0).accumulateNights(payload, deviceId).single().localDate,
        )
    }

    @Test
    fun `空载荷不产出夜`() {
        // ⚠⚠ **审查修复：SPC-3-07** —— 公开 API **不许**产出**空夜**
        //   ⇒ ⇒ **没有合法段 ⇒ 返回空列表**（不是「入睡 / 醒来 null、总时长 0」的假夜）。
        val payload = parseOf()

        assertTrue(accumulator().accumulateNights(payload, deviceId).isEmpty())
    }
}
