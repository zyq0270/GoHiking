package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **通用测量载荷解析**（[LuckRingMeasurements.kt] 里的解析函数）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **时间戳是小端**：`01 02 03 04` ⇒ `0x04030201` | 改成大端 ⇒ **失败** |
 * | 2 | 测量头：`[0..1]` = 总条目数（u16LE）、`[2]` = 本帧条目数 | 字段错位 ⇒ **失败** |
 * | 3 | 血氧 = 5 字节/条（秒 + **百分比**） | 误当「置信度」或改长度 ⇒ **失败** |
 * | 4 | 血压 = 6 字节/条（秒 + 收缩压 + 舒张压，**无脉搏**） | 加脉搏字段 ⇒ **失败** |
 * | 5 | ⚠ **血压条目首字节 == 0 ⇒ 结束标志**（压力值用 `null`） | 当普通条目 ⇒ **失败**（红线：不编数据） |
 * | 6 | 心率 = 5 字节/条；⚠ **HRV 复用同一布局、没有独立 HRV 数值** | 编一个 HRV 字段 ⇒ **失败** |
 * | 7 | 体温 = 8 字节/条（秒 + **℃×10** + 2 字节保留） | 单位写成 ℃ ⇒ **失败** |
 * | 8 | 电量：`[0]` = 百分比；`[1]` **载荷长度 > 1 才有** | 长度 1 也硬读 `[1]` ⇒ **失败** |
 * | 9 | 设备信息 = 6 / 7 字节；⚠ **没有 MAC、没有 SN** | 长度不对还硬解析 ⇒ **失败** |
 * | 10 | **长度不足 / 字节没对齐 ⇒ 返回 null，不抛、不猜** | 兜底成 0 ⇒ **失败** |
 * | 11 | 头帧 `items` 为 0 ⇒ 按**实际字节数**取条目数 | 返回空列表 ⇒ **失败**（丢数据） |
 */
class LuckRingMeasurementsTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock、不用随机数）

    /** 造字节数组（夹具用）。 */
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /**
     * **血氧帧**：总条目数 2、本帧 2 条。
     *
     * ```
     * [0..1] 02 00        总条目数 = 2（u16LE）
     * [2]    02           本帧条目数 = 2
     * [3..7]  01 02 03 04 62   ← 时间戳 0x04030201（**小端**）+ SpO2 = 98%
     * [8..12] E8 03 00 00 5F   ← 时间戳 1000 + SpO2 = 95%
     * ```
     */
    private val spO2Payload = bytes(
        0x02, 0x00, 0x02,
        0x01, 0x02, 0x03, 0x04, 0x62,
        0xE8, 0x03, 0x00, 0x00, 0x5F,
    )

    /**
     * **血压帧**：总条目数 2、本帧 2 条；第 2 条首字节 = 0 ⇒ **结束哨兵**。
     *
     * ```
     * [3..8]  01 02 03 04 78 50  ← 时间戳 0x04030201 + 120/80 mmHg
     * [9..14] 00 E8 03 00 00 00  ← 首字节 0 ⇒ 结束哨兵（压力值未知 ⇒ null）
     * ```
     */
    private val bloodPressurePayload = bytes(
        0x02, 0x00, 0x02,
        0x01, 0x02, 0x03, 0x04, 0x78, 0x50,
        0x00, 0xE8, 0x03, 0x00, 0x00, 0x00,
    )

    /**
     * **心率帧**：总条目数 2、本帧 2 条。
     *
     * ```
     * [3..7]  01 02 03 04 48  ← 时间戳 0x04030201 + 72 bpm
     * [8..12] E8 03 00 00 41  ← 时间戳 1000 + 65 bpm
     * ```
     */
    private val heartRatePayload = bytes(
        0x02, 0x00, 0x02,
        0x01, 0x02, 0x03, 0x04, 0x48,
        0xE8, 0x03, 0x00, 0x00, 0x41,
    )

    /** **心率帧（本帧条目数 = 0）**：⚠ 原厂心率解析器就忽略 `payload[2]` ⇒ 按字节数取。 */
    private val heartRateZeroItemsPayload = bytes(
        0x02, 0x00, 0x00,
        0x01, 0x02, 0x03, 0x04, 0x48,
        0xE8, 0x03, 0x00, 0x00, 0x41,
    )

    /**
     * **体温帧**：总条目数 1、本帧 1 条。
     *
     * ```
     * [3..10] 01 02 03 04 6D 01 00 00  ← 时间戳 0x04030201 + 365（= 36.5 ℃）+ 2 字节保留
     * ```
     */
    private val temperaturePayload = bytes(
        0x01, 0x00, 0x01,
        0x01, 0x02, 0x03, 0x04, 0x6D, 0x01, 0x00, 0x00,
    )

    /** **设备信息（6 字节形态）**：`[0]=06`（长度指示）、客户号低字节 `0xB1` = 177。 */
    private val deviceInfo6 = bytes(0x06, 0xB1, 0x02, 0x03, 0x04, 0x05)

    /** **设备信息（7 字节形态）**：`[0]=0C`（长度指示 = 12 ⇒ 7 字节）、客户号 `0x0131` = 305。 */
    private val deviceInfo7 = bytes(0x0C, 0x31, 0x02, 0x03, 0x04, 0x05, 0x01)

    // ------------------------------------------------------------------ ① 测量头

    @Test
    fun `测量头解析出总条目数与本帧条目数`() {
        val frame = requireNotNull(parseMeasurementHeader(spO2Payload))

        // ⚠⚠ **反向验证点**：字段错位（大端 / 偏移写错）⇒ **本用例必红**
        assertEquals(2, frame.totalItems)
        assertEquals(2, frame.items)
        assertEquals(10, frame.body.size)
    }

    @Test
    fun `载荷太短测量头解析失败`() {
        assertNull(parseMeasurementHeader(ByteArray(0)))
        assertNull(parseMeasurementHeader(ByteArray(2)))
    }

    // ------------------------------------------------------------------ ② 血氧

    @Test
    fun `血氧条目按小端解析时间戳与百分比`() {
        val frame = requireNotNull(parseMeasurementHeader(spO2Payload))
        val entries = requireNotNull(parseSpO2(frame))

        assertEquals(2, entries.size)
        // ⚠⚠ **反向验证点**：时间戳改成大端 ⇒ 这里会变成 0x01020304 ⇒ **本用例必红**
        assertEquals(0x04030201L, entries[0].timestampSeconds)
        assertEquals(98, entries[0].percent)
        assertEquals(1000L, entries[1].timestampSeconds)
        assertEquals(95, entries[1].percent)
    }

    @Test
    fun `血氧条目数与实际字节对不上时解析失败`() {
        val frame = requireNotNull(parseMeasurementHeader(bytes(0x02, 0x00, 0x03, 0x01, 0x02, 0x03, 0x04, 0x62)))
        // ⚠ 头帧说 3 条、字节只够 1 条 ⇒ 对不上 ⇒ 解析失败（不猜、不丢）
        assertNull(parseSpO2(frame))
    }

    @Test
    fun `血氧字节数与条目长不对齐时解析失败`() {
        val frame = requireNotNull(parseMeasurementHeader(bytes(0x02, 0x00, 0x02, 0x01, 0x02, 0x03, 0x04, 0x62, 0x00)))
        // ⚠ 9 字节不是 5 的整数倍 ⇒ 布局对不上 ⇒ 解析失败
        assertNull(parseSpO2(frame))
    }

    // ------------------------------------------------------------------ ③ 血压

    @Test
    fun `血压条目解析出收缩压与舒张压`() {
        val frame = requireNotNull(parseMeasurementHeader(bloodPressurePayload))
        val entries = requireNotNull(parseBloodPressure(frame))

        assertEquals(2, entries.size)
        assertEquals(0x04030201L, entries[0].timestampSeconds)
        assertEquals(120, entries[0].systolic)
        assertEquals(80, entries[0].diastolic)
        assertEquals(false, entries[0].isEnd)
    }

    @Test
    fun `血压条目首字节为零是结束标志`() {
        val frame = requireNotNull(parseMeasurementHeader(bloodPressurePayload))
        val entries = requireNotNull(parseBloodPressure(frame))
        val sentinel = entries[1]

        // ⚠⚠ **反向验证点**：把它当普通条目（编一个压力值）⇒ **本用例必红**（红线：不编数据）
        assertTrue(sentinel.isEnd)
        assertNull(sentinel.systolic)
        assertNull(sentinel.diastolic)
        // ⚠ 时间戳照样给（低字节为 0 不等于整个时间是 0）
        assertEquals(0x0003E800L, sentinel.timestampSeconds)
    }

    // ------------------------------------------------------------------ ④ 心率（⚠ HRV 复用同一布局）

    @Test
    fun `心率条目按小端解析`() {
        val frame = requireNotNull(parseMeasurementHeader(heartRatePayload))
        val entries = requireNotNull(parseHeartRate(frame))

        assertEquals(2, entries.size)
        // ⚠⚠ **反向验证点**：时间戳改成大端 ⇒ **本用例必红**
        assertEquals(0x04030201L, entries[0].timestampSeconds)
        assertEquals(72, entries[0].bpm)
        assertEquals(1000L, entries[1].timestampSeconds)
        assertEquals(65, entries[1].bpm)
    }

    @Test
    fun `心率本帧条目数为零时按实际字节数取`() {
        val frame = requireNotNull(parseMeasurementHeader(heartRateZeroItemsPayload))
        val entries = requireNotNull(parseHeartRate(frame))

        // ⚠ 原厂心率解析器忽略 payload[2]（K6_HeartStruct.java:28-35）⇒ 不能因为它是 0 就丢掉数据
        assertEquals(2, entries.size)
    }

    // ------------------------------------------------------------------ ⑤ 体温

    @Test
    fun `体温条目按小端解析且单位是摄氏度的十分之一`() {
        val frame = requireNotNull(parseMeasurementHeader(temperaturePayload))
        val entries = requireNotNull(parseTemperature(frame))

        assertEquals(1, entries.size)
        assertEquals(0x04030201L, entries[0].timestampSeconds)
        // ⚠⚠ **反向验证点**：单位写成 ℃（365）⇒ **本用例必红**（协议里是 365 = 36.5 ℃）
        assertEquals(365, entries[0].celsiusTenths)
    }

    // ------------------------------------------------------------------ ⑥ 电量

    @Test
    fun `电量只有百分比时充电状态为空`() {
        val battery = requireNotNull(parseBattery(bytes(0x58)))

        assertEquals(88, battery.percent)
        // ⚠⚠ **反向验证点**：硬读 `[1]` ⇒ 会越界或编一个值 ⇒ **本用例必红**
        assertNull(battery.charging)
    }

    @Test
    fun `电量带充电状态时能解析`() {
        assertEquals(true, requireNotNull(parseBattery(bytes(0x58, 0x01))).charging)
        assertEquals(false, requireNotNull(parseBattery(bytes(0x58, 0x00))).charging)
        // ⚠ 未知状态码 ⇒ null（不猜）
        assertNull(requireNotNull(parseBattery(bytes(0x58, 0x07))).charging)
    }

    @Test
    fun `空电量载荷解析失败`() {
        assertNull(parseBattery(ByteArray(0)))
    }

    // ------------------------------------------------------------------ ⑦ 设备信息

    @Test
    fun `设备信息六字节形态客户号只有低字节`() {
        val info = requireNotNull(parseDeviceInfo(deviceInfo6))

        assertEquals(177, info.customerId)
        assertEquals(2, info.hardwareId)
        assertEquals(3, info.codeId)
        assertEquals(4, info.pictureId)
        assertEquals(5, info.fontId)
        assertEquals("177.2.3.4.5", info.versionString)
        assertEquals(6, info.lengthIndicator)
    }

    @Test
    fun `设备信息七字节形态客户号是高字节左移`() {
        val info = requireNotNull(parseDeviceInfo(deviceInfo7))

        // ⚠ customerId = (b6 << 8) + b1 = 0x0131 = 305
        assertEquals(305, info.customerId)
        assertEquals(12, info.lengthIndicator)
        assertEquals("305.2.3.4.5", info.versionString)
    }

    @Test
    fun `设备信息长度不是六或七字节时解析失败`() {
        // ⚠⚠ **反向验证点**：长度不对还硬解析 ⇒ **本用例必红**
        assertNull(parseDeviceInfo(ByteArray(5)))
        assertNull(parseDeviceInfo(ByteArray(8)))
        assertNull(parseDeviceInfo(ByteArray(0)))
    }
}
