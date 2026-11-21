package com.gohiking.core.wearable.driver.jring.sleep

import com.gohiking.core.wearable.driver.jring.RingBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **JRing 睡眠回包解析**（[RingSleepFrameParser]）的单元测试（**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | `0x11` 帧按取证报告的**字节布局**解出 epoch 秒 + 15 个逐分钟值 | 偏移写错一位 ⇒ 失败 |
 * | 2 | 帧太短 / epoch 不合理 ⇒ **返回 null**（异常数据不当数据） | 改成硬编 ⇒ 失败（红线：不编） |
 * | 3 | `0x16` **只**出「未知日数据」**不出分钟值** | 把它解析成分钟 ⇒ 失败（红线：不猜布局） |
 * | 4 | 其它回包码 ⇒ 「不是睡眠帧」（不崩） | 抛异常 ⇒ 失败 |
 */
class RingSleepFrameParserTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock）

    /**
     * 造一帧 `0x11`（**真实字节**；布局见取证报告 `SLEEP-RING.md` §3.2）。
     *
     * ```
     * 0x11 回包（20 字节）：
     *   [0]      0x11                 回包码
     *   [1..4]   u32 LE               本帧首分钟的绝对时间戳（epoch 秒）
     *   [5..19]  15 × u8              15 个「逐分钟睡眠值」，每值 = 1 分钟
     * ```
     */
    private fun sleepFrame(epochSeconds: Long, vararg values: Int): ByteArray {
        val frame = ByteArray(RingSleepFrameParser.FRAME_SIZE)
        frame[0] = 0x11
        RingBytes.writeLe32(frame, RingSleepFrameParser.TIMESTAMP_OFFSET, epochSeconds)
        values.forEachIndexed { index, value ->
            frame[RingSleepFrameParser.MINUTE_VALUES_OFFSET + index] = value.toByte()
        }
        return frame
    }

    /** 十六进制串 → 字节（⚠ 与仓库既有测试同款写法）。 */
    private fun hexFrame(hex: String): ByteArray =
        hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    /** 2026-11-19T00:00:00Z。 */
    private val epoch20261119T0000Z: Long = 1_795_046_400L

    // ------------------------------------------------------------------ ① `0x11` 正常解析

    @Test
    fun `0x11 帧按取证报告的字节布局解出起始秒与十五个逐分钟值`() {
        // ⚠⚠ **逐字段对照取证报告 §3.2 的布局**（这一条是「字节级证据」的锚点）：
        //   [0]      = 0x11                ← 回包码
        //   [1..4]   = 00 3C FE 6A         ← u32 LE epoch 秒 = 0x6AFE3C00 = 1795046400
        //                                          （= 2026-11-19T00:00:00Z）
        //   [5..19]  = 00 00 05 05 05 50 50 50 50 50 00 00 00 00 00
        //                                          ← 15 个逐分钟 u8（0..255），每值 = 1 分钟
        val frame = hexFrame("11 00 3C FE 6A 00 00 05 05 05 50 50 50 50 50 00 00 00 00 00")

        val sleep = RingSleepFrameParser.parse(frame) as? RingSleepFrame.Sleep

        assertNotNull(sleep)
        assertEquals(1_795_046_400L, requireNotNull(sleep).startEpochSeconds)
        assertEquals(15, sleep.minuteValues.size)
        assertEquals(
            listOf(0, 0, 5, 5, 5, 80, 80, 80, 80, 80, 0, 0, 0, 0, 0),
            sleep.minuteValues,
        )
    }

    @Test
    fun `0x11 帧的帧内分钟时刻按每分钟加 60 秒推进`() {
        val frame = sleepFrame(epoch20261119T0000Z, *IntArray(15) { 90 })

        val sleep = RingSleepFrameParser.parse(frame) as RingSleepFrame.Sleep

        assertEquals(epoch20261119T0000Z, sleep.epochSecondsAt(0))
        assertEquals(epoch20261119T0000Z + 60L, sleep.epochSecondsAt(1))
        assertEquals(epoch20261119T0000Z + 14 * 60L, sleep.epochSecondsAt(14))
    }

    @Test
    fun `0x11 帧多出来的字节不影响解析`() {
        // ⚠ 官方 SDK 只看前 20 字节 ⇒ 多出来的字节**必须被忽略**（不能多读出一个分钟值）
        val frame = sleepFrame(epoch20261119T0000Z, *IntArray(15) { 90 }) + byteArrayOf(0x7F, 0x7F, 0x7F, 0x7F)

        val sleep = RingSleepFrameParser.parse(frame) as? RingSleepFrame.Sleep

        assertNotNull(sleep)
        assertEquals(15, requireNotNull(sleep).minuteValues.size)
    }

    // ------------------------------------------------------------------ ② 异常数据不当数据

    @Test
    fun `0x11 帧太短时返回 null`() {
        // ⚠ **帧太短 ⇒ 不抛异常、也不硬编** ⇒ null
        val frame = sleepFrame(epoch20261119T0000Z, *IntArray(15) { 90 }).copyOf(19)

        assertNull(RingSleepFrameParser.parse(frame))
    }

    @Test
    fun `空帧返回 null`() {
        assertNull(RingSleepFrameParser.parse(ByteArray(0)))
    }

    @Test
    fun `0x11 帧的 epoch 为零时当异常数据返回 null`() {
        val frame = sleepFrame(0L, *IntArray(15) { 90 })

        assertNull(RingSleepFrameParser.parse(frame))
    }

    @Test
    fun `0x11 帧的 epoch 明显不合理时当异常数据返回 null`() {
        // ⚠ epoch 秒 = 1 ⇒ 落在合理区间之外 ⇒ 当异常数据（**不编**一个 1970 年的夜）
        val frame = sleepFrame(1L, *IntArray(15) { 90 })

        assertNull(RingSleepFrameParser.parse(frame))
    }

    // ------------------------------------------------------------------ ③ `0x16` 不猜布局

    @Test
    fun `0x16 回包只出未知日数据不出分钟值`() {
        // ⚠⚠ **红线**：`0x16` 的布局【未知】⇒ ⇒ **绝不**把它解析成分钟值
        val frame = hexFrame("16 00 3C FE 6A 11 22 33 44 55 66 77 88 99 AA BB CC DD EE FF")

        val result = RingSleepFrameParser.parse(frame)

        assertTrue(result is RingSleepFrame.UnknownDayData)
        // ⚠ **不是**睡眠帧（更不是带分钟值的睡眠帧）
        assertTrue(result !is RingSleepFrame.Sleep)
    }

    @Test
    fun `0x16 回包原样保留原始字节`() {
        val frame = hexFrame("16 00 3C FE 6A 11 22 33 44 55 66 77 88 99 AA BB CC DD EE FF")

        val unknown = RingSleepFrameParser.parse(frame) as RingSleepFrame.UnknownDayData

        assertEquals(0x16, unknown.code)
        assertEquals(20, unknown.raw.size)
        assertEquals(
            "16 00 3C FE 6A 11 22 33 44 55 66 77 88 99 AA BB CC DD EE FF",
            unknown.rawHex,
        )
        // ⚠ 诊断串里必须写明「布局未知」⇒ 将来有硬件时看到日志就知道该去核对什么
        assertTrue(unknown.diagnostic.contains("未知"))
    }

    @Test
    fun `0x16 回包保留的是副本外部改不动`() {
        val frame = hexFrame("16 00 3C FE 6A 11 22 33 44 55 66 77 88 99 AA BB CC DD EE FF")

        val unknown = RingSleepFrameParser.parse(frame) as RingSleepFrame.UnknownDayData
        frame[1] = 0x7F

        assertEquals(0x00, unknown.raw[1].toInt())
    }

    // ------------------------------------------------------------------ ④ 其它回包码

    @Test
    fun `回包码既不是 0x11 也不是 0x16 时判为不是睡眠帧`() {
        val frame = hexFrame("14 00 3C FE 6A 50 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")

        val result = RingSleepFrameParser.parse(frame)

        assertEquals(RingSleepFrame.NotSleep(0x14), result)
    }

    @Test
    fun `不是睡眠帧时同样不会抛异常`() {
        // ⚠ 私有协议无版本协商 ⇒ 固件升级可能改帧格式 ⇒ 未知码**降级**、**不崩**
        val frame = ByteArray(3) { 0x7A }

        val result = RingSleepFrameParser.parse(frame)

        assertEquals(RingSleepFrame.NotSleep(0x7A), result)
    }
}
