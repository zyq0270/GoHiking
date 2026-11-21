package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [HuaweiPinCode] —— **0x012C** 的已知答案向量（KAT）。
 *
 * ⚠ **抓包里没有 0x012C 帧**（`inventory.json` 明确：pin code 机制是
 * 「L1（源码）+ L2（**本次抓包无 0x012C 帧**）」）⇒ **pin code 的真实值不可得**。
 *
 * ⇒ 本文件的向量是**独立生成**的：密文由**另一套实现**（Python `cryptography`）算出，
 * **不是拿本项目的加密函数自己加密再自己解密**（那是自证，证明不了算法对）。
 */
class HuaweiPinCodeTest {

    @Test
    fun `三档内置密钥的选型`() {
        assertArrayEquals(HuaweiPinCode.DIGEST_SECRET_V1, HuaweiPinCode.secretFor(1))
        assertArrayEquals(HuaweiPinCode.DIGEST_SECRET_V1, HuaweiPinCode.secretFor(4))
        assertArrayEquals(HuaweiPinCode.DIGEST_SECRET_V2, HuaweiPinCode.secretFor(2))
        assertArrayEquals(HuaweiPinCode.DIGEST_SECRET_V3, HuaweiPinCode.secretFor(3))
        assertArrayEquals(HuaweiPinCode.DIGEST_SECRET_V3, HuaweiPinCode.secretFor(99))
    }

    @Test
    fun `内置密钥的字节与规格一致`() {
        assertEquals("70fb6c24035fdb552f38898aeede3f69", HuaweiPinCode.DIGEST_SECRET_V1.toHex())
        assertEquals("93acdef76acb09857dbfe5261aabcd78", HuaweiPinCode.DIGEST_SECRET_V2.toHex())
        assertEquals("9c2763a9cce134766de3ff6118200553", HuaweiPinCode.DIGEST_SECRET_V3.toHex())
    }

    @Test
    fun `请求帧是一个空值 TLV`() {
        val frame = HuaweiPinCode.requestFrame()

        assertEquals(0x012C, frame.command)
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertEquals(1, tlvs.size)
        assertEquals(0x01, tlvs[0].tag)
        assertEquals(0, tlvs[0].value.size)
    }

    @Test
    fun `GCM 分支解出 pin code 独立向量`() {
        // ⚠ 独立向量（Python `cryptography` 算的）：key = DIGEST_SECRET_v1、
        //   IV = 101112…1f（16 字节）、明文 = "123456"、aad = null
        val pinCode = HuaweiPinCode.decrypt(
            frame = responseFrame(
                cipherText = HuaweiCaptureVectors.hex(GCM_CIPHER_AND_TAG),
                iv = HuaweiCaptureVectors.hex(IV_HEX),
            ),
            authVersion = 1,
            encryptMethod = HuaweiPinCode.ENCRYPT_METHOD_GCM,
        )

        assertArrayEquals("123456".toByteArray(Charsets.US_ASCII), pinCode)
    }

    @Test
    fun `CBC 分支解出 pin code 独立向量`() {
        // ⚠ 独立向量（Python `cryptography` 算的）：AES/CBC/PKCS5Padding
        val pinCode = HuaweiPinCode.decrypt(
            frame = responseFrame(
                cipherText = HuaweiCaptureVectors.hex(CBC_CIPHER),
                iv = HuaweiCaptureVectors.hex(IV_HEX),
            ),
            authVersion = 1,
            encryptMethod = 0,
        )

        assertArrayEquals("123456".toByteArray(Charsets.US_ASCII), pinCode)
    }

    @Test
    fun `用错密钥档位时解不出`() {
        try {
            HuaweiPinCode.decrypt(
                frame = responseFrame(
                    cipherText = HuaweiCaptureVectors.hex(GCM_CIPHER_AND_TAG),
                    iv = HuaweiCaptureVectors.hex(IV_HEX),
                ),
                // ⚠ 用 v2 密钥 ⇒ GCM tag 校验必然失败
                authVersion = 2,
                encryptMethod = HuaweiPinCode.ENCRYPT_METHOD_GCM,
            )
            fail("错密钥必须解不出")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
        }
    }

    @Test
    fun `响应缺 IV 时按设备没在工作处理`() {
        try {
            HuaweiPinCode.decrypt(
                frame = HuaweiFrame(
                    command = 0x012C,
                    payload = byteArrayOf(0x01, 0x2C) +
                        HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(1, 2, 3)))),
                    control = HuaweiFrameControl.SINGLE,
                ),
                authVersion = 1,
                encryptMethod = HuaweiPinCode.ENCRYPT_METHOD_GCM,
            )
            fail("缺 IV 必须抛异常")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
        }
    }

    @Test
    fun `CBC 分支可以往返`() {
        // 补一条「本项目的加密器」也能配 CBC 的往返（自洽性；**算法正确性由独立向量保证**）
        val pinCode = "654321".toByteArray(Charsets.US_ASCII)
        val iv = HuaweiCaptureVectors.hex(IV_HEX)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(HuaweiPinCode.DIGEST_SECRET_V1, "AES"), IvParameterSpec(iv))
        val cipherText = cipher.doFinal(pinCode)

        val decrypted = HuaweiPinCode.decrypt(
            frame = responseFrame(cipherText, iv),
            authVersion = 1,
            encryptMethod = 0,
        )

        assertArrayEquals(pinCode, decrypted)
    }

    private fun responseFrame(cipherText: ByteArray, iv: ByteArray) = HuaweiFrame(
        command = 0x012C,
        payload = byteArrayOf(0x01, 0x2C) + HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x01, cipherText),
                HuaweiTlv(0x02, iv),
            ),
        ),
        control = HuaweiFrameControl.SINGLE,
    )

    private companion object {
        /** 16 字节 IV（独立向量用）。 */
        const val IV_HEX = "101112131415161718191a1b1c1d1e1f"

        /** AES-GCM 密文 + 16 字节 tag（**Python `cryptography` 独立生成**）。 */
        const val GCM_CIPHER_AND_TAG = "2b2276e6a0ec6727afffcdd211b1f8b910a0ea114b13"

        /** AES-CBC/PKCS5 密文（**Python `cryptography` 独立生成**）。 */
        const val CBC_CIPHER = "c1ea1890b25e087e28f04fd813829dec"
    }
}
