package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.GeneralSecurityException

/**
 * [HuaweiCrypto] —— **密码学原语**的已知答案向量（KAT）。
 *
 * - SHA-256 / HMAC-SHA256：标准；
 * - HKDF-SHA256：**RFC 5869 test case 1**；
 * - AES-GCM：**NIST SP800-38D test case 1**（96 位 IV）+ **16 字节 IV**（华为实际用法）+ 错密钥必须被 tag 拒绝。
 *
 * ⚠ **16 字节 IV 的向量由独立的 Python `cryptography` 实现生成**（不是拿 JVM 自己算的）
 * ⇒ 真的是「已知答案」而不是自证。
 */
class HuaweiCryptoTest {

    @Test
    fun `SHA-256 是标准值`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            HuaweiCrypto.sha256("abc".toByteArray(Charsets.UTF_8)).toHex(),
        )
    }

    @Test
    fun `HMAC-SHA256 是标准值`() {
        // RFC 4231 test case 1
        val key = ByteArray(20) { 0x0b }
        val data = "Hi There".toByteArray(Charsets.UTF_8)

        assertEquals(
            "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7",
            HuaweiCrypto.hmacSha256(key, data).toHex(),
        )
    }

    @Test
    fun `HKDF-SHA256 通过 RFC 5869 test case 1`() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")

        val okm = HuaweiCrypto.hkdfSha256(ikm, salt, info, 42)

        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.toHex(),
        )
    }

    @Test
    fun `HKDF 输出长度可变`() {
        val okm = HuaweiCrypto.hkdfSha256(
            ByteArray(22) { 0x0b },
            hex("000102030405060708090a0b0c"),
            hex("f0f1f2f3f4f5f6f7f8f9"),
            16,
        )

        assertEquals(16, okm.size)
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a",
            okm.toHex(),
        )
    }

    @Test
    fun `AES-GCM 通过 NIST SP800-38D test case 1`() {
        val key = ByteArray(16)
        val iv = ByteArray(12)
        val plaintext = ByteArray(16)

        val ciphertext = HuaweiCrypto.aesGcmEncrypt(key, iv, plaintext)

        assertEquals(
            "0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf",
            ciphertext.toHex(),
        )
        assertArrayEquals(plaintext, HuaweiCrypto.aesGcmDecrypt(key, iv, ciphertext))
    }

    @Test
    fun `AES-GCM 支持 16 字节 IV`() {
        // ⚠ 华为的加密容器（TLV 0x7d）给的就是 **16 字节 IV**（不是 12）
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val plaintext = byteArrayOf(0x01, 0x02, 0x03) + "hello-world".toByteArray(Charsets.UTF_8)

        val ciphertext = HuaweiCrypto.aesGcmEncrypt(key, iv, plaintext)

        // ⚠ 向量由**独立的 Python cryptography 实现**生成（不是 JVM 自证）
        assertEquals(
            "c49cf4de18de48e7fb6facf0cd4bb49212d11b5cb18e8c63dfcc226b0a79",
            ciphertext.toHex(),
        )
        assertEquals(plaintext.size + 16, ciphertext.size)
        assertArrayEquals(plaintext, HuaweiCrypto.aesGcmDecrypt(key, iv, ciphertext))
    }

    @Test
    fun `AES-GCM 错密钥被 tag 校验拒绝`() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val ciphertext = HuaweiCrypto.aesGcmEncrypt(key, iv, "payload".toByteArray(Charsets.UTF_8))

        try {
            HuaweiCrypto.aesGcmDecrypt(ByteArray(16), iv, ciphertext)
            fail("错密钥竟然解密成功（GCM 实现可疑）")
        } catch (e: GeneralSecurityException) {
            assertTrue(true)
        }
    }

    @Test
    fun `AES-GCM 密文被篡改时被拒绝`() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it + 16).toByte() }
        val ciphertext = HuaweiCrypto.aesGcmEncrypt(key, iv, "payload".toByteArray(Charsets.UTF_8))
        val tampered = ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }

        try {
            HuaweiCrypto.aesGcmDecrypt(key, iv, tampered)
            fail("被篡改的密文竟然解密成功")
        } catch (e: GeneralSecurityException) {
            assertTrue(true)
        }
    }

    @Test
    fun `AES-GCM 密文长度是明文加 16 字节 tag`() {
        val key = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }

        assertEquals(21, HuaweiCrypto.aesGcmEncrypt(key, iv, ByteArray(5)).size)
        assertEquals(16, HuaweiCrypto.aesGcmEncrypt(key, iv, ByteArray(0)).size)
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
}
