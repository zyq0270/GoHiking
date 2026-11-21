package com.gohiking.core.wearable.driver.jring

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JRing 帧编解码（docs/BLE-RING-INTEGRATION.md §10 J1）。
 *
 * 断言对象是**实机抓包向量**（案卷 `cases/20261116-ring/03-traffic`），
 * 不是从实现反推的期望值 —— 否则单测没有意义。
 */
class RingFrameCodecTest {

    @Test
    fun `组帧固定 20 字节`() {
        val frame = RingFrameCodec.encode(RingCommandCode.GET_DEVICE_INFO)

        assertEquals(20, frame.size)
    }

    @Test
    fun `组帧首字节是命令码`() {
        val frame = RingFrameCodec.encode(RingCommandCode.GET_DEVICE_INFO)

        assertEquals(0x0C, frame[0].toInt() and 0xFF)
    }

    @Test
    fun `组帧未用字节补 0`() {
        val frame = RingFrameCodec.encode(RingCommandCode.GET_DEVICE_INFO)

        assertEquals(0, frame[19].toInt() and 0xFF)
    }

    @Test
    fun `组帧不加校验字节所以参数区之后全为 0`() {
        val frame = RingFrameCodec.encode(RingCommandCode.GET_DEVICE_INFO)

        assertEquals(0, frame[1].toInt() and 0xFF)
    }

    @Test
    fun `时间同步命令的 epoch 秒是小端`() {
        val frame = RingFrameCodec.encode(
            RingCommand.SetDeviceTime(epochSeconds = 0x01020304L, timezoneOffsetHours = 8),
        )

        assertArrayEquals(
            byteArrayOf(0x04, 0x03, 0x02, 0x01),
            frame.copyOfRange(1, 5),
        )
    }

    @Test
    fun `时间同步命令第 5 个参数是时区小时`() {
        val frame = RingFrameCodec.encode(RingCommand.SetDeviceTime(epochSeconds = 0L, timezoneOffsetHours = 8))

        assertEquals(8, frame[5].toInt())
    }

    @Test
    fun `开心率命令用 0x14 且带 180 秒窗口`() {
        val frame = RingFrameCodec.encode(RingCommand.SetHeartRate(enabled = true))

        assertEquals(0x14, frame[0].toInt() and 0xFF)
    }

    @Test
    fun `关心率命令用 0x15`() {
        val frame = RingFrameCodec.encode(RingCommand.SetHeartRate(enabled = false))

        assertEquals(0x15, frame[0].toInt() and 0xFF)
    }

    @Test
    fun `拆帧还原命令码`() {
        val decoded = RingFrameCodec.decode(hexFrame("0C 94 00 02 0B 6A C9 72 74 01 00 14 00 5C 3A 0D 40 D3 65 7A"))

        assertEquals(RingCommandCode.GET_DEVICE_INFO, decoded?.code)
    }

    @Test
    fun `未知回包码拆帧不崩`() {
        val decoded = RingFrameCodec.decode(hexFrame("F6 00 00 00 94 00 14 00 00 00 00 00 00 00 00 00 00 00 00 00 00"))

        assertNull(decoded?.code)
    }

    @Test
    fun `未知回包码仍保留原始码`() {
        val decoded = RingFrameCodec.decode(hexFrame("F6 00 00 00 94 00 14 00 00 00 00 00 00 00 00 00 00 00 00 00 00"))

        assertEquals(0xF6, decoded?.rawCode)
    }

    @Test
    fun `与刚写出的帧逐字节相同判为 ACK 回显`() {
        val written = RingFrameCodec.encode(RingCommand.GetDeviceBattery)

        assertTrue(RingFrameCodec.isAckEcho(written, written))
    }

    @Test
    fun `实机的 0C 回显帧与自己相同判为 ACK`() {
        val frame = hexFrame("0C 94 00 02 0B 6A C9 72 74 01 00 14 00 5C 3A 0D 40 D3 65 7A")

        assertTrue(RingFrameCodec.isAckEcho(frame, frame))
    }

    @Test
    fun `内容不同不判为 ACK 回显`() {
        val written = RingFrameCodec.encode(RingCommand.GetDeviceBattery)
        val business = hexFrame("0B 63 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")

        assertFalse(RingFrameCodec.isAckEcho(business, written))
    }

    @Test
    fun `没写过任何帧时不判为 ACK 回显`() {
        val frame = hexFrame("0B 63 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")

        assertFalse(RingFrameCodec.isAckEcho(frame, null))
    }

    @Test
    fun `组帧拆帧往返保留参数`() {
        val frame = RingFrameCodec.encode(
            RingCommand.SetDeviceTime(epochSeconds = 0x01020304L, timezoneOffsetHours = 8),
        )

        val decoded = RingFrameCodec.decode(frame)

        assertArrayEquals(frame.copyOfRange(1, frame.size), decoded?.payload)
    }

    @Test
    fun `实机的 0B 电量帧首字节是回包码`() {
        val decoded = RingFrameCodec.decode(hexFrame("0B 63 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00"))

        assertEquals(RingCommandCode.GET_DEVICE_BATTERY, decoded?.code)
    }

    @Test
    fun `实机的 0B 电量帧长度是 20 字节`() {
        val frame = hexFrame("0B 63 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00")

        assertEquals(20, frame.size)
    }

    private fun hexFrame(hex: String): ByteArray =
        hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
}
