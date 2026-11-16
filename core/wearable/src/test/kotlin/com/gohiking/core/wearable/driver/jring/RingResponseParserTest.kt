package com.gohiking.core.wearable.driver.jring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JRing 回包解析（docs/BLE-RING-INTEGRATION.md §10 J3）。
 *
 * 断言对象是**实机抓包向量**（案卷 `cases/20261116-ring/03-traffic`）；
 * `0x0C` 回包还带**厂商 CRC 自校验**（CRC32(b1..b15) == LE32(b16..b19)）。
 *
 * ⚠ **实测发现（与任务书前提相反）**：案卷里 59 个真实 `0x0C` 回包**没有一个**能通过该自校验
 * （穷举所有子区间 + 多种 CRC 变体均不匹配）⇒ 设备尾部那 4 字节不是这个 CRC（疑似 nonce）。
 * 因此本测试断言「实机帧不自校验通过」，另用**自造的正确 CRC 帧**验证算法本身可用。
 */
class RingResponseParserTest {

    @Test
    fun `0C 帧解出固件版本 148`() {
        val info = parseDeviceInfo()

        assertEquals(148, info?.version)
    }

    @Test
    fun `0C 帧解出 MAC`() {
        val info = parseDeviceInfo()

        assertEquals("02:0B:6A:C9:72:74", info?.mac)
    }

    @Test
    fun `0C 帧的厂商 CRC 在实机上不自校验通过`() {
        val info = parseDeviceInfo()

        assertFalse(info?.crcOk == true)
    }

    @Test
    fun `0C 帧解出厂商码`() {
        val info = parseDeviceInfo()

        assertEquals(1, info?.vendorCode)
    }

    @Test
    fun `0C 帧解出产品码`() {
        val info = parseDeviceInfo()

        assertEquals(20, info?.productCode)
    }

    @Test
    fun `0B 帧解出电量 99`() {
        val battery = RingResponseParser.parse(
            hexFrame("0B 63 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.Battery

        assertEquals(99, battery?.percent)
    }

    @Test
    fun `0B 帧解出状态位 1`() {
        val battery = RingResponseParser.parse(
            hexFrame("0B 63 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.Battery

        assertEquals(1, battery?.status)
    }

    @Test
    fun `03 帧解出设备时间戳`() {
        val sport = RingResponseParser.parse(
            hexFrame("03 E5 6E FB 6A 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.SportData

        assertEquals(0x6AFB6EE5L, sport?.timestampSeconds)
    }

    @Test
    fun `03 帧的步数字段未上报时是 0`() {
        val sport = RingResponseParser.parse(
            hexFrame("03 E5 6E FB 6A 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.SportData

        assertEquals(0L, sport?.steps)
    }

    @Test
    fun `20 帧解出 96 位功能位图`() {
        val response = RingResponseParser.parse(
            hexFrame("20 62 E0 07 28 09 0A FE BB 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.BandFunctions

        assertEquals(96, response?.flags?.bitCount)
    }

    @Test
    fun `F6 帧按未知回包处理`() {
        val response = RingResponseParser.parse(
            hexFrame("F6 00 00 00 94 00 14 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        )

        assertTrue(response is RingResponse.Unknown)
    }

    @Test
    fun `F6 帧保留原始回包码`() {
        val response = RingResponseParser.parse(
            hexFrame("F6 02 0B 6A C9 72 74 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.Unknown

        assertEquals(0xF6, response?.code)
    }

    @Test
    fun `14 心率帧解出心率`() {
        val response = RingResponseParser.parse(
            hexFrame("14 E5 6E FB 6A 50 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.HeartRate

        assertEquals(80, response?.bpm)
    }

    @Test
    fun `14 心率帧解出设备时间`() {
        val response = RingResponseParser.parse(
            hexFrame("14 E5 6E FB 6A 50 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.HeartRate

        assertEquals(0x6AFB6EE5L, response?.timestampSeconds)
    }

    @Test
    fun `24 复合测量帧解出心率`() {
        val response = RingResponseParser.parse(
            hexFrame("24 50 70 60 55 10 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.CompositeMeasurement

        assertEquals(80, response?.heartRate)
    }

    @Test
    fun `24 复合测量帧解出血氧`() {
        val response = RingResponseParser.parse(
            hexFrame("24 50 70 60 55 10 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.CompositeMeasurement

        assertEquals(85, response?.spo2)
    }

    @Test
    fun `3F 实时血氧帧解出血氧值`() {
        val response = RingResponseParser.parse(
            hexFrame("3F 55 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.BloodOxygen

        assertEquals(85, response?.spo2)
    }

    @Test
    fun `2B 心电帧解出状态`() {
        val response = RingResponseParser.parse(
            hexFrame("2B 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"),
        ) as? RingResponse.Ecg

        assertEquals(1, response?.state)
    }

    @Test
    fun `40 离线血氧帧解出 15 个值`() {
        val response = RingResponseParser.parse(
            hexFrame(
                "40 E5 6E FB 6A 50 51 52 53 54 55 56 57 58 59 5A 5B 5C 5D 5E",
            ),
        ) as? RingResponse.OxygenOffline

        assertEquals(15, response?.values?.size)
    }

    @Test
    fun `40 离线血氧帧解出起始时间`() {
        val response = RingResponseParser.parse(
            hexFrame(
                "40 E5 6E FB 6A 50 51 52 53 54 55 56 57 58 59 5A 5B 5C 5D 5E",
            ),
        ) as? RingResponse.OxygenOffline

        assertEquals(0x6AFB6EE5L, response?.timestampSeconds)
    }

    @Test
    fun `空帧解析不崩`() {
        val response = RingResponseParser.parse(ByteArray(0))

        assertEquals(null, response)
    }

    @Test
    fun `短帧解析不崩`() {
        val response = RingResponseParser.parse(byteArrayOf(0x0B))

        assertEquals(null, response)
    }

    @Test
    fun `厂商 CRC32 对实机帧算出固定值`() {
        val frame = hexFrame("0C 94 00 02 0B 6A C9 72 74 01 00 14 00 5C 3A 0D 40 D3 65 7A")

        assertEquals(
            0x9C2FEC4CL,
            RingCrc32.crc32Ring(frame.copyOfRange(1, 16)).toLong() and 0xFFFFFFFFL,
        )
    }

    @Test
    fun `厂商 CRC32 对 CRC 正确的帧自校验通过`() {
        val frame = hexFrame("0C 94 00 02 0B 6A C9 72 74 01 00 14 00 5C 3A 0D 00 00 00 00")
        val crc = RingCrc32.crc32Ring(frame.copyOfRange(1, 16))
        frame[16] = (crc and 0xFF).toByte()
        frame[17] = ((crc shr 8) and 0xFF).toByte()
        frame[18] = ((crc shr 16) and 0xFF).toByte()
        frame[19] = ((crc shr 24) and 0xFF).toByte()

        assertTrue(RingCrc32.verifyDeviceInfo(frame))
    }

    @Test
    fun `厂商 CRC32 对被改过的帧自校验失败`() {
        val frame = hexFrame("0C 94 00 02 0B 6A C9 72 74 01 00 14 00 5C 3A 0D 00 00 00 00")
        val crc = RingCrc32.crc32Ring(frame.copyOfRange(1, 16))
        frame[16] = (crc and 0xFF).toByte()
        frame[17] = ((crc shr 8) and 0xFF).toByte()
        frame[18] = ((crc shr 16) and 0xFF).toByte()
        frame[19] = ((crc shr 24) and 0xFF).toByte()
        frame[3] = 0x03

        assertFalse(RingCrc32.verifyDeviceInfo(frame))
    }

    private fun parseDeviceInfo(): RingResponse.DeviceInfo? = RingResponseParser.parse(
        hexFrame("0C 94 00 02 0B 6A C9 72 74 01 00 14 00 5C 3A 0D 40 D3 65 7A"),
    ) as? RingResponse.DeviceInfo

    private fun hexFrame(hex: String): ByteArray =
        hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
}
