package com.gohiking.core.wearable.driver.huawei

/**
 * **华为业务数据通道的加密信封**与**解密**（**华为专有 ⇒ 不放通用层**）。
 *
 * ## 信封结构（真机实测 2026-11-18，手表主动推的帧，命令字 `0x1f01`）
 *
 * ```
 * 命令字 1f01 | TLV 0x7c: 01 01         （1 字节 = 算法，1 = AES-GCM）
 *            | TLV 0x7d: 10 <16 字节>   （IV，**16 字节**）
 *            | TLV 0x7e: 1b <27 字节>   （密文 ‖ GCM tag；27 = 11 字节 ct + 16 字节 tag）
 * ```
 *
 * ⇒ 明文只有 **11 字节**。
 *
 * ## 密码学约定（OpenHarmony `device_auth` + 华为协议规格）
 *
 * - 算法 = **AES-256-GCM**（密钥 32 字节），**IV 16 字节**（华为的 GCM 用 16 字节，
 *   不是常见的 12 字节），**`aad = null`**；
 * - 输出布局 = **ciphertext ‖ tag**（**tag 在尾部**，16 字节）；
 * - 业务通道的密钥 = **`dataKey`**（= returnKey）；`sessionKey` 是 ISO 握手层用的
 *   ⇒ **先用 `dataKey` 解，解不开再试 `sessionKey`**（命中哪个记进日志）。
 *
 * ⚠ **不重复造轮子**：[HuaweiCrypto.aesGcmDecrypt] 已经是「**ct‖tag 输入**、
 * **16 字节 IV**、**tag 在尾部**、`aad` 可选」的约定 ⇒ **直接用**，不改它、
 * 也不另写一份 GCM。
 */
object HuaweiDataChannel {

    /** 密钥名：**业务通道**的 `dataKey`（= returnKey）—— **首选**。 */
    const val KEY_DATA: String = "dataKey"

    /** 密钥名：ISO 握手层用的 `sessionKey` —— **兜底**（`dataKey` 解不开时才试）。 */
    const val KEY_SESSION: String = "sessionKey"

    /** 算法：1 = AES-GCM。 */
    const val ALGORITHM_GCM: Int = HuaweiCryptoChannel.ALGORITHM_GCM

    /** IV 长度（字节）—— **16**（华为的 GCM，不是常见的 12）。 */
    const val IV_BYTES: Int = HuaweiCryptoChannel.IV_BYTES

    /**
     * 解一个信封（**先 `dataKey`，再 `sessionKey`**）。
     *
     * ⚠ **不抛异常**：未知算法 / 长度不对 / 两个密钥都解不开 ⇒ 一律用返回值表达
     * （[HuaweiDecryptOutcome]）⇒ **调用方只记日志、放弃这一帧**。
     *
     * ## 布局：**只有一种**（密文‖tag，tag 在**尾部**）
     *
     * ⚠ 这是 **JCE 的 GCM 约定**（`doFinal` 收到的**最后 16 字节**就是 tag）
     * ⇒ **tag 在头部的帧解不开**（**故意如此**：布局错了就该失败，不该被"凑巧"解出）。
     *
     * @param envelope 加密信封。
     * @param dataKey 业务通道密钥（`dataKey`）。
     * @param sessionKey ISO 会话密钥（`sessionKey`）—— 兜底。
     */
    fun decrypt(
        envelope: HuaweiEncryptedEnvelope,
        dataKey: ByteArray,
        sessionKey: ByteArray,
    ): HuaweiDecryptOutcome {
        if (envelope.algorithm != ALGORITHM_GCM) {
            // ⚠ 未知算法 ⇒ **放弃**（不猜、不崩）
            return HuaweiDecryptOutcome.UnknownAlgorithm(envelope.algorithm)
        }
        if (envelope.iv.size != IV_BYTES) {
            return HuaweiDecryptOutcome.Failed("IV 长度不是 $IV_BYTES：${envelope.iv.size}")
        }
        if (envelope.cipherTextWithTag.size < HuaweiCrypto.GCM_TAG_BYTES) {
            return HuaweiDecryptOutcome.Failed("密文太短（${envelope.cipherTextWithTag.size} 字节）")
        }
        for ((name, key) in listOf(KEY_DATA to dataKey, KEY_SESSION to sessionKey)) {
            val plain = try {
                // ⚠ **输入是 ct‖tag 整体**（GCM 的 tag 校验就是比**最后 16 字节**）
                HuaweiCrypto.aesGcmDecrypt(key, envelope.iv, envelope.cipherTextWithTag)
            } catch (e: Exception) {
                // tag 校验失败（错密钥 / 被篡改 / aad 不对）⇒ 换下一个密钥
                null
            }
            if (plain != null) {
                return HuaweiDecryptOutcome.Decrypted(
                    plain = plain,
                    keyName = name,
                    layout = HuaweiDecryptLayout.CIPHER_THEN_TAG,
                )
            }
        }
        return HuaweiDecryptOutcome.Failed("$KEY_DATA / $KEY_SESSION 都解不开")
    }
}

/**
 * **加密信封**（业务数据通道的一帧密文）。
 *
 * @property algorithm 加密算法（**1 = AES-GCM**；其它值 ⇒ 未知算法 ⇒ 放弃）。
 * @property iv IV（**16 字节**）。
 * @property cipherTextWithTag **密文 ‖ tag**（**tag 在尾部**，16 字节）。
 */
data class HuaweiEncryptedEnvelope(
    val algorithm: Int,
    val iv: ByteArray,
    val cipherTextWithTag: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiEncryptedEnvelope) return false
        return algorithm == other.algorithm &&
            iv.contentEquals(other.iv) &&
            cipherTextWithTag.contentEquals(other.cipherTextWithTag)
    }

    override fun hashCode(): Int {
        var result = algorithm
        result = 31 * result + iv.contentHashCode()
        result = 31 * result + cipherTextWithTag.contentHashCode()
        return result
    }
}

/**
 * **信封解析**（TLV 载荷 → [HuaweiEncryptedEnvelope]）。
 *
 * ⚠ **三个 TLV 必须同时存在**（`0x7c` / `0x7d` / `0x7e`）才算加密帧 ——
 * 少一个 ⇒ **不是加密帧** ⇒ 走原来的明文路径。
 */
object HuaweiEncryptedEnvelopeCodec {

    /**
     * 解析一帧的 TLV 载荷（**去掉命令字之后的部分**）。
     *
     * @return 信封；**不是加密帧 / TLV 解析不了 ⇒ null**。
     */
    fun parse(tlvBytes: ByteArray): HuaweiEncryptedEnvelope? {
        // ⚠ **必须用块体**（表达式体里不许 `return`）—— 语义与原来完全一致。
        val tlvs = HuaweiTlvCodec.parse(tlvBytes) ?: return null
        return of(tlvs)
    }

    /**
     * 从**已解析**的 TLV 列表取信封（**三个 TLV 必须齐全**）。
     *
     * @return 信封；**少一个 ⇒ null**（不是加密帧）。
     */
    fun of(tlvs: List<HuaweiTlv>): HuaweiEncryptedEnvelope? {
        val algorithm = HuaweiTlvCodec.findUInt(tlvs, HuaweiCryptoChannel.TAG_ALGORITHM)?.toInt() ?: return null
        val iv = HuaweiTlvCodec.find(tlvs, HuaweiCryptoChannel.TAG_IV)?.value ?: return null
        val cipherText = HuaweiTlvCodec.find(tlvs, HuaweiCryptoChannel.TAG_CIPHERTEXT)?.value ?: return null
        return HuaweiEncryptedEnvelope(
            algorithm = algorithm,
            iv = iv,
            cipherTextWithTag = cipherText,
        )
    }

    /** 这一帧是不是加密帧（**三个 TLV 同时存在**）。 */
    fun isEncrypted(tlvs: List<HuaweiTlv>): Boolean =
        tlvs.any { it.tag == HuaweiCryptoChannel.TAG_ALGORITHM } &&
            tlvs.any { it.tag == HuaweiCryptoChannel.TAG_IV } &&
            tlvs.any { it.tag == HuaweiCryptoChannel.TAG_CIPHERTEXT }
}

/**
 * **解密结果**（**不抛异常** ⇒ 调用方只记日志 / 放弃这一帧）。
 */
sealed interface HuaweiDecryptOutcome {

    /** 解开了。 */
    data class Decrypted(
        /** 明文（**业务载荷**）。 */
        val plain: ByteArray,
        /** **哪个密钥解开的**（`dataKey` / `sessionKey`）—— 诊断用。 */
        val keyName: String,
        /** **布局**（tag 在尾部还是头部）—— 诊断用（规格是 tag 在尾部）。 */
        val layout: HuaweiDecryptLayout,
    ) : HuaweiDecryptOutcome {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Decrypted) return false
            return keyName == other.keyName &&
                layout == other.layout &&
                plain.contentEquals(other.plain)
        }

        override fun hashCode(): Int {
            var result = keyName.hashCode()
            result = 31 * result + layout.hashCode()
            result = 31 * result + plain.contentHashCode()
            return result
        }
    }

    /** **未知算法**（`algorithm != 1`）⇒ 放弃解密。 */
    data class UnknownAlgorithm(val algorithm: Int) : HuaweiDecryptOutcome

    /** 解不开（两个密钥都试过了 / 长度不对）。 */
    data class Failed(val reason: String) : HuaweiDecryptOutcome
}

/**
 * **密文的布局**（tag 在尾部还是头部）。
 *
 * ⚠ **当前只有一种**（[CIPHER_THEN_TAG]）—— 这是 **JCE 的 GCM 约定**，
 * 也是**规格约定**（华为的加密容器是 `密文 ‖ tag`）。
 * ⇒ 保留这个枚举是为了**日志里写明布局**（真机跑一轮就一目了然）。
 */
enum class HuaweiDecryptLayout(val wire: String) {
    /** **密文 ‖ tag**（tag 在尾部）—— 唯一支持的布局。 */
    CIPHER_THEN_TAG("ct|tag"),
    ;
}
