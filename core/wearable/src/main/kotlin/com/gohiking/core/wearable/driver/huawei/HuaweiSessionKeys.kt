package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException

/**
 * **HiChain 派生出的密钥材料**（纯数据）。
 *
 * ```
 * key        = SHA-256( ASCII( hex( ASCII(pinCode) ) ) )      // op=0x01（首配）
 * psk        = HMAC-SHA256( key, seed )
 * message    = randPeer || randSelf || authIdPeer || authIdSelf
 * token      = HMAC-SHA256( psk, message )
 * sessionKey = HKDF-SHA256( psk,      salt = randSelf||randPeer, info = "hichain_iso_session_key", 32 )
 * dataKey    = HKDF-SHA256( sessionKey, salt = randSelf||randPeer, info = "hichain_return_key",     32 )
 * ```
 *
 * ## ⚠ op=0x02（认证）的派生链**只有 psk 那一层不同**
 *
 * ```
 * key        = authCode                              // ★ 首配 step3 产出的 32 字节长期密钥
 * psk        = HMAC-SHA256( authCode, seed )         // ★ 不是 SHA256(pin) 那一套
 * sessionKey = HKDF-SHA256( psk,      salt = randSelf||randPeer, info = "hichain_iso_session_key", 32 )
 * dataKey    = HKDF-SHA256( sessionKey, salt = randSelf||randPeer, info = "hichain_return_key",     32 )
 * ```
 *
 * ⚠ **规格里 `message` 的拼接顺序有两处不一致**（`randPeer||randSelf` 与 `randSelf||randPeer`）
 * ⇒ 派生时**两种顺序都算一遍，取能对上 token 的那个**（[derive] 里的 `expectedToken`）。
 * **不要硬猜** —— 真机上 token 校验通过的那一种即为正确顺序。
 */
data class HuaweiSessionKeys(
    /** `SHA-256(ASCII(hex(ASCII(pinCode))))`；op=0x02 时 = **authCode**。 */
    val key: ByteArray,
    /** `HMAC-SHA256(key, seed)`。 */
    val psk: ByteArray,
    /** `HMAC-SHA256(psk, message)`（**与 step1 响应的 token 逐字节相同** ⇒ 链的自检）。 */
    val token: ByteArray,
    /**
     * **客户端视角**的 token（step2 请求要发的是**它**，**不是** [token]）。
     *
     * ⚠⚠ **服务端与客户端算的是两个不同的 token**（真机抓包 + native 函数名
     * `IsoServerGenRandomAndToken` / `IsoClientCheckAndGenToken` 证实）：
     * 两边**各自按「自己=self、对端=peer」的视角**拼 `message` ⇒ 值必然不同。
     */
    val clientToken: ByteArray,
    /** 客户端视角的 token 候选（按可能性排序；step2 报错时逐个重试）。 */
    val clientTokenCandidates: List<ByteArray>,
    /** `HKDF(psk, salt, "hichain_iso_session_key", 32)`。 */
    val sessionKey: ByteArray,
    /** `HKDF(sessionKey, salt, "hichain_return_key", 32)` —— **加密数据通道的密钥**。 */
    val dataKey: ByteArray,
    /** 命中的 `message` 拼接顺序（供诊断）。 */
    val messageOrder: HuaweiMessageOrder,
    /**
     * **authCode**（op=0x01 首配 step3 产出的 32 字节**长期密钥**）。
     *
     * ⚠ **op=0x02 的 PSK = `HMAC-SHA256(authCode, seed)`**（它充当「PSK 别名」）。
     * ⚠ **op=0x01 那一轮没有 authCode** ⇒ `null`。
     */
    val authCode: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiSessionKeys) return false
        return key.contentEquals(other.key) &&
            psk.contentEquals(other.psk) &&
            token.contentEquals(other.token) &&
            clientToken.contentEquals(other.clientToken) &&
            clientTokenCandidates.size == other.clientTokenCandidates.size &&
            clientTokenCandidates.indices.all {
                clientTokenCandidates[it].contentEquals(other.clientTokenCandidates[it]) } &&
            sessionKey.contentEquals(other.sessionKey) &&
            dataKey.contentEquals(other.dataKey) &&
            messageOrder == other.messageOrder &&
            (authCode?.contentEquals(other.authCode) ?: (other.authCode == null))
    }

    override fun hashCode(): Int {
        var result = key.contentHashCode()
        result = 31 * result + psk.contentHashCode()
        result = 31 * result + token.contentHashCode()
        result = 31 * result + clientToken.contentHashCode()
        result = 31 * result + clientTokenCandidates.size
        result = 31 * result + sessionKey.contentHashCode()
        result = 31 * result + dataKey.contentHashCode()
        result = 31 * result + messageOrder.hashCode()
        result = 31 * result + (authCode?.contentHashCode() ?: 0)
        return result
    }

    companion object {

        /** HKDF 的 info（**两个不同的字符串** ⇒ 两个不同的密钥）。 */
        const val INFO_SESSION_KEY: String = "hichain_iso_session_key"

        const val INFO_RETURN_KEY: String = "hichain_return_key"

        /** 派生出的密钥长度（字节）。 */
        const val KEY_BYTES: Int = 32

        /**
         * `returnCodeMac` 的长度（字节）—— **必须是完整的 32 字节**（64 个大写 hex）。
         *
         * ⚠ **不能截断**：截断后的值也能「看起来对」但表侧一定不认。
         */
        const val RETURN_CODE_MAC_BYTES: Int = 32

        /**
         * 派生密钥链（**op=0x01 首配**：PSK 来自 pin code）。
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
            // key = SHA-256( ASCII( hex( pinCode ) ) )
            //
            // ⚠ **pin 是每会话随机的 3 个二进制字节**（真机实测：两轮分别是 `11 15 05`、
            //   `46 85 10`）⇒ 它的十六进制**约 83% 的概率含 a-f**
            //   ⇒ **大写 / 小写会得出完全不同的 SHA-256** ⇒ **两种都试**（大写优先：
            //   华为 HiChain 全链路的 hex 都是大写）。
            val pinHexVariants = listOf(
                pinCode.joinToString("") { byte -> "%02X".format(byte.toInt() and 0xFF) },
                pinCode.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) },
            )

            for (pinHex in pinHexVariants) {
                val key = HuaweiCrypto.sha256(pinHex.toByteArray(Charsets.US_ASCII))
                val keys = deriveInternal(
                    key = key,
                    seed = seed,
                    randSelf = randSelf,
                    randPeer = randPeer,
                    authIdSelf = authIdSelf,
                    authIdPeer = authIdPeer,
                    expectedToken = expectedToken,
                    authCode = null,
                )
                if (keys != null) return keys
            }
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "HiChain token 校验失败（message 顺序都对不上 ⇒ 派生链或协议理解有误）",
            )
        }

        /**
         * 派生密钥链（**op=0x02 认证**：PSK = `HMAC-SHA256(authCode, seed)`）。
         *
         * ⚠⚠ **不是** `SHA256(pin)` 那一套 —— op=0x01 首配 step3 产出的 **authCode**
         *   （32 字节长期密钥）才是 PSK 的来源。
         *
         * @param key PSK 的来源材料（op=0x02 = **authCode**）。
         * @param authCode 记进结果里（诊断用）；`null` = 不记。
         * @throws DeviceConnectionException token 对不上（派生链错了）。
         */
        fun deriveFromKey(
            key: ByteArray,
            seed: ByteArray,
            randSelf: ByteArray,
            randPeer: ByteArray,
            authIdSelf: ByteArray,
            authIdPeer: ByteArray,
            expectedToken: ByteArray?,
            authCode: ByteArray? = null,
        ): HuaweiSessionKeys = deriveInternal(
            key = key,
            seed = seed,
            randSelf = randSelf,
            randPeer = randPeer,
            authIdSelf = authIdSelf,
            authIdPeer = authIdPeer,
            expectedToken = expectedToken,
            authCode = authCode,
        ) ?: throw DeviceConnectionException(
            DeviceReason.DEVICE_NOT_POWERED,
            "HiChain token 校验失败（message 顺序都对不上 ⇒ 派生链或协议理解有误）",
        )

        /**
         * 派生的**共同实现**：给定 `key`（PSK 的来源）与 `seed` ⇒ psk / sessionKey / dataKey。
         *
         * @return 派生出的一整套密钥；**token 对不上 ⇒ null**（调用方决定是重试还是失败）。
         */
        private fun deriveInternal(
            key: ByteArray,
            seed: ByteArray,
            randSelf: ByteArray,
            randPeer: ByteArray,
            authIdSelf: ByteArray,
            authIdPeer: ByteArray,
            expectedToken: ByteArray?,
            authCode: ByteArray?,
        ): HuaweiSessionKeys? {
            val psk = HuaweiCrypto.hmacSha256(key, seed)

            var matchedOrder: HuaweiMessageOrder? = null
            for (order in HuaweiMessageOrder.entries) {
                val token = HuaweiCrypto.hmacSha256(
                    psk,
                    order.buildMessage(randPeer, randSelf, authIdPeer, authIdSelf),
                )
                if (expectedToken == null) {
                    matchedOrder = order
                    break
                }
                if (token.contentEquals(expectedToken)) {
                    matchedOrder = order
                    break
                }
            }
            val order = matchedOrder ?: return null
            val token = HuaweiCrypto.hmacSha256(
                psk,
                order.buildMessage(randPeer, randSelf, authIdPeer, authIdSelf),
            )

            val salt = randSelf + randPeer
            val sessionKey = HuaweiCrypto.hkdfSha256(psk, salt, INFO_SESSION_KEY.toByteArray(Charsets.US_ASCII),
                KEY_BYTES)
            val dataKey = HuaweiCrypto.hkdfSha256(
                sessionKey,
                salt,
                INFO_RETURN_KEY.toByteArray(Charsets.US_ASCII),
                KEY_BYTES,
            )
            // 客户端视角的 token 候选（step2 用；服务端那个 [token] 只用于自检）
            val clientTokens = HuaweiClientTokenOrder.entries.map { clientOrder ->
                HuaweiCrypto.hmacSha256(
                    psk,
                    clientOrder.buildMessage(randPeer, randSelf, authIdPeer, authIdSelf),
                )
            }
            return HuaweiSessionKeys(
                key = key,
                psk = psk,
                token = token,
                clientToken = clientTokens.first(),
                clientTokenCandidates = clientTokens,
                sessionKey = sessionKey,
                dataKey = dataKey,
                messageOrder = order,
                authCode = authCode,
            )
        }

        /**
         * **KDF 链的第二个自检**：`returnCodeMac` 必须 == `HMAC-SHA256(psk, 00 00 00 00)`。
         *
         * ⚠ **比较的是完整的 32 字节**（不截断）⇒ 长度不对自然对不上。
         */
        fun checkReturnCodeMac(psk: ByteArray, returnCodeMac: ByteArray): Boolean =
            returnCodeMac.size == RETURN_CODE_MAC_BYTES &&
                HuaweiCrypto.hmacSha256(psk, byteArrayOf(0, 0, 0, 0)).contentEquals(returnCodeMac)
    }
}

/**
 * `message` 的**拼接顺序**。
 *
 * ✅ **PEER_SELF_SELF_AUTH_THEN_PEER_AUTH 是真机验证过的那一种**
 * （2026-11-18：用 GT 3 Pro 的真实 step1 响应离线穷举命中，
 * 表给的 token 与本机派生值**逐字节相同**）。
 *
 * ⚠ 规格正文（第三方实现）与真机**不一致**：规格写 `…||authIdPeer||authIdSelf`，
 * 真机是 **`…||authIdSelf||authIdPeer`**（**本机在前**）⇒ 规格在 authId 的次序上写反了。
 * 其余两种保留为**兜底**（万一某些机型/固件用别的次序）。
 */
enum class HuaweiMessageOrder {
    /** ✅ **真机验证**：`randPeer || randSelf || authIdSelf || authIdPeer`。 */
    PEER_SELF_SELF_AUTH_THEN_PEER_AUTH,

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
        PEER_SELF_SELF_AUTH_THEN_PEER_AUTH ->
            randPeer + randSelf + authIdSelf + authIdPeer
        PEER_SELF -> randPeer + randSelf + authIdPeer + authIdSelf
        SELF_PEER -> randSelf + randPeer + authIdPeer + authIdSelf
    }
}

/**
 * **客户端视角**的 `message` 拼接顺序（**step2 回给表的那个 token** 用它）。
 *
 * ## 为什么需要「另一套」顺序
 *
 * 真机抓包 + native 函数名（`IsoServerGenRandomAndToken` 服务端 /
 * `IsoClientCheckAndGenToken` 客户端）证实：
 * **服务端与客户端各自按「自己=self、对端=peer」的视角**拼 `message`
 * ⇒ 同一个 psk 下算出的**两个 token 必然不同**。
 *
 * ⇒ step1 响应里的 token（**服务端视角**）用来**自检派生链**；
 * ⇒ step2 请求里的 token（**客户端视角**）**必须另算** —— 把服务端那个原样回填是**方向反了**，
 * 表会用客户端视角重算 ⇒ 对不上 ⇒ 回 `errorCode 0x3FFE`（真机实测）。
 *
 * ## 已验证的推导
 *
 * 服务端（表）视角在**我们的命名**下已被真机逐字节验证为
 * `randPeer ‖ randSelf ‖ authIdSelf ‖ authIdPeer`
 * ⇒ 换算成**表自己的命名**（self=表、peer=手机）是
 * `randSelf表 ‖ randPeer手机 ‖ authIdPeer手机 ‖ authIdSelf表`
 * ⇒ 即「**随机量 self 在前、authId peer 在前**」⇒
 * **客户端视角（镜像）** = `randSelf ‖ randPeer ‖ authIdPeer ‖ authIdSelf`。
 */
enum class HuaweiClientTokenOrder {
    /** ✅ **主选**（服务端顺序的镜像）：`randSelf || randPeer || authIdPeer || authIdSelf`。 */
    SELF_PEER_PEER_AUTH_THEN_SELF_AUTH,

    /** 备选：`randSelf || randPeer || authIdSelf || authIdPeer`。 */
    SELF_PEER_SELF_AUTH_THEN_PEER_AUTH,

    /** 备选：`randPeer || randSelf || authIdPeer || authIdSelf`。 */
    PEER_SELF_PEER_AUTH_THEN_SELF_AUTH,

    /** 兜底：与服务端视角同序（万一某些固件确实如此）。 */
    PEER_SELF_SELF_AUTH_THEN_PEER_AUTH,
    ;

    /** 拼出客户端视角的 `message`。 */
    fun buildMessage(
        randPeer: ByteArray,
        randSelf: ByteArray,
        authIdPeer: ByteArray,
        authIdSelf: ByteArray,
    ): ByteArray = when (this) {
        SELF_PEER_PEER_AUTH_THEN_SELF_AUTH ->
            randSelf + randPeer + authIdPeer + authIdSelf
        SELF_PEER_SELF_AUTH_THEN_PEER_AUTH ->
            randSelf + randPeer + authIdSelf + authIdPeer
        PEER_SELF_PEER_AUTH_THEN_SELF_AUTH ->
            randPeer + randSelf + authIdPeer + authIdSelf
        PEER_SELF_SELF_AUTH_THEN_PEER_AUTH ->
            randPeer + randSelf + authIdSelf + authIdPeer
    }
}
