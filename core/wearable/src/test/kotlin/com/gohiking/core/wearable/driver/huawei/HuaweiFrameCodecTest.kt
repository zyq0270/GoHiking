package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiFrameCodec] —— **5A 帧**的已知答案向量（KAT）。
 *
 * ⚠ 纪律依据：DEV-DESIGN **D-84「协议事实必须用真实帧复核」**
 * ⇒ 下列字节**全部来自真机抓包**（`03-traffic/kat_frames.txt`），逐字节核对过。
 *
 * 锁住三个**最容易写错**的地方：
 * ① **length = payload 长度 + 1**（不是 payload 长度）；
 * ② **CRC16 覆盖整个帧**（含 `0x5A` 魔数本身、不含 CRC 自身）；
 * ③ **payload 前 2 字节是命令字**（`0x0101` / `0x0116`），之后才是 TLV。
 */
class HuaweiFrameCodecTest {

    @Test
    fun `真机帧 TX 0x0101 的 CRC 校验通过`() {
        assertTrue(HuaweiFrameCodec.decode(hex(TX_0101)) != null)
        assertCrcMatches(TX_0101)
    }

    @Test
    fun `真机帧 RX 0x0101 的 CRC 校验通过`() {
        assertNotNull(HuaweiFrameCodec.decode(hex(RX_0101)))
        assertCrcMatches(RX_0101)
    }

    @Test
    fun `真机帧 TX 0x0116 的 CRC 校验通过`() {
        assertNotNull(HuaweiFrameCodec.decode(hex(TX_0116)))
        assertCrcMatches(TX_0116)
    }

    @Test
    fun `真机帧 RX 0x0116 的 CRC 校验通过`() {
        assertNotNull(HuaweiFrameCodec.decode(hex(RX_0116)))
        assertCrcMatches(RX_0116)
    }

    @Test
    fun `重新编码后字节完全一致`() {
        for (raw in listOf(TX_0101, RX_0101, TX_0116, RX_0116)) {
            val frame = requireNotNull(HuaweiFrameCodec.decode(hex(raw)))
            val encoded = HuaweiFrameCodec.encodeRaw(frame.payload, frame.control)
            assertArrayEquals("原始字节", hex(raw), encoded)
        }
    }

    @Test
    fun `拆出的命令字是前两字节`() {
        assertEquals(0x0101, assertNotNull(HuaweiFrameCodec.decode(hex(TX_0101))).command)
        assertEquals(0x0101, assertNotNull(HuaweiFrameCodec.decode(hex(RX_0101))).command)
        assertEquals(0x0116, assertNotNull(HuaweiFrameCodec.decode(hex(TX_0116))).command)
        assertEquals(0x0116, assertNotNull(HuaweiFrameCodec.decode(hex(RX_0116))).command)
    }

    @Test
    fun `payload 长度等于 length 字段减一`() {
        for (raw in listOf(TX_0101, RX_0101, TX_0116, RX_0116)) {
            val bytes = hex(raw)
            val length = ((bytes[1].toInt() and 0xFF) shl 8) or (bytes[2].toInt() and 0xFF)
            val frame = requireNotNull(HuaweiFrameCodec.decode(bytes))
            assertEquals("length - 1", length - 1, frame.payload.size)
        }
    }

    @Test
    fun `RX 0x0101 的 payload 与头部之后 CRC 之前的字节一致`() {
        val raw = hex(RX_0101)
        val expected = raw.copyOfRange(
            HuaweiFrameCodec.HEADER_SIZE,
            raw.size - HuaweiFrameCodec.CRC_SIZE,
        )
        val frame = requireNotNull(HuaweiFrameCodec.decode(raw))

        assertEquals(43, expected.size)
        assertArrayEquals(expected, frame.payload)
    }

    @Test
    fun `RX 0x0101 的 TLV 部分是 41 字节`() {
        val frame = requireNotNull(HuaweiFrameCodec.decode(hex(RX_0101)))

        assertEquals(43, frame.payload.size)
        assertEquals(41, frame.tlvBytes.size)
        assertEquals(0x01, frame.serviceId)
        assertEquals(0x01, frame.commandId)
    }

    @Test
    fun `CRC 算错时整帧被拒`() {
        val bytes = hex(RX_0101)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()

        assertNull(HuaweiFrameCodec.decode(bytes))
    }

    @Test
    fun `魔数不对时整帧被拒`() {
        val bytes = hex(RX_0101)
        bytes[0] = 0x5B

        assertNull(HuaweiFrameCodec.decode(bytes))
    }

    @Test
    fun `字节流里一帧跨两次读也能拆出来`() {
        val raw = hex(RX_0101)
        val reader = HuaweiFrameReader()

        assertTrue(reader.push(raw.copyOfRange(0, 10)).isEmpty())
        val frames = reader.push(raw.copyOfRange(10, raw.size))

        assertEquals(1, frames.size)
        assertEquals(0x0101, assertNotNull(HuaweiFrameCodec.decode(frames.first())).command)
    }

    @Test
    fun `字节流里有多帧时按顺序全部拆出`() {
        val reader = HuaweiFrameReader()

        val frames = reader.push(hex(TX_0101) + hex(RX_0101) + hex(TX_0116))

        assertEquals(3, frames.size)
        assertEquals(0x0101, assertNotNull(HuaweiFrameCodec.decode(frames[0])).command)
        assertEquals(0x0101, assertNotNull(HuaweiFrameCodec.decode(frames[1])).command)
        assertEquals(0x0116, assertNotNull(HuaweiFrameCodec.decode(frames[2])).command)
    }

    @Test
    fun `坏字节不会毁掉整条流`() {
        val reader = HuaweiFrameReader()

        val frames = reader.push(byteArrayOf(0x00, 0x11, 0x22) + hex(TX_0116))

        assertEquals(1, frames.size)
        assertEquals(0x0116, assertNotNull(HuaweiFrameCodec.decode(frames.first())).command)
    }

    @Test
    fun `分片能重组回一个逻辑帧`() {
        // 逻辑 payload = 命令字 + TLV；分片时每片首字节是片序号
        val logical = hex(TX_0101).copyOfRange(
            HuaweiFrameCodec.HEADER_SIZE,
            hex(TX_0101).size - HuaweiFrameCodec.CRC_SIZE,
        )
        val first = HuaweiFrameCodec.encodeRaw(byteArrayOf(0x00) + logical.copyOfRange(0, 6), HuaweiFrameControl.FIRST)
        val last = HuaweiFrameCodec.encodeRaw(
            byteArrayOf(0x01) + logical.copyOfRange(6, logical.size),
            HuaweiFrameControl.LAST,
        )
        val reassembler = HuaweiFrameReassembler()

        assertNull(reassembler.accept(assertNotNull(HuaweiFrameCodec.decode(first))))
        val merged = requireNotNull(reassembler.accept(assertNotNull(HuaweiFrameCodec.decode(last))))

        assertEquals(0x0101, merged.command)
        assertArrayEquals(logical, merged.payload)
        assertEquals(HuaweiFrameControl.SINGLE, merged.control)
    }

    @Test
    fun `重组超过上限时丢弃`() {
        val reassembler = HuaweiFrameReassembler(maxBytes = 8)
        val first = HuaweiFrameCodec.encodeRaw(
            ByteArray(10) { 0x41 },
            HuaweiFrameControl.FIRST,
        )

        assertNull(reassembler.accept(assertNotNull(HuaweiFrameCodec.decode(first))))
    }

    /** 断言：帧里带的 CRC 与我们算出来的一致（**独立于 decode**）。 */
    private fun assertCrcMatches(rawHex: String) {
        val bytes = hex(rawHex)
        val expected = ((bytes[bytes.size - 2].toInt() and 0xFF) shl 8) or
            (bytes[bytes.size - 1].toInt() and 0xFF)
        val actual = HuaweiFrameCodec.crc16(bytes, 0, bytes.size - HuaweiFrameCodec.CRC_SIZE)

        assertEquals("CRC16/XMODEM（覆盖整个帧，含魔数）", expected, actual)
    }

    private fun hex(raw: String): ByteArray {
        val out = ByteArray(raw.length / 2)
        for (index in out.indices) {
            out[index] = raw.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun assertNotNull(frame: HuaweiFrame?): HuaweiFrame {
        assertNotNull("期望解析成功", frame)
        return requireNotNull(frame)
    }

    private companion object {
        /** 真机抓包：TX 0x0101（18 B）。 */
        const val TX_0101 = "5a000d00010101000200030004001000afdc"

        /** 真机抓包：RX 0x0101（49 B）。 */
        const val RX_0101 =
            "5a002c000101010102020203fe030203de0402000005120001879edf152b3c8175247df952c384927e0701040901001a14"

        /** 真机抓包：TX 0x0116（10 B）。 */
        const val TX_0116 = "5a00050001160100ad5f"

        /** 真机抓包：RX 0x0116（11 B）。 */
        const val RX_0116 = "5a0006000116010101c0d5"
    }
}
