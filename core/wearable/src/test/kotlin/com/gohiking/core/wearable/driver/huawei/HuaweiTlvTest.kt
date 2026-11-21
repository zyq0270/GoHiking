package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [HuaweiTlv] —— **TLV 分解**的已知答案向量（KAT）。
 *
 * ⚠ 数据来自真机抓包（`03-traffic/kat_frames.txt` 的 RX 0x0101 帧）：43 字节 payload =
 * **命令字 2 字节** + **41 字节 TLV**。
 *
 * 锁住两个**最容易写错**的地方：
 * ① **VarInt 是大端 7 位组**（`492 → 83 6c`；写成小端组会解出 13827）；
 * ② **字符串值带 NUL 结尾**（0x0128 的 JSON = 491 字符 + 1 个 `0x00` = 492）。
 */
class HuaweiTlvTest {

    @Test
    fun `RX 0x0101 的 TLV 逐个对上`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(hex(TLV_PART)))

        assertEquals(7, tlvs.size)

        // 01 01 02 → 协议版本 2
        // ⚠ **规格表写的是 `0x01`，真机抓包是 `0x02`** ⇒ 以真机为准（D-84：协议事实必须用真实帧复核）
        assertEquals(0x01, tlvs[0].tag)
        assertEquals(1, tlvs[0].size)
        assertEquals(0x02L, tlvs[0].asUInt())

        // 02 02 03fe → 分片上限 1022
        assertEquals(0x02, tlvs[1].tag)
        assertEquals(2, tlvs[1].size)
        assertEquals(1022L, tlvs[1].asUInt())

        // 03 02 03de → MTU 990
        assertEquals(0x03, tlvs[2].tag)
        assertEquals(990L, tlvs[2].asUInt())

        // 04 02 0000 → 包间隔 0 ms
        assertEquals(0x04, tlvs[3].tag)
        assertEquals(0L, tlvs[3].asUInt())

        // 05 12 … → 服务端 nonce(16B) + byte[1] = authVersion = 1
        assertEquals(0x05, tlvs[4].tag)
        assertEquals(18, tlvs[4].size)
        assertEquals(0x00L, tlvs[4].value[0].toLong() and 0xFF)
        assertEquals(0x01L, tlvs[4].value[1].toLong() and 0xFF)
        assertEquals("879edf152b3c8175247df952c384927e", tlvs[4].value.copyOfRange(2, 18).toHex())

        // 07 01 04 → deviceSupportType = 4 ⇒ HiChain3
        assertEquals(0x07, tlvs[5].tag)
        assertEquals(4L, tlvs[5].asUInt())

        // 09 01 00 → bondState = 0（不需要系统级配对）
        assertEquals(0x09, tlvs[6].tag)
        assertEquals(0L, tlvs[6].asUInt())
    }

    @Test
    fun `按标签取值`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(hex(TLV_PART)))

        assertEquals(1022L, HuaweiTlvCodec.findUInt(tlvs, 0x02))
        assertEquals(4L, HuaweiTlvCodec.findUInt(tlvs, 0x07))
        assertNull(HuaweiTlvCodec.find(tlvs, 0x06))
    }

    @Test
    fun `VarInt 边界`() {
        assertVarInt(0, "00")
        assertVarInt(1, "01")
        assertVarInt(127, "7f")
        assertVarInt(128, "8100")
        assertVarInt(492, "836c")
        assertVarInt(100000, "868d20")
    }

    @Test
    fun `VarInt 解码用的是大端七位组`() {
        // ⚠ 写成小端组会解出 13827 而不是 492（实测踩过的坑）
        val parsed = requireNotNull(HuaweiTlvCodec.readVarInt(hex("836c"), 0))

        assertEquals(492, parsed.value)
        assertEquals(2, parsed.nextOffset)
    }

    @Test
    fun `VarInt 数据不足时返回 null`() {
        assertNull(HuaweiTlvCodec.readVarInt(hex("83"), 0))
    }

    @Test
    fun `TLV 构造后能原样解析回来`() {
        val tlvs = listOf(
            HuaweiTlv(0x01, byteArrayOf(0x01)),
            HuaweiTlv(0x02, byteArrayOf(0x03, 0xFE.toByte())),
            HuaweiTlv(0x05, ByteArray(18)),
            HuaweiTlv(0x0A, byteArrayOf(0x7B, 0x0B.toByte())),
        )

        val built = HuaweiTlvCodec.build(tlvs)
        val parsed = requireNotNull(HuaweiTlvCodec.parse(built))

        assertEquals(tlvs.size, parsed.size)
        for (index in tlvs.indices) {
            assertEquals(tlvs[index].tag, parsed[index].tag)
            assertArrayEquals(tlvs[index].value, parsed[index].value)
        }
    }

    @Test
    fun `字符串值去掉结尾的 NUL`() {
        val tlv = HuaweiTlv(0x01, "com.huawei.health".toByteArray(Charsets.UTF_8) + byteArrayOf(0))

        assertEquals("com.huawei.health", tlv.asString())
    }

    @Test
    fun `没有结尾 NUL 的字符串原样返回`() {
        val tlv = HuaweiTlv(0x01, "com.huawei.health".toByteArray(Charsets.UTF_8))

        assertEquals("com.huawei.health", tlv.asString())
    }

    @Test
    fun `数据不足以解析完整 TLV 时返回 null`() {
        assertNull(HuaweiTlvCodec.parse(hex("0501")))
        assertNull(HuaweiTlvCodec.parse(hex("0583")))
    }

    /** 断言非空并**返回它**（JUnit 的 `assertNotNull` 返回 void）。 */
    private fun <T> assertNotNull(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        return requireNotNull(value)
    }

    // 审查修复：STD-2-09 函数体与 `{` 必须分行（ktlint 风格）
    private fun assertVarInt(value: Int, expectedHex: String) {
        assertArrayEquals("VarInt($value)", hex(expectedHex), HuaweiTlvCodec.writeVarInt(value))
        val parsed = requireNotNull(HuaweiTlvCodec.readVarInt(hex(expectedHex), 0))
        assertEquals(value, parsed.value)
        assertEquals(expectedHex.length / 2, parsed.nextOffset)
    }

    private fun hex(raw: String): ByteArray {
        val out = ByteArray(raw.length / 2)
        for (index in out.indices) {
            out[index] = raw.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }

    private companion object {
        /**
         * RX 0x0101 的 **TLV 部分**（41 B）—— 真机抓包，命令字 `01 01` 已去掉。
         *
         * ⚠ TLV1 的值是 **0x02**（协议版本）—— 规格表写 `0x01`，**真机抓包是 `0x02`**
         * ⇒ 以真机为准（D-84）。
         */
        const val TLV_PART =
            "010102020203fe030203de0402000005120001879edf152b3c8175247df952c384927e070104090100"
    }
}
