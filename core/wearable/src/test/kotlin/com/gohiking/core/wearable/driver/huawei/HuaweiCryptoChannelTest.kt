package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [HuaweiCryptoChannel] —— **加密容器**（TLV `0x7c` / `0x7d` / `0x7e`）的已知答案向量（KAT）。
 *
 * ⚠ 纪律依据：DEV-DESIGN **D-84「协议事实必须用真实帧复核」** ⇒ 容器结构直接取自真机 0x0137 帧。
 */
class HuaweiCryptoChannelTest {

    @Test
    fun `真机 0x0137 帧的容器结构是 7c 7d 7e`() {
        val tlvs = HuaweiTlvCodec.parse(
            HuaweiCaptureVectors.hex(HuaweiCaptureVectors.ENCRYPTED_0137_TX_PAYLOAD).copyOfRange(2, 43),
        )!!

        assertEquals(3, tlvs.size)
        assertEquals(listOf(0x7c, 0x7d, 0x7e), tlvs.map { it.tag })
        // 0x7c = 1（算法 = AES-GCM）
        assertEquals(1L, tlvs[0].asUInt())
        // 0x7d = **16 字节** IV（不是 12）
        assertEquals(16, tlvs[1].value.size)
        assertEquals("1aaeb56b569e5e2330be15c9e9ed5e8e", tlvs[1].value.toHex())
        // 0x7e = 密文（含 16 字节 tag）⇒ 长度 = 明文 + 16
        assertEquals(18, tlvs[2].value.size)
    }

    @Test
    fun `加密容器的长度关系是明文加 16`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }

        val encrypted = HuaweiCryptoChannel.encrypt(
            dataKey = dataKey,
            command = 0x0107,
            plainTlvPayload = ByteArray(5),
            iv = iv,
        )
        val tlvs = HuaweiTlvCodec.parse(encrypted.tlvBytes)!!

        assertEquals(5 + 16, tlvs[2].value.size)
    }

    @Test
    fun `加解密往返一致`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val plain = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(1, 2, 3))))

        val encrypted = HuaweiCryptoChannel.encrypt(dataKey, 0x0107, plain, iv)

        assertEquals(0x0107, encrypted.command)
        assertArrayEquals(plain, HuaweiCryptoChannel.decrypt(dataKey, encrypted))
    }

    @Test
    fun `错密钥解不出`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val encrypted = HuaweiCryptoChannel.encrypt(dataKey, 0x0107, byteArrayOf(1, 2, 3), iv)

        val wrongKey = ByteArray(32) { (it + 1).toByte() }

        assertNull(HuaweiCryptoChannel.decrypt(wrongKey, encrypted))
    }

    @Test
    fun `不是加密容器的帧解不出`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val plain = HuaweiFrame(
            command = 0x0101,
            payload = HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD),
            control = HuaweiFrameControl.SINGLE,
        )

        assertNull(HuaweiCryptoChannel.decrypt(dataKey, plain))
    }

    @Test
    fun `IV 长度不是 16 时解不出`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val frame = HuaweiFrame(
            command = 0x0137,
            payload = byteArrayOf(0x01, 0x37) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x7c, byteArrayOf(0x01)),
                    HuaweiTlv(0x7d, ByteArray(12)),
                    HuaweiTlv(0x7e, ByteArray(20)),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        assertNull(HuaweiCryptoChannel.decrypt(dataKey, frame))
    }

    @Test
    fun `解密失败时抛的是设备没在工作`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val frame = HuaweiFrame(
            command = 0x0137,
            payload = byteArrayOf(0x01, 0x37) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x7c, byteArrayOf(0x01)),
                    HuaweiTlv(0x7d, ByteArray(16)),
                    HuaweiTlv(0x7e, ByteArray(16)),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        try {
            HuaweiCryptoChannel.decryptOrThrow(dataKey, frame)
            org.junit.Assert.fail("解密失败必须抛异常")
        } catch (e: com.gohiking.core.wearable.driver.DeviceConnectionException) {
            assertEquals(
                com.gohiking.core.wearable.domain.DeviceReason.DEVICE_NOT_POWERED,
                e.reason,
            )
        }
    }

    @Test
    fun `加出来的帧能被 D1 的帧解码器还原`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val plain = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(9))))

        val encrypted = HuaweiCryptoChannel.encrypt(dataKey, 0x0107, plain, iv)
        val raw = HuaweiFrameCodec.encodeRaw(encrypted.payload, encrypted.control)
        val decoded = assertNotNull(HuaweiFrameCodec.decode(raw))

        assertEquals(0x0107, decoded.command)
        assertArrayEquals(plain, HuaweiCryptoChannel.decrypt(dataKey, decoded))
    }

}


/** 断言非空并**返回它**（JUnit 的 `assertNotNull` 返回 void；顶层 ⇒ 嵌套类也能用）。 */
private fun <T> assertNotNull(value: T?): T {
    org.junit.Assert.assertNotNull(value)
    return value!!
}
