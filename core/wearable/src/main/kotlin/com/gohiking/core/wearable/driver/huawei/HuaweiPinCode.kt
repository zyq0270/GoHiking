package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import timber.log.Timber

/**
 * **0x012C 取 pin code**（**用户不需要知道华为账号 ID** —— pin code 由手表回传）。
 *
 * ## 请求（**不加密**）
 *
 * ```
 * payload = 01 2C（命令字） | 01 00（TLV 0x01 空值）
 * ```
 *
 * ## 响应
 *
 * ```
 * TLV 0x01 = 密文
 * TLV 0x02 = IV
 * ```
 *
 * ## 解密
 *
 * - 密钥 = **客户端内置固定常量**（与账号无关）—— 按 0x0101 响应的 **authVersion** 选：
 *
 * | authVersion | 常量 |
 * |---|---|
 * | 1 或 4 | `DIGEST_SECRET_v1` |
 * | 2 | `DIGEST_SECRET_v2` |
 * | 其它 | `DIGEST_SECRET_v3` |
 *
 * - 算法：`encryptMethod == 0x01` ⇒ **AES/GCM/NoPadding**（IV = TLV 0x02 的 16 字节、`aad = null`）；
 *   否则 ⇒ **AES/CBC/PKCS5Padding**（IV = TLV 0x02 的 16 字节）。
 *
 * 解出的就是 **pin code 的字节**（ASCII）⇒ 后续 KDF 用 `SHA-256(ASCII(hex(ASCII(pinCode))))` 派生密钥。
 */
object HuaweiPinCode {

    /** 命令字：service `0x01` + command `0x2C`。 */
    const val COMMAND: Int = 0x012C

    /** `authVersion` = 1 或 4 ⇒ 用 v1。 */
    val DIGEST_SECRET_V1: ByteArray = byteArrayOf(
        0x70, 0xFB.toByte(), 0x6C, 0x24, 0x03, 0x5F, 0xDB.toByte(), 0x55,
        0x2F, 0x38, 0x89.toByte(), 0x8A.toByte(), 0xEE.toByte(), 0xDE.toByte(), 0x3F, 0x69,
    )

    /** `authVersion` = 2 ⇒ 用 v2。 */
    val DIGEST_SECRET_V2: ByteArray = byteArrayOf(
        0x93.toByte(), 0xAC.toByte(), 0xDE.toByte(), 0xF7.toByte(), 0x6A, 0xCB.toByte(), 0x09, 0x85.toByte(),
        0x7D, 0xBF.toByte(), 0xE5.toByte(), 0x26, 0x1A, 0xAB.toByte(), 0xCD.toByte(), 0x78,
    )

    /** 其它 `authVersion` ⇒ 用 v3。 */
    val DIGEST_SECRET_V3: ByteArray = byteArrayOf(
        0x9C.toByte(), 0x27, 0x63, 0xA9.toByte(), 0xCC.toByte(), 0xE1.toByte(), 0x34, 0x76,
        0x6D, 0xE3.toByte(), 0xFF.toByte(), 0x61, 0x18, 0x20, 0x05, 0x53,
    )

    /** `encryptMethod` = 1 ⇒ AES-GCM。 */
    const val ENCRYPT_METHOD_GCM: Int = 0x01

    /**
     * 请求帧（**真机口径**：TLV 0x01 空值、**不加密**）。
     */
    fun requestFrame(): HuaweiFrame = HuaweiFrame(
        command = COMMAND,
        payload = huaweiPayload(COMMAND, listOf(HuaweiTlv(0x01, ByteArray(0)))),
        control = HuaweiFrameControl.SINGLE,
    )

    /**
     * 按 `authVersion` 选内置密钥。
     */
    fun secretFor(authVersion: Int): ByteArray = when (authVersion) {
        1, 4 -> DIGEST_SECRET_V1
        2 -> DIGEST_SECRET_V2
        else -> DIGEST_SECRET_V3
    }

    /**
     * 解出 pin code。
     *
     * @param frame 0x012C 的响应帧。
     * @param authVersion 0x0101 响应里的 authVersion（决定用哪档内置密钥）。
     * @param encryptMethod 0x0101 响应里的 encryptMethod（1 = GCM，否则 CBC）。
     * @return pin code 字节（ASCII）。
     * @throws DeviceConnectionException 密文 / IV 缺失或解密失败。
     */
    fun decrypt(
        frame: HuaweiFrame,
        authVersion: Int,
        encryptMethod: Int,
    ): ByteArray {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x012C 响应 TLV 解析失败")
        val cipherText = HuaweiTlvCodec.find(tlvs, 0x01)?.value
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x012C 响应缺少密文")
        val iv = HuaweiTlvCodec.find(tlvs, 0x02)?.value
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x012C 响应缺少 IV")
        val secret = secretFor(authVersion)
        return try {
            if (encryptMethod == ENCRYPT_METHOD_GCM) {
                HuaweiCrypto.aesGcmDecrypt(secret, iv, cipherText)
            } else {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(secret, "AES"),
                    IvParameterSpec(iv),
                )
                cipher.doFinal(cipherText)
            }
        } catch (e: Exception) {
            Timber.w(e, "pin code 解密失败（authVersion=%d, encryptMethod=%d）", authVersion, encryptMethod)
            throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "pin code 解密失败")
        }
    }
}
