package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠载荷解析**（[LuckRingSleepParser]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **区间 `(t_{i-1}, t_i]` 归「前一个事件的码」** | 改成归当前事件的码 ⇒ **失败**（整条时间线错位一段） |
 * | 2 | ⚠ **码 1（入睡）在归属时折算为码 3（浅睡）** | 忘了折算 ⇒ 首段码变 1 ⇒ **失败** |
 * | 3 | ⚠ **码 4（醒来）不产生任何阶段段** | 让它产段 ⇒ **失败**（SDK 的 JSON 里只会有 "2"/"3"/"5"） |
 * | 4 | **最后一段仍归 `c_{n-1}`**（终点是码 4 的时刻） | 改成不产最后一段 ⇒ **失败** |
 * | 5 | **会话切分 = 码 1 开、码 4 收** | 改成按日期切 ⇒ **失败** |
 * | 6 | **两种段步长都能解析**（可变 `1+5×count` / 固定 76B） | 只实现一种 ⇒ 另一种的用例 **失败** |
 * | 7 | **结果里带「用了哪种步长」的标记** | 不带 ⇒ 判读不了 ⇒ **失败** |
 * | 8 | **未知阶段码 ⇒ 整个载荷解析失败**（不猜、不用默认值） | 兜底成 NONE ⇒ **失败**（红线：不编数据） |
 * | 9 | **字节没对齐 ⇒ 解析失败** | 硬解析 ⇒ **失败** |
 * | 10 | 没等到码 4 ⇒ 会话标 `closed = false` | 当成闭合 ⇒ **失败**（把「没醒来」说成「醒了」） |
 * | 11 | 阶段码表与原厂 `CEBC.SLEEPSTATUS` **逐个一致** | 改码 ⇒ **失败** |
 */
class LuckRingSleepPayloadTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock、不用随机数）

    /** 造字节数组（夹具用）。 */
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** 往目标数组的 [offset] 处写 4 字节小端。 */
    private fun putLe32(target: ByteArray, offset: Int, value: Long) {
        LuckRingBytes.u32LeToBytes(value).copyInto(destination = target, destinationOffset = offset)
    }

    /**
     * **可变步长**载荷：1 段、4 个条目 `[ (1,t0), (3,t1), (2,t2), (4,t3) ]`。
     *
     * ```
     * [0..1] 保留
     * [2]    段数 = 1
     * [3]    本段条目数 = 4
     * [4..8]   (码 1, 1000)
     * [9..13]  (码 3, 1600)
     * [14..18] (码 2, 2200)
     * [19..23] (码 4, 2800)
     * ```
     */
    private val variableStridePayload = bytes(
        0x00, 0x00, 0x01,
        0x04,
        0x01, 0xE8, 0x03, 0x00, 0x00,
        0x03, 0x40, 0x06, 0x00, 0x00,
        0x02, 0x98, 0x08, 0x00, 0x00,
        0x04, 0xF0, 0x0A, 0x00, 0x00,
    )

    /**
     * **固定 76 字节步长**载荷：2 段、每段 2 个条目 `[ (1,1000), (3,1600) ]` / `[ (2,2200), (4,2800) ]`。
     *
     * ⚠ 段尾的填充字节全 0 ⇒ 走「可变步长」时 `count` 读成 0 ⇒ 越界 ⇒ **必须回退**到固定步长。
     */
    private val fixedStridePayload: ByteArray = ByteArray(155).also { out ->
        out[2] = 2 // 段数 = 2
        out[3] = 2 // 第 1 段条目数
        out[4] = 1 // 条目 0：码 1
        putLe32(out, 5, 1000L)
        out[9] = 3 // 条目 1：码 3
        putLe32(out, 10, 1600L)
        out[79] = 2 // 第 2 段条目数
        out[80] = 2 // 条目 2：码 2
        putLe32(out, 81, 2200L)
        out[85] = 4 // 条目 3：码 4
        putLe32(out, 86, 2800L)
    }

    /** **未闭合**载荷：1 段、2 个条目 `[ (1,1000), (3,1600) ]`（没有码 4）。 */
    private val unclosedPayload = bytes(
        0x00, 0x00, 0x01,
        0x02,
        0x01, 0xE8, 0x03, 0x00, 0x00,
        0x03, 0x40, 0x06, 0x00, 0x00,
    )

    // ------------------------------------------------------------------ ① 两种段步长

    @Test
    fun `可变步长解析出全部事件`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(variableStridePayload))

        assertEquals(4, parsed.events.size)
        assertEquals(LuckRingSleepCode.START, parsed.events[0].code)
        assertEquals(1000L, parsed.events[0].timestampSeconds)
        assertEquals(LuckRingSleepCode.LIGHT, parsed.events[1].code)
        assertEquals(1600L, parsed.events[1].timestampSeconds)
        assertEquals(LuckRingSleepCode.DEEP, parsed.events[2].code)
        assertEquals(2200L, parsed.events[2].timestampSeconds)
        assertEquals(LuckRingSleepCode.WAKEUP, parsed.events[3].code)
        assertEquals(2800L, parsed.events[3].timestampSeconds)
    }

    @Test
    fun `可变步长的结果标记为可变`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(variableStridePayload))
        // ⚠⚠ **反向验证点**：不标记步长 ⇒ 真机判读不了 ⇒ **本用例必红**
        assertEquals(LuckRingSleepStride.VARIABLE, parsed.stride)
    }

    @Test
    fun `固定七十六字节步长解析出全部事件`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(fixedStridePayload))

        assertEquals(4, parsed.events.size)
        assertEquals(LuckRingSleepCode.START, parsed.events[0].code)
        assertEquals(1000L, parsed.events[0].timestampSeconds)
        assertEquals(LuckRingSleepCode.LIGHT, parsed.events[1].code)
        assertEquals(LuckRingSleepCode.DEEP, parsed.events[2].code)
        assertEquals(LuckRingSleepCode.WAKEUP, parsed.events[3].code)
    }

    @Test
    fun `固定步长的结果标记为固定`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(fixedStridePayload))
        // ⚠⚠ **反向验证点**：把固定步长误判成可变 ⇒ **本用例必红**
        assertEquals(LuckRingSleepStride.FIXED_76, parsed.stride)
    }

    @Test
    fun `两种步长解析出同样的事件与区间`() {
        val variable = requireNotNull(LuckRingSleepParser.parse(variableStridePayload))
        val fixed = requireNotNull(LuckRingSleepParser.parse(fixedStridePayload))

        // ⚠ 两种步长只是「排布」不同 ⇒ **语义必须一致**
        assertEquals(variable.events, fixed.events)
        assertEquals(
            variable.sessions.single().segments,
            fixed.sessions.single().segments,
        )
    }

    // ------------------------------------------------------------------ ② 区间归属（**最容易写错的地方**）

    @Test
    fun `区间归属前一个事件的码`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(variableStridePayload))
        val segments = parsed.sessions.single().segments

        // ⚠⚠ **反向验证点**：改成「归当前事件的码」⇒ 三段的码会整体错位一段 ⇒ **本用例必红**
        assertEquals(3, segments.size)

        assertEquals(LuckRingSleepCode.LIGHT, segments[0].stageCode) // (1000, 1600] ← 码 1 折算成 3
        assertEquals(1000L, segments[0].startSeconds)
        assertEquals(1600L, segments[0].endSeconds)

        assertEquals(LuckRingSleepCode.LIGHT, segments[1].stageCode) // (1600, 2200] ← 前一个事件码 3
        assertEquals(1600L, segments[1].startSeconds)
        assertEquals(2200L, segments[1].endSeconds)

        assertEquals(LuckRingSleepCode.DEEP, segments[2].stageCode) // (2200, 2800] ← 前一个事件码 2
        assertEquals(2200L, segments[2].startSeconds)
        assertEquals(2800L, segments[2].endSeconds)
    }

    @Test
    fun `入睡码折算为浅睡`() {
        val events = listOf(
            LuckRingSleepEvent(LuckRingSleepCode.START, 1000L),
            LuckRingSleepEvent(LuckRingSleepCode.DEEP, 1600L),
        )
        val segments = LuckRingSleepParser.buildSegments(events)

        assertEquals(1, segments.size)
        // ⚠⚠ **反向验证点**：忘了折算 ⇒ 首段码会是 1 ⇒ **本用例必红**
        assertEquals(LuckRingSleepCode.LIGHT, segments[0].stageCode)
    }

    @Test
    fun `醒来码不产生阶段段`() {
        val events = listOf(
            LuckRingSleepEvent(LuckRingSleepCode.START, 1000L),
            LuckRingSleepEvent(LuckRingSleepCode.WAKEUP, 1600L),
            LuckRingSleepEvent(LuckRingSleepCode.DEEP, 2200L),
        )
        val segments = LuckRingSleepParser.buildSegments(events)

        // ⚠⚠ **反向验证点**：让码 4 产段 ⇒ 会多出一段「清醒」⇒ **本用例必红**
        // ⇒ 只有 (1000, 1600] 这一段（归码 1 ⇒ 折算 3）；(1600, 2200] 的前一个事件是码 4 ⇒ 不产段
        assertEquals(1, segments.size)
        assertEquals(LuckRingSleepCode.LIGHT, segments[0].stageCode)
        assertEquals(1000L, segments[0].startSeconds)
        assertEquals(1600L, segments[0].endSeconds)
    }

    @Test
    fun `最后一段仍归前一个事件的码即使终点是醒来`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(variableStridePayload))
        val segments = parsed.sessions.single().segments

        // ⚠⚠ **反向验证点**：把最后一段丢掉（认为「醒来就不算段」）⇒ **本用例必红**
        assertEquals(3, segments.size)
        assertEquals(LuckRingSleepCode.DEEP, segments.last().stageCode)
        assertEquals(2800L, segments.last().endSeconds)
    }

    // ------------------------------------------------------------------ ③ 会话切分

    @Test
    fun `会话按入睡与醒来切分`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(variableStridePayload))
        val session = parsed.sessions.single()

        assertEquals(1000L, session.startSeconds)
        assertEquals(2800L, session.endSeconds)
        assertTrue(session.closed)
        assertEquals(4, session.events.size)
    }

    @Test
    fun `没等到醒来码的会话标记为未闭合`() {
        val parsed = requireNotNull(LuckRingSleepParser.parse(unclosedPayload))
        val session = parsed.sessions.single()

        // ⚠⚠ **反向验证点**：当成闭合 ⇒ 等于把「没醒来」说成「醒了」⇒ **本用例必红**
        assertEquals(false, session.closed)
        assertEquals(1000L, session.startSeconds)
        assertEquals(1600L, session.endSeconds)
    }

    @Test
    fun `没有入睡码的事件不归属任何会话`() {
        val events = listOf(LuckRingSleepEvent(LuckRingSleepCode.DEEP, 1000L))
        // ⚠ 没有码 1 ⇒ 不该凭空造一个会话（红线：不编数据）
        assertTrue(LuckRingSleepParser.splitSessions(events).isEmpty())
    }

    // ------------------------------------------------------------------ ④ 失败路径

    @Test
    fun `未知阶段码导致解析失败`() {
        val payload = variableStridePayload.copyOf()
        payload[4] = 0x09 // 未知阶段码
        // ⚠⚠ **反向验证点**：兜底成 NONE ⇒ **本用例必红**（红线：不猜）
        assertNull(LuckRingSleepParser.parse(payload))
    }

    @Test
    fun `载荷太短导致解析失败`() {
        assertNull(LuckRingSleepParser.parse(ByteArray(0)))
        assertNull(LuckRingSleepParser.parse(ByteArray(2)))
    }

    @Test
    fun `字节没对齐导致解析失败`() {
        val payload = variableStridePayload.copyOf(25) // 多出 1 个字节
        // ⚠ 两种步长都对不上 ⇒ 解析失败（不硬解析）
        assertNull(LuckRingSleepParser.parse(payload))
    }

    @Test
    fun `条目数越界导致解析失败`() {
        val payload = variableStridePayload.copyOf()
        payload[3] = 0x10 // count = 16 > 15
        assertNull(LuckRingSleepParser.parse(payload))
    }

    @Test
    fun `段数为零解析出空结果而不是失败`() {
        val payload = bytes(0x00, 0x00, 0x00)
        val parsed = LuckRingSleepParser.parse(payload)
        // ⚠ 设备「没有睡眠数据」是**合法**的 ⇒ 返回空结果（不是失败）
        assertNotNull(parsed)
        assertTrue(requireNotNull(parsed).events.isEmpty())
    }

    // ------------------------------------------------------------------ ⑤ 阶段码表

    @Test
    fun `阶段码表与原厂一致`() {
        // 依据 sleep-evidence.md §4.2（CEBC.SLEEPSTATUS）
        assertEquals(LuckRingSleepCode.NONE, LuckRingSleepCode.fromCode(0))
        assertEquals(LuckRingSleepCode.START, LuckRingSleepCode.fromCode(1))
        assertEquals(LuckRingSleepCode.DEEP, LuckRingSleepCode.fromCode(2))
        assertEquals(LuckRingSleepCode.LIGHT, LuckRingSleepCode.fromCode(3))
        assertEquals(LuckRingSleepCode.WAKEUP, LuckRingSleepCode.fromCode(4))
        assertEquals(LuckRingSleepCode.REM, LuckRingSleepCode.fromCode(5))
        // ⚠ 未知码返回 null（不抛异常）
        assertNull(LuckRingSleepCode.fromCode(6))
        assertNull(LuckRingSleepCode.fromCode(255))
    }
}
