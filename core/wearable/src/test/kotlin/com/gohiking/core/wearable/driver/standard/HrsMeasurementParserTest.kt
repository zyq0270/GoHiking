package com.gohiking.core.wearable.driver.standard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HrsMeasurementParser] —— **标准 HRS 心率测量帧解析**。
 *
 * ## 字节序：**HRS 的所有多字节字段一律小端**（Bluetooth Core Specification）
 *
 * 心率（uint16）、能量消耗（uint16）、RR 间隔（uint16）**全部小端**。
 * Spec 自己的示例帧里 `04 00` 就是 **4**（1/1024 秒单位），**不是 1024**
 * ⇒ 「1.0 秒的 RR」在帧里编码为 `00 04`。
 *
 * （本驱动与最初的任务书向量表曾按「大端读 RR」写过 —— 已按 Spec 订正：
 * 那张表自身自相矛盾（能量 `10 00` = 16 是小端、RR `04 00` = 1024 是大端）。）
 */
class HrsMeasurementParserTest {

    // ---------------------------------------------------------------- 向量 1~7

    @Test
    fun `向量1 心率 uint8 格式`() {
        val measurement = parsed(0x00, 0x48)

        assertEquals(72, measurement.heartRateBpm)
        // 不支持接触检测（bit2 = 0）⇒ 接触位必须忽略
        assertNull(measurement.contactDetected)
        assertNull(measurement.energyExpendedKj)
        assertTrue(measurement.rrIntervalsSeconds.isEmpty())
    }

    @Test
    fun `向量2 心率 uint16 格式 小端`() {
        val measurement = parsed(0x01, 0x30, 0x00)

        assertEquals(48, measurement.heartRateBpm)
        assertNull(measurement.contactDetected)
        assertNull(measurement.energyExpendedKj)
        assertTrue(measurement.rrIntervalsSeconds.isEmpty())
    }

    @Test
    fun `向量3 接触检测位有效`() {
        val measurement = parsed(0x06, 0x48)

        assertEquals(72, measurement.heartRateBpm)
        // bit2 = 1（支持接触检测）⇒ bit1 才有意义
        assertEquals(true, measurement.contactDetected)
        assertNull(measurement.energyExpendedKj)
        assertTrue(measurement.rrIntervalsSeconds.isEmpty())
    }

    @Test
    fun `向量4 含能量消耗字段`() {
        val measurement = parsed(0x08, 0x48, 0x10, 0x00)

        assertEquals(72, measurement.heartRateBpm)
        assertNull(measurement.contactDetected)
        // 能量消耗的单位是 **kJ**（Bluetooth Core Spec 的标称单位）
        assertEquals(16, measurement.energyExpendedKj)
        assertTrue(measurement.rrIntervalsSeconds.isEmpty())
    }

    @Test
    fun `向量5 含单个 RR 间隔`() {
        // 小端：`04 00` = 4 ⇒ 4/1024 秒（Spec 示例帧里 `04 00` 就是 4，不是 1024）
        val measurement = parsed(0x10, 0x48, 0x04, 0x00)

        assertEquals(72, measurement.heartRateBpm)
        assertNull(measurement.energyExpendedKj)
        assertEquals(1, measurement.rrIntervalsSeconds.size)
        assertEquals(4.0 / 1024.0, measurement.rrIntervalsSeconds.first(), 1e-12)
    }

    @Test
    fun `向量6 能量消耗与多个 RR 间隔同时存在`() {
        // ⚠ 多个 RR 值是**正常情况**（不是解析错误）
        val measurement = parsed(0x18, 0x48, 0x10, 0x00, 0x04, 0x00, 0x08, 0x00)

        assertEquals(72, measurement.heartRateBpm)
        assertEquals(16, measurement.energyExpendedKj)
        assertEquals(2, measurement.rrIntervalsSeconds.size)
        assertEquals(4.0 / 1024.0, measurement.rrIntervalsSeconds[0], 1e-12)
        assertEquals(8.0 / 1024.0, measurement.rrIntervalsSeconds[1], 1e-12)
    }

    @Test
    fun `向量7 不支持接触检测时忽略接触位`() {
        // ⚠ bit2 = 0 ⇒ bit1 无意义 ⇒ 必须忽略（不少设备会乱置位 bit1）
        val measurement = parsed(0x02, 0x48)

        assertEquals(72, measurement.heartRateBpm)
        assertNull(measurement.contactDetected)
    }

    // ------------------------------------------- 正确字面向量：1.0 秒的 RR = `00 04`

    @Test
    fun `一点零秒的 RR 编码为小端的 00 04`() {
        val measurement = parsed(0x10, 0x48, 0x00, 0x04)

        assertEquals(72, measurement.heartRateBpm)
        assertEquals(1, measurement.rrIntervalsSeconds.size)
        assertEquals(1.0, measurement.rrIntervalsSeconds.first(), 1e-12)
    }

    @Test
    fun `一点零秒与两点零秒的 RR 编码为小端的 00 04 与 00 08`() {
        val measurement = parsed(0x18, 0x48, 0x10, 0x00, 0x00, 0x04, 0x00, 0x08)

        assertEquals(72, measurement.heartRateBpm)
        assertEquals(16, measurement.energyExpendedKj)
        assertEquals(2, measurement.rrIntervalsSeconds.size)
        assertEquals(1.0, measurement.rrIntervalsSeconds[0], 1e-12)
        assertEquals(2.0, measurement.rrIntervalsSeconds[1], 1e-12)
    }

    // ---------------------------------------------------------------- 边界

    @Test
    fun `边界 空数组丢弃`() {
        assertNull(HrsMeasurementParser.parse(byteArrayOf()))
    }

    @Test
    fun `边界 只有 flags 没有心率字段是非法帧`() {
        // ⚠ 不得产出 0、也不得产出 null 心率样本 ⇒ 整帧丢弃
        assertNull(HrsMeasurementParser.parse(byteArrayOf(0x00)))
    }

    @Test
    fun `边界 心率值 0 本身是合法数据`() {
        // ⚠ 必须与「帧里没有心率字段」区分开：这里是**合法的 0 bpm**
        val measurement = parsed(0x00, 0x00)

        assertEquals(0, measurement.heartRateBpm)
    }

    @Test
    fun `边界 心率字段被截断时丢弃`() {
        // uint16 心率但只剩 1 个字节 ⇒ 非法帧
        assertNull(HrsMeasurementParser.parse(byteArrayOf(0x01, 0x30)))
        // 能量消耗字段被截断 ⇒ 非法帧
        assertNull(HrsMeasurementParser.parse(byteArrayOf(0x08, 0x48, 0x10)))
        // RR 字段被截断（奇数长度）⇒ 非法帧
        assertNull(HrsMeasurementParser.parse(byteArrayOf(0x10, 0x48, 0x00)))
    }

    @Test
    fun `边界 置位了 RR 却没有 RR 字段是非法帧`() {
        assertNull(HrsMeasurementParser.parse(byteArrayOf(0x10, 0x48)))
    }

    // ---------------------------------------------------------------- 辅助

    /** 解析并断言成功（失败 ⇒ 直接把测试判红，省掉满屏的可空断言）。 */
    private fun parsed(vararg bytes: Int): HrsMeasurement {
        val measurement = HrsMeasurementParser.parse(ByteArray(bytes.size) { bytes[it].toByte() })
        assertNotNull("期望解析成功，实际被丢弃", measurement)
        return requireNotNull(measurement)
    }
}
