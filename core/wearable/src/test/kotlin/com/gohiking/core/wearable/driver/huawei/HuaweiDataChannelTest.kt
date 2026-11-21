package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiDataChannel] —— **业务数据通道的加密信封与解密**。
 *
 * ⚠ 纪律依据：DEV-DESIGN **D-84「协议事实必须用真实帧复核」** ⇒
 * 信封结构用**真机实测的 `0x1f01` 帧**做 KAT。
 */
class HuaweiDataChannelTest {

    // ------------------------------------------------------------------ ① 信封解析

    @Test
    fun `真机 1f01 帧取出算法 iv 与密文加 tag`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(realFrame().tlvBytes))

        assertTrue(HuaweiEncryptedEnvelopeCodec.isEncrypted(tlvs))
        val envelope = requireNotNull(HuaweiEncryptedEnvelopeCodec.of(tlvs))

        // 0x7c = 1（算法 = AES-GCM）
        assertEquals(1, envelope.algorithm)
        // 0x7d = **16 字节** IV（不是 12）
        assertEquals(16, envelope.iv.size)
        assertEquals("6d35916ee776dca757a96a8ba45f3ccc", envelope.iv.toHex())
        // 0x7e = 27 字节 = 11 字节密文 + 16 字节 tag
        assertEquals(27, envelope.cipherTextWithTag.size)
        assertEquals(11, envelope.cipherTextWithTag.size - HuaweiCrypto.GCM_TAG_BYTES)
    }

    @Test
    fun `三个 TLV 缺一不可`() {
        val full = requireNotNull(HuaweiTlvCodec.parse(realFrame().tlvBytes))

        assertFalse(HuaweiEncryptedEnvelopeCodec.isEncrypted(full.filter { it.tag != 0x7d }))
        assertFalse(HuaweiEncryptedEnvelopeCodec.isEncrypted(full.filter { it.tag != 0x7e }))
        assertFalse(HuaweiEncryptedEnvelopeCodec.isEncrypted(full.filter { it.tag != 0x7c }))
        assertNull(HuaweiEncryptedEnvelopeCodec.of(full.filter { it.tag != 0x7d }))
    }

    // ------------------------------------------------------------------ ② 解密往返

    @Test
    fun `解密往返一致且命中 dataKey`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val plain = ByteArray(11) { (it * 7 + 3).toByte() }

        val outcome = HuaweiDataChannel.decrypt(encrypt(dataKey, plain, iv), dataKey, otherKey())

        val decrypted = outcome as HuaweiDecryptOutcome.Decrypted
        assertEquals(HuaweiDataChannel.KEY_DATA, decrypted.keyName)
        assertArrayEquals(plain, decrypted.plain)
    }

    @Test
    fun `tag 在尾部才解得开`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val plain = ByteArray(11) { it.toByte() }
        val envelope = encrypt(dataKey, plain, iv)
        val cipherText = envelope.cipherTextWithTag
        val tag = cipherText.copyOfRange(cipherText.size - 16, cipherText.size)
        val body = cipherText.copyOfRange(0, cipherText.size - 16)

        // ✅ 正常布局（tag 在**尾部**）⇒ 解得开，且布局就是 ct|tag
        val outcome = HuaweiDataChannel.decrypt(envelope, dataKey, otherKey())
        val decrypted = outcome as HuaweiDecryptOutcome.Decrypted
        assertEquals(
            "正常布局应是 ct|tag",
            HuaweiDecryptLayout.CIPHER_THEN_TAG,
            decrypted.layout,
        )
        assertArrayEquals(plain, decrypted.plain)

        // ⚠ 把 tag 挪到**头部** ⇒ GCM 的 tag 校验（比最后 16 字节）过不了 ⇒ **解不开**
        val tagFirst = HuaweiEncryptedEnvelope(envelope.algorithm, envelope.iv, tag + body)
        val headOutcome = HuaweiDataChannel.decrypt(tagFirst, dataKey, dataKey)

        assertTrue("tag 在头部必须解不开", headOutcome is HuaweiDecryptOutcome.Failed)
    }

    // ------------------------------------------------------------------ ③ 换密钥

    @Test
    fun `用 sessionKey 解 dataKey 加密的帧会失败`() {
        val dataKey = ByteArray(32) { it.toByte() }
        val sessionKey = otherKey()
        val iv = ByteArray(16) { (it + 5).toByte() }
        val plain = ByteArray(11) { it.toByte() }
        val envelope = encrypt(dataKey, plain, iv)

        // ⚠ 两个密钥都试过（dataKey 位置故意给错）⇒ 仍然解不开
        val outcome = HuaweiDataChannel.decrypt(envelope, otherKey(), sessionKey)

        assertTrue("两个密钥都不对 ⇒ 必须解不开", outcome is HuaweiDecryptOutcome.Failed)
    }

    @Test
    fun `只有 sessionKey 能解开时命中 sessionKey`() {
        val sessionKey = otherKey()
        val iv = ByteArray(16) { (it + 5).toByte() }
        val plain = ByteArray(11) { it.toByte() }
        val envelope = encrypt(sessionKey, plain, iv)

        // ⚠ dataKey 位置给的是**第三把**（肯定不对的）密钥 ⇒ 只有 sessionKey 能解开
        val outcome = HuaweiDataChannel.decrypt(envelope, thirdKey(), sessionKey)

        val decrypted = outcome as HuaweiDecryptOutcome.Decrypted
        assertEquals(HuaweiDataChannel.KEY_SESSION, decrypted.keyName)
        assertArrayEquals(plain, decrypted.plain)
    }

    // ------------------------------------------------------------------ ④ 未知算法

    @Test
    fun `未知算法不抛异常只放弃`() {
        val envelope = HuaweiEncryptedEnvelope(
            algorithm = 2,
            iv = ByteArray(16),
            cipherTextWithTag = ByteArray(27),
        )

        val outcome = HuaweiDataChannel.decrypt(envelope, ByteArray(32), otherKey())

        val unknown = outcome as HuaweiDecryptOutcome.UnknownAlgorithm
        assertEquals(2, unknown.algorithm)
    }

    @Test
    fun `IV 长度不对时解不开且不抛`() {
        val envelope = HuaweiEncryptedEnvelope(
            algorithm = 1,
            iv = ByteArray(12),
            cipherTextWithTag = ByteArray(27),
        )

        val outcome = HuaweiDataChannel.decrypt(envelope, ByteArray(32), otherKey())

        assertTrue(outcome is HuaweiDecryptOutcome.Failed)
    }

    // ------------------------------------------------------------------ ⑤ 普通帧

    @Test
    fun `不含加密 TLV 的普通帧不进解密路径`() {
        val tlvs = requireNotNull(
            HuaweiTlvCodec.parse(
                HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD)
                    .copyOfRange(2, 43),
            ),
        )

        assertFalse(HuaweiEncryptedEnvelopeCodec.isEncrypted(tlvs))
        assertNull(HuaweiEncryptedEnvelopeCodec.of(tlvs))
    }

    @Test
    fun `加密容器帧仍能被原有接口解开`() {
        // ⚠ 不破坏既有调用方（华为 CryptoChannel 也在用）
        val dataKey = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val plain = byteArrayOf(1, 2, 3)
        val encrypted = HuaweiCryptoChannel.encrypt(dataKey, 0x0107, plain, iv)

        assertArrayEquals(plain, HuaweiCryptoChannel.decrypt(dataKey, encrypted))
    }

    // ------------------------------------------------------------------ 辅助

    /** 真机实测的加密帧（命令字 `0x1f01`）。 */
    private fun realFrame(): HuaweiFrame = HuaweiFrame(
        command = 0x1f01,
        payload = HuaweiCaptureVectors.hex(HuaweiCaptureVectors.ENCRYPTED_1F01_RX_PAYLOAD),
        control = HuaweiFrameControl.SINGLE,
    )

    /** 用给定密钥造一个信封（**密文 ‖ tag**，tag 在尾部）。 */
    private fun encrypt(key: ByteArray, plain: ByteArray, iv: ByteArray): HuaweiEncryptedEnvelope =
        HuaweiEncryptedEnvelope(
            algorithm = 1,
            iv = iv,
            cipherTextWithTag = HuaweiCrypto.aesGcmEncrypt(key, iv, plain),
        )

    /** 一个**肯定不对**的密钥。 */
    private fun otherKey(): ByteArray = ByteArray(32) { (it + 1).toByte() }

    /** 另一把**肯定不对**的密钥（与 [otherKey] 也不同 ⇒ 用来占 dataKey 的位置）。 */
    private fun thirdKey(): ByteArray = ByteArray(32) { (it + 7).toByte() }
}
