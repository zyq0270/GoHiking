package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException

/**
 * **HiChain 派生出的密钥材料**（纯数据）。
 *
 * ```
 * key        = SHA-256( ASCII( hex( ASCII(pinCode) ) ) )
 * psk        = HMAC-SHA256( key, seed )
 * message    = randPeer || randSelf || authIdPeer || authIdSelf
 * token      = HMAC-SHA256( psk, message )
 * sessionKey = HKDF-SHA256( psk,      salt = randSelf||randPeer, info = "hichain_iso_session_key", 32 )
 * dataKey    = HKDF-SHA256( sessionKey, salt = randSelf||randPeer, info = "hichain_return_key",     32 )
 * ```
 *
 * ⚠ **规格里 `message` 的拼接顺序有两处不一致**（`randPeer||randSelf` 与 `randSelf||randPeer`）
 * ⇒ 派生时**两种顺序都算一遍，取能对上 token 的那个**（[derive] 里的 `expectedToken`）。
 * **不要硬猜** —— 真机上 token 校验通过的那一种即为正确顺序。
 */
data class HuaweiSessionKeys(
    /** `SHA-256(ASCII(hex(ASCII(pinCode))))`。 */
    val key: ByteArray,
    /** `HMAC-SHA256(key, seed)`。 */
    val psk: ByteArray,
    /** `HMAC-SHA256(psk, message)`（**与 step1 响应的 token 逐字节相同** ⇒ 链的自检）。 */
    val token: ByteArray,
    /** `HKDF(psk, salt, "hichain_iso_session_key", 32)`。 */
    val sessionKey: ByteArray,
    /** `HKDF(sessionKey, salt, "hichain_return_key", 32)` —— **加密数据通道的密钥**。 */
    val dataKey: ByteArray,
    /** 命中的 `message` 拼接顺序（供诊断）。 */
    val messageOrder: HuaweiMessageOrder,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiSessionKeys) return false
        return key.contentEquals(other.key) &&
            psk.contentEquals(other.psk) &&
            token.contentEquals(other.token) &&
            sessionKey.contentEquals(other.sessionKey) &&
            dataKey.contentEquals(other.dataKey) &&
            messageOrder == other.messageOrder
    }

    override fun hashCode(): Int {
        var result = key.contentHashCode()
        result = 31 * result + psk.contentHashCode()
        result = 31 * result + token.contentHashCode()
        result = 31 * result + sessionKey.contentHashCode()
        result = 31 * result + dataKey.contentHashCode()
        result = 31 * result + messageOrder.hashCode()
        return result
    }

    companion object {

        /** HKDF 的 info（**两个不同的字符串** ⇒ 两个不同的密钥）。 */
        const val INFO_SESSION_KEY: String = "hichain_iso_session_key"

        const val INFO_RETURN_KEY: String = "hichain_return_key"

        /** 派生出的密钥长度（字节）。 */
        const val KEY_BYTES: Int = 32

        /**
         * 派生密钥链。
         *
         * @param pinCode 手表回传的 pin code（**ASCII 字节**）。
         * @param seed step1 请求里的 `seed`（32 B）。
         * @param randSelf 本机随机盐（16 B，= step1 请求里的 `isoSalt`）。
         * @param randPeer 表侧随机盐（16 B，= step1 响应里的 `isoSalt`）。
         * @param authIdSelf 本机 authId（**ASCII 字节**）。
         * @param authIdPeer 表侧 authId（**ASCII 字节**）。
         * @param expectedToken step1 响应里的 token（**用来定 message 顺序**）。
         *   `null` = 不校验（直接用规格的第一种顺序）。
         * @throws DeviceConnectionException 给定 `expectedToken` 时**两种顺序都对不上**
         *   ⇒ 派生链错了（**不猜、不改期望值** ⇒ 直接失败）。
         */
        fun derive(
            pinCode: ByteArray,
            seed: ByteArray,
            randSelf: ByteArray,
            randPeer: ByteArray,
            authIdSelf: ByteArray,
            authIdPeer: ByteArray,
            expectedToken: ByteArray?,
        ): HuaweiSessionKeys {
            // key = SHA-256( ASCII( hex( ASCII(pinCode) ) ) )
            val pinHex = pinCode.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
            val key = HuaweiCrypto.sha256(pinHex.toByteArray(Charsets.US_ASCII))
            val psk = HuaweiCrypto.hmacSha256(key, seed)

            var matched: Pair<HuaweiMessageOrder, ByteArray>? = null
            for (order in HuaweiMessageOrder.entries) {
                val token = HuaweiCrypto.hmacSha256(psk, order.buildMessage(randPeer, randSelf, authIdPeer, authIdSelf))
                if (expectedToken == null) {
                    matched = order to token
                    break
                }
                if (token.contentEquals(expectedToken)) {
                    matched = order to token
                    break
                }
            }
            if (matched == null) {
                throw DeviceConnectionException(
                    DeviceReason.DEVICE_NOT_POWERED,
                    "HiChain token 校验失败（message 顺序都对不上 ⇒ 派生链或协议理解有误）",
                )
            }
            val (order, token) = matched

            val salt = randSelf + randPeer
            val sessionKey = HuaweiCrypto.hkdfSha256(psk, salt, INFO_SESSION_KEY.toByteArray(Charsets.US_ASCII), KEY_BYTES)
            val dataKey = HuaweiCrypto.hkdfSha256(
                sessionKey,
                salt,
                INFO_RETURN_KEY.toByteArray(Charsets.US_ASCII),
                KEY_BYTES,
            )
            return HuaweiSessionKeys(
                key = key,
                psk = psk,
                token = token,
                sessionKey = sessionKey,
                dataKey = dataKey,
                messageOrder = order,
            )
        }

        /**
         * **KDF 链的第二个自检**：`returnCodeMac` 必须 == `HMAC-SHA256(psk, 00 00 00 00)`。
         */
        fun checkReturnCodeMac(psk: ByteArray, returnCodeMac: ByteArray): Boolean =
            HuaweiCrypto.hmacSha256(psk, byteArrayOf(0, 0, 0, 0)).contentEquals(returnCodeMac)
    }
}

/**
 * `message` 的**拼接顺序**（规格里有两处不一致 ⇒ 两种都试）。
 */
enum class HuaweiMessageOrder {
    /** 规格 §8 正文：`randPeer || randSelf || authIdPeer || authIdSelf`。 */
    PEER_SELF,

    /** 规格另一处提到的：`randSelf || randPeer || authIdPeer || authIdSelf`。 */
    SELF_PEER,
    ;

    /** 拼出 `message`。 */
    fun buildMessage(
        randPeer: ByteArray,
        randSelf: ByteArray,
        authIdPeer: ByteArray,
        authIdSelf: ByteArray,
    ): ByteArray = when (this) {
        PEER_SELF -> randPeer + randSelf + authIdPeer + authIdSelf
        SELF_PEER -> randSelf + randPeer + authIdPeer + authIdSelf
    }
}
