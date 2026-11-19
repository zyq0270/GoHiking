package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException

/**
 * **加密数据通道**（0x0107 起命令载荷不再是明文 TLV，而是加密容器）。
 *
 * ```
 * TLV 0x7c = 1 字节，加密算法（1 = AES-GCM）
 * TLV 0x7d = **16 字节**，IV
 * TLV 0x7e = 密文（含 AES-GCM 的 16 字节 tag）
 * ```
 *
 * ⚠ **`0x7e` 的布局 = 密文 ‖ tag**（**tag 在尾部**）—— 真机实测（2026-11-18）：
 * `0x7e` 长度 27 = 11 字节密文 + 16 字节 tag。
 *
 * - 密钥 = `dataKey`（[HuaweiSessionKeys]）；
 * - 算法 = **AES/GCM/NoPadding**，IV = TLV 0x7d 的 16 字节，`aad = null`；
 * - 解密后得到**明文 TLV**，再按 TLV 规则解析。
 *
 * ⚠ **本批次只提供「加解密一帧」的能力，不接进会话**（D2b 接）。
 * ⇒ **收帧路径上的解密**（含「先 `dataKey`、再 `sessionKey`」的兜底）见 [HuaweiDataChannel]。
 */
object HuaweiCryptoChannel {

    /** TLV：加密算法。 */
    const val TAG_ALGORITHM: Int = 0x7c

    /** TLV：IV（16 字节）。 */
    const val TAG_IV: Int = 0x7d

    /** TLV：密文（含 16 字节 GCM tag）。 */
    const val TAG_CIPHERTEXT: Int = 0x7e

    /** 算法：1 = AES-GCM。 */
    const val ALGORITHM_GCM: Int = 0x01

    /** IV 长度（字节）—— **16**，不是常见的 12。 */
    const val IV_BYTES: Int = 16

    /**
     * 把明文 TLV 装进加密容器（**生成一帧**）。
     *
     * @param dataKey 数据密钥（`dataKey`）。
     * @param command 命令字（`serviceId << 8 | commandId`）。
     * @param plainTlvPayload **明文 TLV** 字节。
     * @param iv 16 字节 IV。
     */
    fun encrypt(
        dataKey: ByteArray,
        command: Int,
        plainTlvPayload: ByteArray,
        iv: ByteArray,
    ): HuaweiFrame {
        require(iv.size == IV_BYTES) { "IV 必须是 $IV_BYTES 字节：${iv.size}" }
        val cipherText = HuaweiCrypto.aesGcmEncrypt(dataKey, iv, plainTlvPayload)
        val tlvs = listOf(
            HuaweiTlv(TAG_ALGORITHM, byteArrayOf(ALGORITHM_GCM.toByte())),
            HuaweiTlv(TAG_IV, iv),
            HuaweiTlv(TAG_CIPHERTEXT, cipherText),
        )
        val body = HuaweiTlvCodec.build(tlvs)
        val payload = ByteArray(2 + body.size)
        payload[0] = ((command shr 8) and 0xFF).toByte()
        payload[1] = (command and 0xFF).toByte()
        body.copyInto(payload, 2)
        return HuaweiFrame(
            command = command,
            payload = payload,
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /**
     * **解密一帧**（⇒ 明文 TLV 字节）。
     *
     * ⚠ **只认 `dataKey`** —— 业务通道**先 `dataKey`、再 `sessionKey`** 的完整流程见
     * [HuaweiDataChannel.decrypt]（本函数保持原样，**不破坏既有调用方**）。
     *
     * @param dataKey 数据密钥。
     * @param frame 加密容器帧。
     * @return 明文 TLV 字节；**不是加密容器 / tag 校验失败 ⇒ null**。
     */
    fun decrypt(dataKey: ByteArray, frame: HuaweiFrame): ByteArray? {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes) ?: return null
        val envelope = HuaweiEncryptedEnvelopeCodec.of(tlvs) ?: return null
        if (envelope.algorithm != ALGORITHM_GCM) return null
        if (envelope.iv.size != IV_BYTES) return null
        return try {
            // ⚠ **输入是 ct‖tag 整体**（tag 在**尾部**，16 字节）
            HuaweiCrypto.aesGcmDecrypt(dataKey, envelope.iv, envelope.cipherTextWithTag)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 解密一帧并**要求成功**（失败 ⇒ 抛异常）。
     */
    fun decryptOrThrow(dataKey: ByteArray, frame: HuaweiFrame): ByteArray =
        decrypt(dataKey, frame)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "加密帧解密失败")
}
