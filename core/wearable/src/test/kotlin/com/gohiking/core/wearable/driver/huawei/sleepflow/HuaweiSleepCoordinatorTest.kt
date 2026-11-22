package com.gohiking.core.wearable.driver.huawei.sleepflow

import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **协调器**（`sleep_state.bin` / `sleep_data.bin` 字节 ⇒ 几夜）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **空字节 ⇒ 不出夜**（也不抛异常） | 编一个空夜 ⇒ 健康页显示「无数据」变「有 0 分钟」 |
 * | 2 | **只有 state ⇒ 也出夜**（诊断表要 data ⇒ 没有） | 把诊断表硬依赖到 state ⇒ 真机少一个文件就崩 |
 * | 3 | **只有 data ⇒ 不出夜**（没有区间就没有「一夜」） | 编一夜出来 ⇒ **伪数据** |
 * | 4 | **多归属日 ⇒ 多夜**（按日期升序） | 只取第一夜 ⇒ 用户的睡眠历史少一大截 |
 * | 5 | ⚠ **时区偏移是注入的**（换偏移 ⇒ 归属日变） | 写死系统时区 ⇒ 单测在别的时区机器上红 |
 * | 6 | ⚠ **阶段恒为 null**（未标定 ⇒ 不许有阶段） | 塞默认阈值 ⇒ **编数据**（PRD 红线） |
 * | 7 | **来源 wire 串** = `WEARABLE\|huawei-watch\|<id>\|sleep` | 写成别的 ⇒ 界面来源对不上 |
 * | 8 | **诊断表**（state + data 都有 ⇒ 出表） | 不出表 ⇒ 明天标定台没东西看 |
 * | 9 | ⚠⭐ **分夜按「时间连通分量」**（相接 ⇒ 一夜 / 有缺口 ⇒ 两夜） | 改回按本地日期 ⇒ 一夜中间醒一次被劈成两半 |
 * | 10 | ⚠⭐ **归属日 = 分量首段起点**的本地日期（既有口径不变） | 改成按结束时刻 ⇒ 跨午夜那一夜的日期翻一天 |
 * | 11 | ⚠⭐ **跨本地午夜的两段相接 ⇒ 只有一夜**（本次改动的**钉子**） | 按日期分组 ⇒ 同一夜被切成两夜（库里一行 ≠ 物理夜） |
 * | 12 | ⚠⭐ **白天补觉与夜间觉 ⇒ 两夜**（哪怕归属日相同） | 按日期分组 ⇒ 补觉与夜觉被并成一夜（时长虚高） |
 *
 * ## ⚠ 夹具全是**合成字节**（不许拿真机文件当夹具）
 *
 * - 真机文件**还没取到**（今天）⇒ ⇒ 夹具必须自己合成；
 * - ⇒ ⇒ 合成字节**必须过格式校验**（`sleep_state.bin` = **16 字节定长记录**）。
 */
class HuaweiSleepCoordinatorTest {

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
     * 一条 `sleep_state.bin` 记录（**16 字节定长**）。
     *
     * ```
     * [start:u32][end:u32][fieldA:u16][fieldB:u8][5 字节未用]
     * ```
     */
    private fun stateRecord(start: Long, end: Long): ByteArray =
        u32le(start) + u32le(end) + u16le(0) + byteArrayOf(0, 0, 0, 0, 0, 0)

    /** 一条 ACC 记录（`[0x01][len:u8][time:u32][status:u16]`）。 */
    private fun accRecord(time: Long, status: Int): ByteArray =
        byteArrayOf(0x01, 6) + u32le(time) + u16le(status)

    /** 一条 PPG 记录（`[0x02][len:u16][time:u32][count:u8][波形]`）。 */
    private fun ppgRecord(time: Long, wave: ByteArray): ByteArray =
        byteArrayOf(0x02) + u16le(5 + wave.size) + u32le(time) +
            byteArrayOf(wave.size.toByte()) + wave

    // ------------------------------------------------------------------ 时间常量（UTC）

    /** 2026-11-19T00:00:00Z。 */
    private val utcMidnight1119: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 **2026-11-19 23:10**）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    /** 2026-11-19T16:30:00Z（= 本地 UTC+8 的 **2026-11-20 00:30** ⇒ 跨本地午夜）。 */
    private val utc1630Local: Long = utcMidnight1119 + 16 * 3600 + 30 * 60

    /** 2026-11-19T17:00:00Z（= 本地 UTC+8 的 **2026-11-20 01:00** ⇒ 与上一段之间**空 30 分钟**）。 */
    private val utc0100Local: Long = utc1630Local + 30 * 60

    /** 2026-11-19T23:05:00Z（= 本地 UTC+8 的 **2026-11-20 07:05**）。 */
    private val utc0705Local: Long = utcMidnight1119 + 23 * 3600 + 5 * 60

    /** 2026-11-19T05:00:00Z（= 本地 UTC+8 的 **2026-11-19 13:00** ⇒ 白天补觉）。 */
    private val utc1300Local: Long = utcMidnight1119 + 5 * 3600

    /** 2026-11-19T15:00:00Z（= 本地 UTC+8 的 **2026-11-19 23:00** ⇒ 夜间觉）。 */
    private val utc2300Local: Long = utcMidnight1119 + 15 * 3600

    /** 2026-11-19T13:00:00Z（= 本地 UTC+8 的 **2026-11-19 21:00** ⇒ 同一天的两段）。 */
    private val utc2100Local: Long = utcMidnight1119 + 13 * 3600

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 设备稳定 id。 */
    private val deviceId: String = "watch-device-1"

    /** 协调一次（**参数化** ⇒ 少写重复代码）。 */
    private fun coordinate(
        stateBytes: ByteArray?,
        dataBytes: ByteArray? = null,
        tzOffsetMinutes: Int = tzPlus8,
    ) = HuaweiSleepCoordinator.coordinate(
        HuaweiSleepRequest(
            stateBytes = stateBytes,
            dataBytes = dataBytes,
            tzOffsetMinutes = tzOffsetMinutes,
            deviceId = deviceId,
            sourceName = "HUAWEI WATCH GT 3 Pro",
        ),
    )

    // ------------------------------------------------------------------ ① 空 / 缺文件

    /**
     * ⚠ **空字节 ⇒ 不出夜**（也不抛异常）。
     *
     * ⚠ 绝不许编一个「0 分钟的夜」⇒ 健康页会显示「睡了 0 分钟」（= 伪数据）。
     */
    @Test
    fun `空字节不出夜也不抛异常`() {
        val outcome = coordinate(stateBytes = ByteArray(0))

        assertTrue("空文件 ⇒ 不该有夜", outcome.nights.isEmpty())
        assertNotNull(outcome.state)
        assertTrue(requireNotNull(outcome.state).isEmpty)
        assertNull(outcome.data)
        assertNull(outcome.diagnostics)
    }

    /**
     * ⚠ **两个文件都没有 ⇒ 不出夜**（不抛异常）。
     */
    @Test
    fun `两个文件都没有时不抛异常也不出夜`() {
        val outcome = coordinate(stateBytes = null, dataBytes = null)

        assertTrue(outcome.nights.isEmpty())
        assertNull(outcome.state)
        assertNull(outcome.data)
        assertNull(outcome.diagnostics)
    }

    /**
     * ⚠ **只有 state ⇒ 也出夜**（但**出不了诊断表**：表要 `sleep_data.bin`）。
     */
    @Test
    fun `只有state也出夜但没有诊断表`() {
        val outcome = coordinate(stateBytes = stateRecord(utc2310Local, utc2310Local + 1800))

        assertEquals(1, outcome.nights.size)
        assertEquals(1, outcome.nights[0].segments.size)
        assertNull("缺 sleep_data.bin ⇒ 出不了诊断表", outcome.diagnostics)
    }

    /**
     * ⚠ **只有 data ⇒ 不出夜**（没有在睡区间就没有「一夜」）。
     */
    @Test
    fun `只有data没有state不出夜`() {
        val outcome = coordinate(stateBytes = null, dataBytes = accRecord(utc2310Local, 0))

        assertTrue("没有区间就没有夜", outcome.nights.isEmpty())
        assertNull(outcome.state)
        assertNotNull(outcome.data)
        assertNull(outcome.diagnostics)
    }

    /**
     * ⚠ **垃圾字节 ⇒ 不抛异常、不出夜**（PRD 红线：脏数据不许把连接搞崩）。
     */
    @Test
    fun `垃圾字节不抛异常也不出夜`() {
        val outcome = coordinate(
            stateBytes = ByteArray(37) { 0x7F },
            dataBytes = ByteArray(11) { 0x01 },
        )

        assertTrue(outcome.nights.isEmpty())
    }

    // ------------------------------------------------------------------ ② 夜与分段

    /**
     * ⚠ **两个文件都有 ⇒ 夜数与分段数正确**（分段 = 在睡区间的条数）。
     *
     * ⚠⚠ 夹具的**两段必须相接**（⚠ **新口径**：分夜按「**时间连通分量**」）
     * ⇒ ⇒ 两段之间**不能有空档** ⇒ ⇒ 相接 ⇒ **同一个分量 = 一夜**（两段都在这一夜里）
     * ⇒ ⇒ 这里第二段从 `+1800` 秒**接上**（本地 **23:40**）⇒ ⇒ 一夜两段。
     *
     * ⚠ **注意**：第二段**跨过本地午夜**（23:40 → 00:10）⇒ ⇒ 归属仍按「**开始时刻**」
     * ⇒ ⇒ 归属日 = **11-19**（⚠ 跨午夜**不会**把这一夜劈成两夜）。
     */
    @Test
    fun `两个都有时夜数与分段数正确`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc2310Local + 1800) +
                stateRecord(utc2310Local + 1800, utc2310Local + 3600),
            dataBytes = accRecord(utc2310Local, 0),
        )

        assertEquals(1, outcome.nights.size)
        val night = outcome.nights[0]
        // ⚠ 审查整改：所有者裁定 §2-4（表侧睡眠落库 = **分钟网格级**）⇒
        //   **相邻且同阶段的分钟会被合并**（`mergeAdjacent`）⇒ 连续睡眠现在是**一段**
        //   （改造前按表侧上报的区间分两段）。
        assertEquals(1, night.segments.size)
        assertEquals(utc2310Local * 1000L, night.fallAsleepAtMs)
        assertEquals((utc2310Local + 3600) * 1000L, night.wakeUpAtMs)
        assertEquals(3600L * 1000L, night.totalSleepMs)
    }

    /**
     * ⚠⭐ **多个归属日 ⇒ 多夜**（按归属日**升序**）。
     *
     * ⚠ 这是「一个文件里有好几天的睡眠」的常态 ⇒ 只取一夜 ⇒ 用户的睡眠历史会少一大截。
     */
    @Test
    fun `多个归属日产出多夜且按日期升序`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc2310Local + 1800) +
                stateRecord(utc2310Local + 24 * 3600, utc2310Local + 24 * 3600 + 1800),
        )

        assertEquals(2, outcome.nights.size)
        assertEquals(
            listOf(LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 20)),
            outcome.nights.map { it.localDate },
        )
    }

    // ------------------------------------------------------------------ ③ 时区偏移

    /**
     * ⚠⭐ **时区偏移是注入的**（换偏移 ⇒ 归属日随之变化）。
     *
     * ⚠ 这条钉死「**不是写死的系统时区**」：
     * 同一批字节 ⇒ `+480` 归 **11-20**、`0` 归 **11-19** ⇒ 偏移真的参与了归属。
     */
    @Test
    fun `时区偏移注入改变归属日`() {
        val bytes = stateRecord(utc1630Local, utc1630Local + 1800)

        val plus8 = coordinate(stateBytes = bytes, tzOffsetMinutes = tzPlus8).nights.single()
        val utc = coordinate(stateBytes = bytes, tzOffsetMinutes = 0).nights.single()

        assertEquals(LocalDate.of(2026, 11, 20), plus8.localDate)
        assertEquals(LocalDate.of(2026, 11, 19), utc.localDate)
    }

    /**
     * ⚠ **归属按「开始时刻」**（跨本地午夜的那一段算在它开始的那一天）。
     */
    @Test
    fun `跨本地午夜按开始时刻归属`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc1630Local, utc1630Local + 8 * 3600),
        )

        val night = outcome.nights.single()
        assertEquals(LocalDate.of(2026, 11, 20), night.localDate)
        assertEquals(8 * 3600L * 1000L, night.totalSleepMs)
    }

    // ------------------------------------------------------------------ ④ 阶段（红线）

    /**
     * ⚠⚠ **未标定 ⇒ 阶段 = 「睡眠中（深浅未分）」**（审查修复：**D-148**）。
     *
     * ⚠ **红线未破**：表侧**产不出深睡 / 浅睡 / 快速眼动 / 清醒**
     *   ⇒ ⇒ 「在睡」是【实证】的（厂商给的睡眠区间）⇒ ⇒ 如实表达，**不编深浅**。
     */
    @Test
    fun `未标定时阶段是睡眠中且覆盖度是FULL`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc2310Local + 1800),
            dataBytes = accRecord(utc2310Local, 0),
        )

        val night = outcome.nights.single()
        assertTrue("只许有「睡眠中」", night.segments.all { it.stage == SleepStage.ASLEEP })
        assertEquals(SleepStageCoverage.FULL, night.stageCoverage)
    }

    // ------------------------------------------------------------------ ⑤ 来源

    /**
     * ⚠ **来源 wire 串** = `KIND|vendorId|deviceId|channel`。
     */
    @Test
    fun `来源wire串是手表睡眠`() {
        val outcome = coordinate(stateBytes = stateRecord(utc2310Local, utc2310Local + 1800))

        assertEquals("WEARABLE|huawei-watch|$deviceId|sleep", outcome.sourceId)
        assertEquals("WEARABLE|huawei-watch|$deviceId|sleep", outcome.nights.single().sourceId)
        assertEquals("HUAWEI WATCH GT 3 Pro", outcome.nights.single().sourceName)
    }

    // ------------------------------------------------------------------ ⑥ 诊断表

    /**
     * ⚠⭐ **诊断表**（state + data 都有 ⇒ 出表；未标定 ⇒ `score` 列没有数）。
     */
    @Test
    fun `诊断表在state和data都有时产出`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc2310Local + 1800),
            dataBytes = accRecord(utc2310Local, 0),
        )

        val report = outcome.diagnostics
        assertNotNull("有 state + data ⇒ 必须出表", report)
        assertEquals(tzPlus8, requireNotNull(report).tzOffsetMinutes)
        assertFalse("未标定 ⇒ calibrated = false", report.calibrated)
        assertEquals(30, report.minuteCount)
        assertEquals(30, report.rows.size)
        assertTrue(report.text.contains("# sleep diagnostics"))
        assertTrue(report.text.contains("# columns:"))
        // ⚠ 未标定 ⇒ `score` 要么是 null（区间内），要么是 0（区间外）⇒ **不许有真实分数**
        assertTrue(report.rows.all { it.score == null || it.score == 0 })
    }

    /**
     * ⚠ **诊断表的行按分钟起点升序**（⇒ 读表的人一眼能看出时间顺序）。
     */
    @Test
    fun `诊断表按分钟升序`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc2310Local + 1800),
            dataBytes = accRecord(utc2310Local, 0),
        )

        val starts = requireNotNull(outcome.diagnostics).rows.map { it.startMs }
        assertEquals(starts.sorted(), starts)
    }

    /**
     * ⚠ **PPG 记录也能解析**（⇒ 诊断表不因「只有 ACC」而缺列）。
     */
    @Test
    fun `ppg记录被解析且不影响夜`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc2310Local + 1800),
            dataBytes = accRecord(utc2310Local, 0) + ppgRecord(utc2310Local, ByteArray(20)),
        )

        assertEquals(1, requireNotNull(outcome.data).ppgRecords.size)
        assertEquals(1, outcome.nights.size)
        assertNotNull(outcome.diagnostics)
    }

    // ------------------------------------------------------------------ ⑦ 分夜口径（连通分量）

    /**
     * ⚠⭐ **P1 · 跨本地午夜的两段之间有缺口 ⇒ 两夜**。
     *
     * - 输入：**23:10–00:30**（跨午夜）+ **01:00–07:05**（⚠ 中间**空 30 分钟**）；
     * - 期望：**2 夜**（⚠ 缺口 ⇒ **两个连通分量** ⇒ ⇒ 不能并成一夜）。
     *
     * ⚠ 这一条**与旧口径（按本地日期）结果相同**（两段的开始时刻分属两天）
     * ⇒ ⇒ 真正区分新旧口径的是下面 **P2 / P3**。
     */
    @Test
    fun `跨本地午夜且两段之间有缺口时是两夜`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc1630Local) +
                stateRecord(utc0100Local, utc0705Local),
        )

        assertEquals("中间有空档 ⇒ 两个连通分量 ⇒ 两夜", 2, outcome.nights.size)
        // ⚠ 第一夜 = 23:10 → 00:30（归属 = **开始那天** 11-19）
        assertEquals(LocalDate.of(2026, 11, 19), outcome.nights[0].localDate)
        assertEquals(1, outcome.nights[0].segments.size)
        assertEquals(utc2310Local * 1000L, outcome.nights[0].fallAsleepAtMs)
        assertEquals(utc1630Local * 1000L, outcome.nights[0].wakeUpAtMs)
        // ⚠ 第二夜 = 01:00 → 07:05（归属 = 开始那天 11-20）
        assertEquals(LocalDate.of(2026, 11, 20), outcome.nights[1].localDate)
        assertEquals(1, outcome.nights[1].segments.size)
        assertEquals(utc0100Local * 1000L, outcome.nights[1].fallAsleepAtMs)
        assertEquals(utc0705Local * 1000L, outcome.nights[1].wakeUpAtMs)
    }

    /**
     * ⚠⭐⭐ **P2 · 跨本地午夜的两段相接 ⇒ 只有一夜**（本次改动的**钉子**）。
     *
     * - 输入：**23:10–00:30** + **00:30–07:05**（⚠ **相接** ⇒ 同一个连通分量）；
     * - 期望：**1 夜**、**2 段**；
     * - ⚠⚠ **旧口径（按本地日期）会把它切成两夜** ⇒ ⇒ 这条就是「库里一行 = 一个物理夜」的钉子。
     */
    @Test
    fun `跨本地午夜且两段相接时只有一夜`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc1630Local) +
                stateRecord(utc1630Local, utc0705Local),
        )

        assertEquals("相接 ⇒ 同一个连通分量 ⇒ 只有一夜", 1, outcome.nights.size)
        val night = outcome.nights.single()
        // ⚠ 审查整改：所有者裁定 §2-4（表侧睡眠落库 = **分钟网格级**）⇒
        //   **相邻且同阶段的分钟会被合并**（`mergeAdjacent`）⇒ 连续睡眠现在是**一段**
        //   （改造前按表侧上报的区间分两段）。
        assertEquals(1, night.segments.size)
        // ⚠ 归属 = **分量首段起点**的本地日期（23:10 ⇒ 11-19；⚠ 结束在 07:05 ⇒ 仍算 11-19）
        assertEquals(LocalDate.of(2026, 11, 19), night.localDate)
        assertEquals(utc2310Local * 1000L, night.fallAsleepAtMs)
        assertEquals(utc0705Local * 1000L, night.wakeUpAtMs)
        // ⚠ 总时长 = 各段之和（80 分钟 + 395 分钟 = 475 分钟；⚠ 不是首尾跨度）
        assertEquals(475L * 60_000L, night.totalSleepMs)
    }

    /**
     * ⚠⭐ **P3 · 白天补觉与夜间觉之间有大缺口 ⇒ 两夜**。
     *
     * - 输入：**13:00–14:00**（白天补觉）+ **23:00–07:00**（夜间觉）；
     * - 期望：**2 夜**（⚠ 各算一夜）；
     * - ⚠⚠ **旧口径（按本地日期）会把它们并成一夜**（两段的开始时刻同属 11-19）
     *   ⇒ ⇒ 这条钉死「**归属日相同 ≠ 同一夜**」。
     */
    @Test
    fun `白天补觉与夜间觉之间有大缺口时是两夜`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc1300Local, utc1300Local + 3600) +
                stateRecord(utc2300Local, utc2300Local + 8 * 3600),
        )

        assertEquals("中间有空档 ⇒ 不是同一个分量 ⇒ 两夜", 2, outcome.nights.size)
        // ⚠ 两段的开始都在 11-19 ⇒ ⇒ 归属日**相同**（⚠ 归属日相同**不代表**同一夜）
        assertEquals(
            listOf(LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 19)),
            outcome.nights.map { it.localDate },
        )
        assertEquals(1, outcome.nights[0].segments.size)
        assertEquals(1, outcome.nights[1].segments.size)
        assertEquals(3600L * 1000L, outcome.nights[0].totalSleepMs)
        assertEquals(8L * 3600L * 1000L, outcome.nights[1].totalSleepMs)
    }

    /**
     * ⚠ **P4 · 同一夜两段同一天且相接 ⇒ 一夜、两段**（回归护栏）。
     *
     * - 输入：**21:00–22:00** + **22:00–23:00**（同一天、相接）；
     * - 期望：**1 夜**、**2 段**（⚠ 与旧口径**一致** ⇒ ⇒ 这条是「别把事做过头」的护栏）。
     */
    @Test
    fun `同一天两段相接时只有一夜两段`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2100Local, utc2100Local + 3600) +
                stateRecord(utc2100Local + 3600, utc2100Local + 7200),
        )

        assertEquals(1, outcome.nights.size)
        val night = outcome.nights.single()
        // ⚠ 审查整改：所有者裁定 §2-4（表侧睡眠落库 = **分钟网格级**）⇒
        //   **相邻且同阶段的分钟会被合并**（`mergeAdjacent`）⇒ 连续睡眠现在是**一段**
        //   （改造前按表侧上报的区间分两段）。
        assertEquals(1, night.segments.size)
        assertEquals(LocalDate.of(2026, 11, 19), night.localDate)
        assertEquals(2L * 3600L * 1000L, night.totalSleepMs)
    }

    /**
     * ⚠⭐ **P5 · 归属日 = 分量首段起点的本地日期**（既有口径**不变**：按「开始时刻」）。
     *
     * - 输入：23:10 → 07:05（⚠ **跨过本地午夜**）；
     * - 期望：归属日 = **11-19**（⚠ **不是**结束那天的 11-20）。
     */
    @Test
    fun `归属日取分量首段起点的本地日期`() {
        val outcome = coordinate(
            stateBytes = stateRecord(utc2310Local, utc0705Local),
        )

        val night = outcome.nights.single()
        // ⚠⚠ **反向验证点**：把归属改成「按结束时刻」⇒ 这里会变成 11-20 ⇒ **本用例必红**
        assertEquals(LocalDate.of(2026, 11, 19), night.localDate)
    }
}
