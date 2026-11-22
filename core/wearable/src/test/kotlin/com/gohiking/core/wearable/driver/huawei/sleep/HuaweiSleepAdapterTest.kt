package com.gohiking.core.wearable.driver.huawei.sleep

import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.domain.SLEEP_FUSED_SOURCE_ID
import com.gohiking.core.wearable.domain.SleepStageCoverage
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepCoordinator
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepRequest
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **华为表睡眠 → 统一睡眠结构**的单元测试（**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐⚠ 为什么这组测试**走协调器**（而不是直接调某个映射函数）
 *
 * - 【2026-11-20】`HuaweiSleepAdapter.toSleepNight` / `toSleepNights`（**把日级汇总映射成 `SleepNight`**）
 *   **已无任何生产调用方** ⇒ ⇒ 已删除（孤儿代码）；
 * - ⇒ ⇒ 「表侧分段 → 统一结构」这条**唯一的生产路**是 [HuaweiSleepCoordinator]（`sleepflow/`）：
 *   字节 ⇒ 解析 ⇒ `SleepNights.groupByConnectedComponent`（⚠ **分夜按时间连通分量**）⇒ ⇒ `SleepNight`；
 * - ⇒ ⇒ 这组测试**走协调器**（= **生产路径**）⇒ ⇒ 钉住的不变量与真机落库看到的一致
 *   （⚠ 也与离线标定台看到的一致 ⇒ 同一套解析、同一套分夜）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **表侧的阶段恒为 null** | 偷偷补一个「浅睡」⇒ **失败**（红线：不编数据） |
 * | 2 | 映射后入睡 / 醒来 / 总时长**与分段逐字一致** | 改成自己算 ⇒ 失败 |
 * | 3 | **自证日志逐字不变** | 改格式 ⇒ **失败**（真机要靠它） |
 * | 4 | **来源 wire 串口径与仲裁层一致** | 拼错 ⇒ 失败 |
 * | 5 | **融合源 wire 串与仲裁层一致** | 拼错 ⇒ 失败 |
 * | 6 | **夹具本身是两条完整的 16 字节记录** | 少一个字节 ⇒ **失败**（⚠ 会静默丢掉第二段） |
 * | 7 | ⚠ **两段相接 ⇒ 一夜两段**（分夜按连通分量） | 中间留空档 ⇒ 夜数变 ⇒ 失败 |
 */
class HuaweiSleepAdapterTest {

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
     * 一条 `sleep_state.bin` 的记录（**定长 16 字节**）。
     *
     * ⚠⚠ **必须正好 16 字节** —— 布局（见 `HuaweiSleepState` 的类注释）：
     * `+0 start(4)` + `+4 end(4)` + `+8 fieldA(2)` + `+10 fieldB(1)` + `+11..15 保留(5)`。
     * ⇒ ⇒ 少一个字节 ⇒ 解析器会把**尾部不足 16 字节**的残字节**丢弃并计数**
     * ⇒ ⇒ **第二条记录整个消失**（⚠ 就是这么丢过一段的 ⇒ 夹具写错 ⇒ 不是实现错）。
     */
    private fun stateRecord(start: Long, end: Long): ByteArray = u32le(start) + u32le(end) +
        u16le(0) + byteArrayOf(0, 0, 0, 0, 0, 0)

    /** 2026-11-19T00:00:00Z。 */
    private val utcMidnight1119: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 设备 id。 */
    private val deviceId: String = "c71dcbfe-e54c-33c6-81ea-e9c97b966fd4"

    /**
     * 夹具用的**合成字节**（⚠ **两段相接** ⇒ ⇒ 同一个连通分量 ⇒ **一夜两段**）。
     *
     * ## ⚠⚠ 为什么两段必须**相接**（中间不留空档）
     *
     * - 分夜口径是**按「时间连通分量」**（生产侧）⇒ ⇒ 两段之间**有空档 ⇒ 会被切成两夜**
     *   ⇒ ⇒ 「一夜两段」的断言就站不住（⚠ 旧口径按本地日期分组 ⇒ 才会并成一夜）；
     * - ⇒ ⇒ 这里让第二段**紧接**第一段（23:40 接上）⇒ ⇒ 仍是**一夜两段**。
     */
    private fun stateBytes(): ByteArray =
        stateRecord(utc2310Local, utc2310Local + 1_800) +
            stateRecord(utc2310Local + 1_800, utc2310Local + 5_400)

    /** 走**生产路径**（协调器：字节 ⇒ 几夜；⚠ 与真机、离线标定台同一条路）。 */
    private fun coordinate(tzOffsetMinutes: Int = tzPlus8) = HuaweiSleepCoordinator.coordinate(
        HuaweiSleepRequest(
            stateBytes = stateBytes(),
            dataBytes = null,
            tzOffsetMinutes = tzOffsetMinutes,
            deviceId = deviceId,
            sourceName = "GT 3 Pro",
        ),
    )

    // ------------------------------------------------------------------ ① 阶段恒为 null

    @Test
    fun `夹具本身是两条完整的十六字节记录`() {
        // ⚠⚠ **夹具自证**：合成字节必须正好是**两条 16 字节记录**
        //   ⇒ ⇒ 少了字节 ⇒ 解析器把尾部当残字节**丢弃** ⇒ **第二段整条消失**
        //   ⇒ ⇒ 这条测试守住夹具 ⇒ 免得「第二段又丢了」时又要去猜是谁的锅。
        val state = HuaweiSleepState.parseSleepState(stateBytes())

        assertEquals(2, state.recordCount)
        assertEquals(0, state.trailingBytesDiscarded)
        assertEquals(0, state.invalidRecordCount)
        assertEquals(2, state.segments.size)
        // ⚠ 两段都是**合法**的（`end > start`）⇒ 不该被「非法记录」规则吃掉
        assertEquals(utc2310Local, state.segments[0].startEpochSeconds)
        assertEquals(utc2310Local + 5_400, state.segments[1].endEpochSeconds)
    }

    @Test
    fun `表侧映射后阶段是睡眠中没有深浅`() {
        val night = coordinate().nights.single()

        assertTrue(night.segments.isNotEmpty())
        // ⚠⚠ **红线**：表侧拿不到**深浅**（闭源 `libCPC.so`）⇒ **只产「睡眠中」**
        //   ⇒ ⇒ **绝不产深睡 / 浅睡 / 快速眼动 / 清醒**（⚠ 那才是断言深浅 = 编数据）
        //   ⇒ ⇒ 但「在睡」是【实证】的（厂商给的睡眠区间）⇒ 如实表达（审查修复：D-148）
        assertTrue(night.segments.all { it.stage == SleepStage.ASLEEP })
        assertEquals(SleepStageCoverage.FULL, night.stageCoverage)
    }

    // ------------------------------------------------------------------ ② 数值逐字一致

    @Test
    fun `表侧映射后入睡醒来与总时长与分段一致`() {
        val state = HuaweiSleepState.parseSleepState(stateBytes())
        val night = coordinate().nights.single()

        // ⚠ **归属日 = 分量首段起点**的本地日期（⚠ 按「开始时刻」归属 ⇒ 11-19）
        assertEquals(LocalDate.of(2026, 11, 19), night.localDate)
        // ⚠ 审查整改：所有者裁定 §2-4（表侧睡眠落库 = **分钟网格级**）⇒
        //   **相邻且同阶段的分钟会被合并**（`mergeAdjacent`）⇒ 连续睡眠现在是**一段**
        //   （改造前按表侧上报的区间分两段）。
        assertEquals(1, night.segments.size)
        // ⚠ 入睡 = 分量首段起点；醒来 = 分量末段终点（**同一口径**）
        assertEquals(state.segments.first().startEpochSeconds * 1000L, night.fallAsleepAtMs)
        assertEquals(state.segments.last().endEpochSeconds * 1000L, night.wakeUpAtMs)
        // ⚠ 总时长 = **各段时长之和**（⚠ 不是首尾跨度 ⇒ 中间空档不计时）
        assertEquals(state.segments.sumOf { it.durationSeconds } * 1000L, night.totalSleepMs)
        assertNotNull(night.fallAsleepAtMs)
        assertNotNull(night.wakeUpAtMs)
    }

    @Test
    fun `表侧映射后来源挂在夜这一层`() {
        val night = coordinate().nights.single()

        assertEquals(HuaweiSleepAdapter.sourceIdOf(deviceId), night.sourceId)
        assertEquals("GT 3 Pro", night.sourceName)
        // ⚠ **来源不在段上**（一段只管「区间 + 阶段」）
        // ⚠ 审查整改：所有者裁定 §2-4（表侧睡眠落库 = **分钟网格级**）⇒
        //   **相邻且同阶段的分钟会被合并**（`mergeAdjacent`）⇒ 连续睡眠现在是**一段**
        //   （改造前按表侧上报的区间分两段）。
        assertEquals(1, night.segments.size)
    }

    // ------------------------------------------------------------------ ③ 日志格式不变

    @Test
    fun `适配到统一结构后自证日志逐字不变`() {
        val night = coordinate().nights.single()

        // ⚠⚠ **日志格式一个字都不许变**（2026-11-21 真机要靠它核对）
        //   ⇒ 断言的是**生产路径**打出来的那一行（⚠ 两段相接 ⇒ 一夜两段 ⇒ 总时长 = 1800 + 3600）。
        val line = HuaweiSleepLog.daySummaryLine(night, tzPlus8)
        // ⚠ 审查整改：所有者裁定 §2-4（表侧睡眠落库 = **分钟网格级**）⇒
        //   **相邻且同阶段的分钟会被合并**（`mergeAdjacent`）⇒ 连续睡眠是**一段**（原来两段）。
        assertEquals("day=2026-11-19 入睡=23:10 醒来=00:40 总时长=1h30m 分段=1", line)
        // ⚠ **不许出现中文标点**（grep / 切分都靠这个）
        assertFalse(line.contains("："))
        assertFalse(line.contains("，"))
        assertFalse(line.contains("（"))
        assertFalse(line.contains("）"))
    }

    @Test
    fun `统一结构日志换时区偏移后时刻随之变化`() {
        val plus8 = HuaweiSleepLog.daySummaryLine(coordinate(tzPlus8).nights.single(), tzPlus8)
        val utc = HuaweiSleepLog.daySummaryLine(coordinate(0).nights.single(), 0)

        assertTrue(plus8.contains("入睡=23:10"))
        assertTrue(utc.contains("入睡=15:10"))
    }

    // ------------------------------------------------------------------ ④ 来源 wire 串

    @Test
    fun `来源wire串与仲裁层口径一致`() {
        val sourceId = HuaweiSleepAdapter.sourceIdOf(deviceId)

        assertEquals("WEARABLE|huawei-watch|$deviceId|sleep", sourceId)
        // ⚠ 能被仲裁层的 `fromWire` 原样解回来 ⇒ **同一份口径**
        val parsed = DataSourceId.fromWire(sourceId)
        assertNotNull(parsed)
        assertEquals(SourceKind.WEARABLE, requireNotNull(parsed).kind)
        assertEquals("huawei-watch", parsed.vendorId)
        assertEquals(deviceId, parsed.deviceId)
        assertEquals("sleep", parsed.channel)
    }

    @Test
    fun `融合源wire串与仲裁层口径一致`() {
        // ⚠ `domain` 不反向依赖 `arbitration` ⇒ 在**测试里**对拍 ⇒ 不会漂成两份写法
        assertEquals(
            DataSourceId(SourceKind.FUSED, "fused", null, "sleep-stage-priority").wire,
            SLEEP_FUSED_SOURCE_ID,
        )
        assertEquals("FUSED|fused||sleep-stage-priority", SLEEP_FUSED_SOURCE_ID)
    }

    @Test
    fun `没有设备id时来源wire串的设备段留空`() {
        val sourceId = HuaweiSleepAdapter.sourceIdOf(null)

        assertEquals("WEARABLE|huawei-watch||sleep", sourceId)
        assertNull(DataSourceId.fromWire(sourceId)?.deviceId)
    }
}
