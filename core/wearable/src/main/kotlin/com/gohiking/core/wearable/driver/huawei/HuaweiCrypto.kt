package com.gohiking.core.wearable.driver.huawei

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest

/**
 * **华为协议的密码学原语**（纯 Kotlin / 纯 JVM ⇒ 可 JVM 单测，**零 Android 依赖**）。
 *
 * 覆盖 HiChain 需要的四件套：SHA-256 / HMAC-SHA256 / HKDF-SHA256 / AES-GCM。
 *
 * ⚠ **AES-GCM 的 IV 长度取决于用途**：
 * - 华为的加密容器（TLV `0x7d`）给的是 **16 字节 IV**；
 * - **HiChain ISO 交换层**（step3 / step4）用的是 **12 字节 IV**（OpenHarmony `NONCE_SIZE`）。
 *
 * ⇒ 两者都支持：`javax.crypto` 的 `GCMParameterSpec(128, iv)` 两种长度都能用
 * （JVM 与 Android 的 Conscrypt 都支持）。
 *
 * ⚠ **密文长度 = 明文长度 + 16**（末尾 128 位 tag）；**IV 不拼进密文**。
 */
object HuaweiCrypto {

    /** GCM 的 tag 长度（位）。 */
    const val GCM_TAG_BITS: Int = 128

    /** GCM 的 tag 长度（字节）。 */
    const val GCM_TAG_BYTES: Int = GCM_TAG_BITS / 8

    /** AES 密钥长度（字节）—— 华为用 16 字节（AES-128）或 32 字节（AES-256）。 */
    const val AES_KEY_BYTES_128: Int = 16

    const val AES_KEY_BYTES_256: Int = 32

    /** SHA-256。 */
    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    /** HMAC-SHA256。 */
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * **HKDF-SHA256**（RFC 5869 标准）。
     *
     * - Extract：`PRK = HMAC(salt, IKM)`；
     * - Expand：`T(1) = HMAC(PRK, info ‖ 0x01)`（多轮时 `T(i) = HMAC(PRK, T(i-1) ‖ info ‖ i)`）。
     *
     * @param ikm 输入密钥材料。
     * @param salt 盐（**空数组**表示 `HKDF` 的「无盐」用法）。
     * @param info 上下文信息。
     * @param length 输出长度（字节）。
     */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int,
    ): ByteArray {
        require(length > 0) { "HKDF 输出长度必须为正：$length" }
        val prk = hmacSha256(salt, ikm)
        val output = ByteArray(length)
        var previous = ByteArray(0)
        var written = 0
        var counter = 1
        while (written < length) {
            previous = hmacSha256(prk, previous + info + byteArrayOf(counter.toByte()))
            val take = minOf(previous.size, length - written)
            previous.copyInto(output, written, 0, take)
            written += take
            counter += 1
        }
        return output
    }

    /**
     * **AES-GCM 加密**。
     *
     * @param key 密钥（16 或 32 字节）。
     * @param iv IV（**16 字节** = 华为的加密容器；**12 字节** = HiChain ISO 交换层）。
     * @param plaintext 明文。
     * @param aad 附加认证数据（华为的加密容器用 `null`；ISO 交换层用
     *   `"hichain_iso_exchange"` / `"hichain_iso_result"` / **二进制的 challenge**）。
     * @return **密文 + 16 字节 tag**（长度 = 明文长度 + 16；**IV 不拼进密文**）。
     */
    fun aesGcmEncrypt(
        key: ByteArray,
        iv: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        aad?.let { cipher.updateAAD(it) }
        return cipher.doFinal(plaintext)
    }

    /**
     * **AES-GCM 解密**。
     *
     * @param key 密钥（16 或 32 字节）。
     * @param iv IV（**16 字节** = 华为的加密容器；**12 字节** = HiChain ISO 交换层）。
     * @param ciphertextWithTag **密文 + 16 字节 tag**。
     * @param aad 附加认证数据（**必须与加密时完全一致** ⇒ 不一致 ⇒ tag 校验失败）。
     * @return 明文；**tag 校验失败（错密钥 / 被篡改 / aad 不对）⇒ 抛 [GeneralSecurityException]**。
     */
    @Throws(java.security.GeneralSecurityException::class)
    fun aesGcmDecrypt(
        key: ByteArray,
        iv: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        require(ciphertextWithTag.size >= GCM_TAG_BYTES) { "密文太短，装不下 GCM tag" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        aad?.let { cipher.updateAAD(it) }
        return cipher.doFinal(ciphertextWithTag)
    }
}
