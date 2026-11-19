package com.gohiking.core.wearable.driver.huawei.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **华为表睡眠原始文件解析器 + 日级聚合**的单元测试（**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **16 字节定长记录**（尾部残字节丢弃并计数） | 把步长改成 11 ⇒ 失败 |
 * | 2 | **时间是小端**（哨兵 `0x01020304`） | 改成大端 ⇒ **失败** |
 * | 3 | **非法记录丢弃**（`start=0` / `end<=start`） | 去掉丢弃规则 ⇒ 失败 |
 * | 4 | **TLV 长度宽度**（ACC = u8 / PPG = u16） | 两者互换 ⇒ 失败 |
 * | 5 | **未知 type 跳 1 字节继续** | 改成跳过整条 ⇒ 失败 |
 * | 6 | **长度越界不崩 + 记失败位置** | 去掉越界检查 ⇒ 越界 / 失败 |
 * | 7 | **跨本地午夜按「开始时刻」归属** | 改成按结束时刻 ⇒ **失败** |
 * | 8 | **时区偏移可注入** | 写死偏移 ⇒ **失败** |
 * | 9 | **日志格式纯 ASCII** | 改成中文标点 ⇒ 失败 |
 *
 * ## 证据
 *
 * 取证报告 `…\cases\20261118-huawei-watch\SLEEP-FORMAT.md` §6.1 / §6.2 / §8。
 */
class HuaweiSleepParserTest {

    // ------------------------------------------------------------------ 夹具（合成字节）

    /** 4 字节小端。 */
    private fun u32le(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    /** 2 字节小端。 */
    private fun u16le(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
    )

    /**
     * 一条 `sleep_state.bin` 的记录（16 字节）。
     *
     * ```
     * [start:u32][end:u32][fieldA:u16][fieldB:u8][5 字节未用]
     * ```
     */
    private fun stateRecord(
        start: Long,
        end: Long,
        fieldA: Int = 0,
        fieldB: Int = 0,
    ): ByteArray = u32le(start) + u32le(end) + u16le(fieldA) + byteArrayOf(
        fieldB.toByte(),
        0, 0, 0, 0, 0,
    )

    /** 一条 ACC 记录（`[0x01][len:u8][time:u32][status:u16]`）。 */
    private fun accRecord(time: Long, status: Int, length: Int = 6): ByteArray =
        byteArrayOf(0x01, length.toByte()) + u32le(time) + u16le(status)

    /** 一条 PPG 记录（`[0x02][len:u16][time:u32][count:u8][波形]`）。 */
    private fun ppgRecord(time: Long, wave: ByteArray): ByteArray {
        val length = 5 + wave.size
        return byteArrayOf(0x02) + u16le(length) + u32le(time) +
            byteArrayOf(wave.size.toByte()) + wave
    }

    // ------------------------------------------------------------------ 时间常量（UTC）

    /** 2026-11-19T00:00:00Z。 */
    private val utcMidnight1119: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    /** 2026-11-19T16:30:00Z（= 本地 UTC+8 的 2026-11-20 00:30 ⇒ **跨本地午夜**）。 */
    private val utc1630Local: Long = utcMidnight1119 + 16 * 3600 + 30 * 60

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    // ------------------------------------------------------------------ ① state：布局

    @Test
    fun `state 合成三条记录解析出三段且起止正确`() {
        val bytes = stateRecord(utc2310Local, utc2310Local + 1800) +
            stateRecord(utc2310Local + 3600, utc2310Local + 5400) +
            stateRecord(utc2310Local + 7200, utc2310Local + 9000)

        val result = HuaweiSleepState.parseSleepState(bytes)

        assertEquals(3, result.segments.size)
        assertEquals(3, result.recordCount)
        assertEquals(0, result.invalidRecordCount)
        assertEquals(0, result.trailingBytesDiscarded)
        assertFalse(result.isEmpty)
        assertEquals(utc2310Local, result.segments[0].startEpochSeconds)
        assertEquals(utc2310Local + 1800, result.segments[0].endEpochSeconds)
        assertEquals(utc2310Local + 3600, result.segments[1].startEpochSeconds)
        assertEquals(utc2310Local + 7200, result.segments[2].startEpochSeconds)
        assertEquals(1800L, result.segments[0].durationSeconds)
    }

    @Test
    fun `state 长度不是十六的倍数时丢弃尾部并计数`() {
        val bytes = stateRecord(utc2310Local, utc2310Local + 1800) +
            byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)

        val result = HuaweiSleepState.parseSleepState(bytes)

        assertEquals(1, result.segments.size)
        assertEquals(1, result.recordCount)
        assertEquals(5, result.trailingBytesDiscarded)
    }

    @Test
    fun `state 空文件返回空结果且标记为空`() {
        val result = HuaweiSleepState.parseSleepState(ByteArray(0))

        assertTrue(result.isEmpty)
        assertEquals(0, result.segments.size)
        assertEquals(0, result.recordCount)
        assertEquals(0, result.trailingBytesDiscarded)
    }

    @Test
    fun `state 垃圾字节不崩且全部记为非法记录`() {
        // ⚠ 全 0xFF ⇒ start = 0xFFFFFFFF、end = 0xFFFFFFFF ⇒ `end <= start` ⇒ 非法
        val bytes = ByteArray(16 * 3) { 0xFF.toByte() }

        val result = HuaweiSleepState.parseSleepState(bytes)

        assertEquals(0, result.segments.size)
        assertEquals(3, result.recordCount)
        assertEquals(3, result.invalidRecordCount)
        assertFalse(result.isEmpty)
    }

    @Test
    fun `state 时间按小端读取_哨兵值`() {
        // ⚠ 哨兵 0x01020304 ⇒ 小端字节 = 04 03 02 01
        //   ⇒ 读成大端会得到 0x04030201（= 67305985）⇒ **这条测试会红**
        val bytes = stateRecord(0x01020304L, 0x05060708L)

        val result = HuaweiSleepState.parseSleepState(bytes)

        assertEquals(1, result.segments.size)
        assertEquals(0x01020304L, result.segments[0].startEpochSeconds)
        assertEquals(0x05060708L, result.segments[0].endEpochSeconds)
    }

    @Test
    fun `state 非法记录被丢弃_起点为零或结束不晚于开始`() {
        val bytes = stateRecord(0L, 100L) + // start == 0 ⇒ 非法
            stateRecord(500L, 500L) + // end == start ⇒ 非法
            stateRecord(500L, 400L) + // end < start ⇒ 非法
            stateRecord(500L, 900L) // 合法

        val result = HuaweiSleepState.parseSleepState(bytes)

        assertEquals(4, result.recordCount)
        assertEquals(3, result.invalidRecordCount)
        assertEquals(1, result.segments.size)
        assertEquals(500L, result.segments[0].startEpochSeconds)
        assertEquals(900L, result.segments[0].endEpochSeconds)
    }

    @Test
    fun `state 未知字段解析出来但日志打码`() {
        // ⚠ 用**辨识度高的哨兵值**（48879 / 122）⇒ 日志里一旦出现就说明没打码
        val bytes = stateRecord(utc2310Local, utc2310Local + 60, fieldA = 0xBEEF, fieldB = 0x7A)

        val result = HuaweiSleepState.parseSleepState(bytes)

        assertEquals(0xBEEF, result.segments[0].unknownFieldA)
        assertEquals(0x7A, result.segments[0].unknownFieldB)
        // ⚠⚠ **未知字段不许出现在日志里**（防止被误读成「深睡时长」之类）
        val text = result.segments[0].toString()
        assertFalse(text.contains("48879"))
        assertFalse(text.contains("122"))
        assertTrue(text.contains("unknownFieldA=<unknown>"))
    }

    // ------------------------------------------------------------------ ② data：TLV

    @Test
    fun `data 解析出加速度与心率记录`() {
        val bytes = accRecord(utc2310Local, status = 0x0102) +
            ppgRecord(utc2310Local + 60, byteArrayOf(1, 2, 3, 4)) +
            accRecord(utc2310Local + 120, status = 0x0003)

        val result = HuaweiSleepData.parseSleepData(bytes)

        assertEquals(2, result.accRecords.size)
        assertEquals(1, result.ppgRecords.size)
        assertEquals(0, result.unknownTypeCount)
        assertNull(result.failureOffset)
        assertEquals(utc2310Local, result.accRecords[0].timeEpochSeconds)
        assertEquals(0x0102, result.accRecords[0].unknownStatusBits)
        assertEquals(6, result.accRecords[0].payloadLength)
        assertEquals(utc2310Local + 60, result.ppgRecords[0].timeEpochSeconds)
        assertEquals(4, result.ppgRecords[0].count)
        assertEquals(9, result.ppgRecords[0].payloadLength)
    }

    @Test
    fun `data 未知类型跳过一字节后继续解析`() {
        // ⚠ 官方口径：未知 type ⇒ `off += 1`（跳过 1 字节，继续）
        val bytes = byteArrayOf(0x07) + accRecord(utc2310Local, status = 0x0001)

        val result = HuaweiSleepData.parseSleepData(bytes)

        assertEquals(1, result.unknownTypeCount)
        assertEquals(1, result.accRecords.size)
        assertEquals(utc2310Local, result.accRecords[0].timeEpochSeconds)
        assertNull(result.failureOffset)
    }

    @Test
    fun `data 长度越界时记失败位置且不崩`() {
        // ⚠ ACC 声明 200 字节载荷，但文件只剩 4 字节 ⇒ 越界
        val bytes = byteArrayOf(0x01, 200.toByte(), 0x11, 0x22, 0x33, 0x44)

        val result = HuaweiSleepData.parseSleepData(bytes)

        assertTrue(result.hasFailure)
        assertEquals(0, result.failureOffset)
        assertNotNull(result.failureReason)
        assertTrue(result.failureReason!!.contains("越界"))
        assertEquals(0, result.accRecords.size)
    }

    @Test
    fun `data 时间按小端读取_哨兵值`() {
        // ⚠ 哨兵 0x01020304 ⇒ 小端字节 = 04 03 02 01
        val bytes = accRecord(0x01020304L, status = 0x0A0B)

        val result = HuaweiSleepData.parseSleepData(bytes)

        assertEquals(1, result.accRecords.size)
        assertEquals(0x01020304L, result.accRecords[0].timeEpochSeconds)
        assertEquals(0x0A0B, result.accRecords[0].unknownStatusBits)
    }

    @Test
    fun `data 空文件返回空结果`() {
        val result = HuaweiSleepData.parseSleepData(ByteArray(0))

        assertEquals(0, result.accRecords.size)
        assertEquals(0, result.ppgRecords.size)
        assertEquals(0, result.unknownTypeCount)
        assertNull(result.failureOffset)
    }

    @Test
    fun `data 未知状态位不打码到日志`() {
        val bytes = accRecord(utc2310Local, status = 0xBEEF)

        val result = HuaweiSleepData.parseSleepData(bytes)

        assertEquals(0xBEEF, result.accRecords[0].unknownStatusBits)
        val text = result.accRecords[0].toString()
        assertFalse(text.contains("48879"))
        assertTrue(text.contains("unknownStatusBits=<unknown>"))
    }

    // ------------------------------------------------------------------ ③ 日级聚合

    @Test
    fun `跨本地午夜的分段按开始时刻归属到那一天`() {
        // ⚠ 2026-11-19 23:10 → 2026-11-20 07:05（本地 UTC+8）⇒ **跨本地午夜**
        val segment = SleepStateSegment(
            startEpochSeconds = utc2310Local,
            endEpochSeconds = utc2310Local + 28500,
            unknownFieldA = 0,
            unknownFieldB = 0,
        )

        val days = HuaweiSleepDay.aggregateByLocalDate(listOf(segment), tzPlus8)

        assertEquals(1, days.size)
        // ⚠⚠ **按开始时刻归属** ⇒ 11-19（若改成按结束时刻 ⇒ 会变成 11-20 ⇒ **这条测试会红**）
        assertEquals("2026-11-19", days[0].localDate.toString())
        assertEquals("23:10", days[0].fallAsleepLocal.toString().substring(11, 16))
        assertEquals("07:05", days[0].wakeUpLocal.toString().substring(11, 16))
    }

    @Test
    fun `总时长等于各段时长之和`() {
        val segments = listOf(
            SleepStateSegment(utcMidnight1119 + 12 * 3600, utcMidnight1119 + 13 * 3600, 0, 0),
            SleepStateSegment(utc2310Local, utc2310Local + 1800, 0, 0),
            SleepStateSegment(utc2310Local + 2700, utc2310Local + 4200, 0, 0),
        )

        val day = HuaweiSleepDay.aggregateByLocalDate(segments, tzPlus8).single()

        assertEquals(3600L + 1800L + 1500L, day.totalSleepSeconds)
        assertEquals(3, day.segments.size)
        assertEquals("1h55m", HuaweiSleepLog.formatDuration(day.totalSleepSeconds))
    }

    @Test
    fun `醒来次数等于分段数减一`() {
        val segments = listOf(
            SleepStateSegment(utcMidnight1119 + 12 * 3600, utcMidnight1119 + 13 * 3600, 0, 0),
            SleepStateSegment(utc2310Local, utc2310Local + 1800, 0, 0),
            SleepStateSegment(utc2310Local + 2700, utc2310Local + 4200, 0, 0),
        )

        val day = HuaweiSleepDay.aggregateByLocalDate(segments, tzPlus8).single()

        assertEquals(2, day.wakeUpCount)
        assertEquals(3 - 1, day.wakeUpCount)
        // ⚠ **单段 ⇒ 醒来 0 次**（不是 −1）
        val single = HuaweiSleepDay.aggregateByLocalDate(segments.take(1), tzPlus8).single()
        assertEquals(0, single.wakeUpCount)
    }

    @Test
    fun `换时区偏移后归属日期与本地时刻随之变化`() {
        // ⚠ 2026-11-19T16:30Z ⇒ UTC+8 是 **11-20 00:30**；UTC 是 **11-19 16:30**
        val segment = SleepStateSegment(utc1630Local, utc1630Local + 1800, 0, 0)

        val plus8 = HuaweiSleepDay.aggregateByLocalDate(listOf(segment), tzPlus8).single()
        val utc = HuaweiSleepDay.aggregateByLocalDate(listOf(segment), 0).single()

        // ⚠⚠ **换偏移 ⇒ 结果跟着变** ⇒ 证明换算**不是写死的**
        assertEquals("2026-11-20", plus8.localDate.toString())
        assertEquals("2026-11-19", utc.localDate.toString())
        assertEquals("00:30", plus8.fallAsleepLocal.toString().substring(11, 16))
        assertEquals("16:30", utc.fallAsleepLocal.toString().substring(11, 16))
        assertEquals(tzPlus8, plus8.tzOffsetMinutes)
        assertEquals(0, utc.tzOffsetMinutes)
    }

    @Test
    fun `按本地日期取某一天且没有那天时返回空`() {
        val segment = SleepStateSegment(utc1630Local, utc1630Local + 1800, 0, 0)
        val segments = listOf(segment)

        val hit = HuaweiSleepDay.aggregateForDate(segments, tzPlus8, java.time.LocalDate.parse("2026-11-20"))
        assertNotNull(hit)
        assertEquals("2026-11-20", hit!!.localDate.toString())

        val miss = HuaweiSleepDay.aggregateForDate(segments, tzPlus8, java.time.LocalDate.parse("2026-11-25"))
        assertNull(miss)
    }

    // ------------------------------------------------------------------ ④ 日志格式

    @Test
    fun `日志行格式是纯ASCII可解析`() {
        val stateBytes = stateRecord(utc2310Local, utc2310Local + 28500)
        val state = HuaweiSleepState.parseSleepState(stateBytes)
        val data = HuaweiSleepData.parseSleepData(accRecord(utc2310Local, 0x0001) + ppgRecord(utc2310Local, byteArrayOf(9, 9)))

        val parseLine = HuaweiSleepLog.parseSummaryLine(
            stateBytes = stateBytes.size,
            state = state,
            dataBytes = 20,
            data = data,
        )
        assertEquals("parse state=16 seg=1 丢弃=0 | data acc=1 ppg=1 未知type=0", parseLine)

        val day = HuaweiSleepDay.aggregateByLocalDate(state.segments, tzPlus8).single()
        val dayLine = HuaweiSleepLog.daySummaryLine(day)
        assertEquals("day=2026-11-19 入睡=23:10 醒来=07:05 总时长=7h55m 分段=1", dayLine)

        // ⚠⚠ **不许出现中文标点**（grep / 切分都靠这个）
        listOf(parseLine, dayLine).forEach { line ->
            assertFalse(line.contains("："))
            assertFalse(line.contains("，"))
            assertFalse(line.contains("（"))
            assertFalse(line.contains("）"))
        }
    }

    @Test
    fun `时长格式不足一小时只写分钟`() {
        assertEquals("45m", HuaweiSleepLog.formatDuration(45 * 60))
        assertEquals("0m", HuaweiSleepLog.formatDuration(0))
        assertEquals("8h0m", HuaweiSleepLog.formatDuration(8 * 3600))
        assertEquals("7h55m", HuaweiSleepLog.formatDuration(28500))
    }

    @Test
    fun `取证补充行给出时间跨度与加速度长度分布`() {
        val stateBytes = stateRecord(utc2310Local, utc2310Local + 28500)
        val state = HuaweiSleepState.parseSleepState(stateBytes)
        val data = HuaweiSleepData.parseSleepData(
            accRecord(utc2310Local, 1) +
                accRecord(utc2310Local + 60, 2) +
                ppgRecord(utc2310Local, byteArrayOf(1, 2, 3, 4, 5)),
        )

        // ⚠ 真机自证用（报告 §8.2 / §8.3 判据）：首尾 epoch 秒一眼可核
        assertEquals(
            "state 时间=$utc2310Local..${utc2310Local + 28500}",
            HuaweiSleepLog.stateRangeNote(state),
        )
        val detail = HuaweiSleepLog.accPpgDetailLine(data)
        assertNotNull(detail)
        // ⚠ ACC 的 len 分布（真机要核「是否恒为 6」）
        assertTrue(detail!!.contains("acc len 分布=6x2"))
        assertTrue(detail.contains("ppg count 范围=5..5 数量=1"))

        // ⚠ 没有数据 ⇒ 不打这行
        assertNull(HuaweiSleepLog.stateRangeNote(null))
        assertNull(HuaweiSleepLog.accPpgDetailLine(null))
        assertNull(
            HuaweiSleepLog.accPpgDetailLine(HuaweiSleepData.parseSleepData(ByteArray(0))),
        )
    }
}
