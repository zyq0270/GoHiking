package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * **假通道**：按**规格公式独立重算** token / returnCodeMac，让 HiChain 握手能自洽地跑完。
 *
 * ⚠ **故意使用第二种 message 顺序**（`SELF_PEER`）⇒ 验证实现的「两种顺序都算一遍」兜底。
 *
 * ⚠ 真实载荷从未解密过 ⇒ 这里的响应**形状**取自真机抓包（`HuaweiCaptureVectors`），
 * **值**按规格公式重算 ⇒ 它证明的是**接线正确**，**不是**「真机上的绝对值一致」。
 *
 * ## 它也模拟了表侧的 ISO 交换（step3 / step4）
 *
 * - **step3**：解密客户端的 `encData`（`GCM(sessionKey, nonce, "hichain_iso_exchange")`）
 *   ⇒ 拿回 **challenge**；再把 **authCode** 用 `GCM(sessionKey, nonce, challenge)` 加密回给客户端；
 * - **step4**：**不回包**（官方实现：step4 没有服务端响应）⇒ 验证「发完即成功」。
 */
internal class HuaweiFakeChannel(
    private val pinCode: ByteArray = DEFAULT_PIN_CODE,
    /** 0x0101 响应里的 deviceSupportType（**≠ 4 ⇒ 握手在第 ① 步就失败**）。 */
    private val deviceSupportType: Int = 0x04,
    /** 故意让 token 对不上（验证握手会失败）。 */
    private val tamperToken: Boolean = false,
    /** **step4 不回任何包**（官方实现即无响应）⇒ 验证「发完 step4 即成功」。 */
    private val silentStep4: Boolean = false,
    /**
     * **表侧「已经认识我们」的凭据**（= 本机持久化下来的 authCode）。
     *
     * ⚠ **只跑 op=0x02 的重连场景用它**：那时表侧按 `HMAC(authCode, seed)` 算 PSK。
     * ⚠ null = 从没绑过 ⇒ 表侧按 pin 那一套算（首配路径）。
     */
    private val existingAuthCode: ByteArray? = null,
    /**
     * **握手之后业务命令的应答器**（关联收尾测试用）。
     *
     * - `null` = 老行为：握手命令之外的命令字一律 `error`（**保持既有测试不变**）；
     * - 非 `null` = 业务模式：返回 `null` 表示**表侧不回包**（例如 `0x013E`）。
     */
    private val businessResponder: ((HuaweiFrame) -> HuaweiFrame?)? = null,
) : HuaweiChannel {

    /** 通道是否被关闭（断言「认领失败时释放传输层」用）。 */
    var closed: Boolean = false
        private set

    /** 假设备算出的 token（测试用它与生产实现的结果对比）。 */
    var expectedToken: ByteArray = ByteArray(0)
        private set

    /** 假设备算出的 returnCodeMac。 */
    var expectedReturnCodeMac: ByteArray = ByteArray(0)
        private set

    /** 最近一轮 operation 的 `seed`（测试用它重算 op=0x02 的 PSK）。 */
    var seed: ByteArray = ByteArray(0)
        private set

    /** 表侧在 step3 里给出去的 **authCode**（op=0x02 的 PSK 来源）。 */
    var authCode: ByteArray? = null
        private set

    /** 写出去的请求（断言请求顺序用）。 */
    val written: MutableList<HuaweiFrame> = mutableListOf()

    /** 当前 operation 的 PSK（step2 的 returnCodeMac 用它）。 */
    private var currentPsk: ByteArray = ByteArray(0)

    /** 当前 operation 的随机量（算 sessionKey 用）。 */
    private var currentRandSelf: ByteArray = ByteArray(0)
    private var currentRandPeer: ByteArray = ByteArray(0)

    private val pending = ArrayDeque<HuaweiFrame>()

    override suspend fun writeFrame(frame: HuaweiFrame) {
        written += frame
        respondTo(frame)?.let { pending += it }
    }

    override suspend fun readFrame(): HuaweiFrame = try {
        pending.removeFirst()
    } catch (e: NoSuchElementException) {
        throw IOException("通道已关闭", e)
    }

    override fun close() {
        closed = true
    }

    /** ⚠ **返回 null = 表侧不回包**（官方实现：step4 没有响应）。 */
    private fun respondTo(frame: HuaweiFrame): HuaweiFrame? = when (frame.command) {
        0x0101 -> linkParamsResponse()
        0x0116 -> queryAvailableResponse()
        0x012C -> pinCodeResponse()
        0x0133 -> realFrame(HuaweiCaptureVectors.NEGOTIATION_RX_PAYLOAD, 0x0133)
        0x0128 -> deviceAuthResponse(frame)
        else -> {
            // ⚠ 业务模式（关联收尾）由应答器决定回什么；null = 不回包
            val responder = businessResponder
                ?: error("意外的命令字：${frame.command.toString(16)}")
            responder(frame)
        }
    }

    /** 0x0116 响应（**真机 RX 逐字节**：TLV 0x01 = 1 ⇒ 可用）。 */
    private fun queryAvailableResponse(): HuaweiFrame = HuaweiFrame(
        command = 0x0116,
        payload = byteArrayOf(0x01, 0x16, 0x01, 0x01, 0x01),
        control = HuaweiFrameControl.SINGLE,
    )

    /** 0x0101 响应（deviceSupportType 可配置 ⇒ 验证「不是 HiChain3 ⇒ UNSUPPORTED」）。 */
    private fun linkParamsResponse(): HuaweiFrame {
        if (deviceSupportType == 0x04) {
            return realFrame(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD, 0x0101)
        }
        val tlvs = requireNotNull(
            HuaweiTlvCodec.parse(
                HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD)
                    .copyOfRange(2, 43),
            ),
        ).map {
            if (it.tag == 0x07) HuaweiTlv(0x07, byteArrayOf(deviceSupportType.toByte())) else it
        }
        return HuaweiFrame(
            command = 0x0101,
            payload = byteArrayOf(0x01, 0x01) + HuaweiTlvCodec.build(tlvs),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /** 0x012C 响应：pin code 用 **AES/CBC**（真机 0x0101 响应没有 TLV 0x0C ⇒ encryptMethod = 0）。 */
    private fun pinCodeResponse(): HuaweiFrame {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(HuaweiPinCode.DIGEST_SECRET_V1, "AES"),
            IvParameterSpec(PIN_IV),
        )
        val cipherText = cipher.doFinal(pinCode)
        return HuaweiFrame(
            command = 0x012C,
            payload = byteArrayOf(0x01, 0x2C) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x01, cipherText),
                    HuaweiTlv(0x02, PIN_IV),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /** 0x0128 响应：按 message 号给 step1 / step2 / step3 / step4 的响应。 */
    private fun deviceAuthResponse(request: HuaweiFrame): HuaweiFrame? {
        val requestJson = request.jsonObject()
        val operationCode = requestJson.obj("payload")?.long("operationCode")?.toInt() ?: 0
        // ⚠ **message 号随 operationCode 变**：op=0x01（首配）⇒ 1/2/3/4；
        //   op=0x02（绑定复连）⇒ 17/18/19。两种都要认（生产默认是 op=0x01）。
        return when (requestJson.long("message")) {
            1L, 17L -> step1Response(requireNotNull(requestJson.obj("payload")), operationCode)
            2L, 18L -> step2Response(operationCode)
            3L -> step3Response(requireNotNull(requestJson.obj("payload")), operationCode)
            // ⚠ **官方实现里 step4 没有服务端响应** ⇒ 默认**不回包**
            4L, 19L -> if (silentStep4) {
                null
            } else {
                realFrame(HuaweiCaptureVectors.DEVICE_AUTH_RX_STEP4_PAYLOAD, 0x0128)
            }
            else -> error("意外的 message：${requestJson.long("message")}")
        }
    }

    /**
     * 响应 message 号（**独立算**，不调生产代码 —— 假通道要能证伪生产实现）。
     *
     * 规则：`message = step | (op=0x02 ? 0x10 : 0)`，响应再加 `0x8000`。
     */
    private fun responseMessage(step: Int, operationCode: Int): Int =
        (if (operationCode == 2) step + 0x10 else step) or 0x8000

    private fun step1Response(
        requestPayload: HuaweiJsonValue.Obj,
        operationCode: Int,
    ): HuaweiFrame {
        val randSelf = requireNotNull(assertNotNull(requestPayload.str("isoSalt")).hexToBytes())
        seed = requireNotNull(assertNotNull(requestPayload.str("seed")).hexToBytes())
        val randPeer = if (operationCode == 2) RAND_PEER_2 else RAND_PEER
        // ⚠ **op=0x02 的 PSK = HMAC(authCode, seed)**（authCode 来自首配 step3，
        //   或本机持久化下来的旧凭据）⇒ 两者都没有时退回 pin 那一套。
        val knownCode = authCode ?: existingAuthCode
        val psk = if (operationCode == 2 && knownCode != null) {
            HuaweiCrypto.hmacSha256(knownCode, seed)
        } else {
            derivePsk(seed)
        }
        currentPsk = psk
        currentRandSelf = randSelf
        currentRandPeer = randPeer
        val message = HuaweiMessageOrder.SELF_PEER.buildMessage(
            randPeer = randPeer,
            randSelf = randSelf,
            authIdPeer = DEVICE_AUTH_ID.toByteArray(Charsets.US_ASCII),
            authIdSelf = LOCAL_AUTH_ID.toByteArray(Charsets.US_ASCII),
        )
        expectedToken = HuaweiCrypto.hmacSha256(psk, message)
        val token = if (tamperToken) {
            expectedToken.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        } else {
            expectedToken
        }
        val json = HuaweiJsonValue.Obj(
            listOf(
                "authForm" to HuaweiJsonValue.Num(0),
                "payload" to HuaweiJsonValue.Obj(
                    listOf(
                        "isoSalt" to HuaweiJsonValue.Str(randPeer.toHexUpper()),
                        "token" to HuaweiJsonValue.Str(token.toHexUpper()),
                        "peerAuthId" to HuaweiJsonValue.Str(
                            DEVICE_AUTH_ID.toByteArray(Charsets.US_ASCII).toHexUpper(),
                        ),
                        "peerUserType" to HuaweiJsonValue.Num(0),
                        "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                        "version" to versionJson(),
                    ),
                ),
                "message" to HuaweiJsonValue.Num(responseMessage(1, operationCode).toLong()),
                "groupAndModuleVersion" to HuaweiJsonValue.Str("2.0.1"),
                "isDeviceLevel" to HuaweiJsonValue.Bool(false),
            ),
        )
        return jsonResponse(json, operationCode)
    }

    private fun step2Response(operationCode: Int): HuaweiFrame {
        expectedReturnCodeMac = HuaweiCrypto.hmacSha256(currentPsk, byteArrayOf(0, 0, 0, 0))
        val json = HuaweiJsonValue.Obj(
            listOf(
                "authForm" to HuaweiJsonValue.Num(0),
                "payload" to HuaweiJsonValue.Obj(
                    listOf(
                        "peerAuthId" to HuaweiJsonValue.Str(
                            DEVICE_AUTH_ID.toByteArray(Charsets.US_ASCII).toHexUpper(),
                        ),
                        "returnCodeMac" to HuaweiJsonValue.Str(expectedReturnCodeMac.toHexUpper()),
                        "operationCode" to HuaweiJsonValue.Num(operationCode.toLong()),
                        "version" to versionJson(),
                    ),
                ),
                "message" to HuaweiJsonValue.Num(responseMessage(2, operationCode).toLong()),
                "groupAndModuleVersion" to HuaweiJsonValue.Str("2.0.1"),
                "isDeviceLevel" to HuaweiJsonValue.Bool(false),
            ),
        )
        return jsonResponse(json, operationCode)
    }

    /**
     * step3 响应（**仅 op=0x01 走这一步**）。
     *
     * - 解开客户端的 `encData` ⇒ 拿回 **challenge**（**aad = "hichain_iso_exchange"**）；
     * - 生成 **authCode**（32 字节）⇒ 用 `GCM(sessionKey, nonce, aad = challenge)` 加密回给客户端。
     */
    private fun step3Response(
        requestPayload: HuaweiJsonValue.Obj,
        operationCode: Int,
    ): HuaweiFrame {
        val encData = requireNotNull(assertNotNull(requestPayload.str("encData")).hexToBytes())
        val nonce = requireNotNull(assertNotNull(requestPayload.str("nonce")).hexToBytes())
        val sessionKey = deriveSessionKey()
        val challenge = HuaweiCrypto.aesGcmDecrypt(
            key = sessionKey,
            iv = nonce,
            ciphertextWithTag = encData,
            aad = HuaweiHiChain.EXCHANGE_AAD.toByteArray(Charsets.US_ASCII),
        )
        val code = AUTH_CODE
        authCode = code
        val encAuthToken = HuaweiCrypto.aesGcmEncrypt(
            key = sessionKey,
            iv = SERVER_NONCE,
            plaintext = code,
            // ⚠⚠ **aad 是二进制的 challenge**（不是它的 hex 字符串）
            aad = challenge,
        )
        val json = HuaweiJsonValue.Obj(
            listOf(
                "authForm" to HuaweiJsonValue.Num(0),
                "payload" to HuaweiJsonValue.Obj(
                    listOf(
                        "encAuthToken" to HuaweiJsonValue.Str(encAuthToken.toHexUpper()),
                        "nonce" to HuaweiJsonValue.Str(SERVER_NONCE.toHexUpper()),
                    ),
                ),
                "message" to HuaweiJsonValue.Num(responseMessage(3, operationCode).toLong()),
                "groupAndModuleVersion" to HuaweiJsonValue.Str("2.0.1"),
                "isDeviceLevel" to HuaweiJsonValue.Bool(false),
            ),
        )
        return jsonResponse(json, operationCode)
    }

    private fun versionJson(): HuaweiJsonValue.Obj = HuaweiJsonValue.Obj(
        listOf(
            "minVersion" to HuaweiJsonValue.Str("1.0.0"),
            "currentVersion" to HuaweiJsonValue.Str("2.0.16"),
        ),
    )

    private fun jsonResponse(json: HuaweiJsonValue, operationCode: Int): HuaweiFrame {
        val bytes = HuaweiJson.render(json).toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        return HuaweiFrame(
            command = 0x0128,
            payload = byteArrayOf(0x01, 0x28) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x01, bytes),
                    // ⚠ TLV 0x02 = operationCode ⇒ **回显请求的那个**（别写死 2）
                    HuaweiTlv(0x02, byteArrayOf(operationCode.toByte())),
                    HuaweiTlv(0x03, REQUEST_ID),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /** 独立重算 psk（**规格公式**，与生产代码分开写）。 */
    private fun derivePsk(seedBytes: ByteArray): ByteArray {
        val pinHex = pinCode.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        val key = HuaweiCrypto.sha256(pinHex.toByteArray(Charsets.US_ASCII))
        return HuaweiCrypto.hmacSha256(key, seedBytes)
    }

    /** 当前 operation 的 sessionKey（**客户端 salt 顺序 = randSelf‖randPeer**）。 */
    private fun deriveSessionKey(): ByteArray = HuaweiCrypto.hkdfSha256(
        currentPsk,
        currentRandSelf + currentRandPeer,
        HuaweiSessionKeys.INFO_SESSION_KEY.toByteArray(Charsets.US_ASCII),
        HuaweiSessionKeys.KEY_BYTES,
    )

    /** 真机抓包的帧（**逐字节**）。 */
    private fun realFrame(payloadHex: String, command: Int) = HuaweiFrame(
        command = command,
        payload = HuaweiCaptureVectors.hex(payloadHex),
        control = HuaweiFrameControl.SINGLE,
    )

    companion object {
        const val LOCAL_AUTH_ID = "365ef28a15e17329"

        const val DEVICE_AUTH_ID =
            "172767E303601339D98F48979C1977DFCE600434A5A5E3F6D2A37CC3A67EA877"

        /**
         * **表侧的 pin code**（⚠ **3 个二进制字节**，⚠ **不是** ASCII 数字串）。
         *
         * ⚠⚠ **审查修复：SPC-2-08** —— 原值是 ASCII `"123456"`
         *   ⇒ ⇒ 它的十六进制 `"313233343536"` **不含 a-f**
         *   ⇒ ⇒ **大写与小写完全相同** ⇒ ⇒ 「大小写两种都试」这条逻辑**测不到**
         *   ⇒ ⇒ 把它缩成「只试大写」**也不会红**。
         * ⚠ **真机实测**：pin 是**每会话随机的 3 个二进制字节**（两轮分别是 `11 15 05`、`46 85 10`）
         *   ⇒ ⇒ 十六进制**约 83% 的概率含 a-f** ⇒ ⇒ **大写 / 小写会得出完全不同的 SHA-256**。
         * ⇒ 这里取一组**含 a-f 的** 3 字节 **`AB 0F 46`**（hex = `"ab0f46"` ⇒ 含 `a` / `b` / `f`
         *   ⇒ 大写 `"AB0F46"` **真的不同**）。
         * ⚠ 这组值是**为测大小写变体特意挑的**（⚠ 真机那两组 `11 15 05` / `46 85 10`
         *   的 hex **恰好都不含 a-f** ⇒ 用它们**测不到**大小写分支）。
         */
        val DEFAULT_PIN_CODE: ByteArray = HuaweiCaptureVectors.hex("AB0F46")

        val PIN_IV: ByteArray = ByteArray(16) { it.toByte() }

        /** 表侧随机盐（真机 step1 响应的 isoSalt）。 */
        val RAND_PEER: ByteArray = HuaweiCaptureVectors.hex("FDB6B8407453281C2D55FDF1A79C4B33")

        /** op=0x02 那一轮表侧的随机盐（**与 op=0x01 不同** ⇒ 能查出「salt 用错轮」的错）。 */
        val RAND_PEER_2: ByteArray = HuaweiCaptureVectors.hex("A1B2C3D4E5F60718293A4B5C6D7E8F90")

        /** 表侧在 step3 响应里用的 nonce（12 字节）。 */
        val SERVER_NONCE: ByteArray = HuaweiCaptureVectors.hex("0A0B0C0D0E0F101112131415")

        /** 表侧给出去的 **authCode**（32 字节长期密钥）。 */
        val AUTH_CODE: ByteArray = ByteArray(32) { (it + 1).toByte() }

        /** requestId（真机 0x0128 的 TLV 0x03）。 */
        val REQUEST_ID: ByteArray = HuaweiCaptureVectors.hex("000001a1ecf59ac8")
    }
}

/** 从帧的 TLV 0x01 里取 JSON 对象（顶层 ⇒ 嵌套的假通道也能用）。 */
internal fun HuaweiFrame.jsonObject(): HuaweiJsonValue.Obj {
    val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvBytes))
    val json = HuaweiJson.parse(tlvs.first { it.tag == 0x01 }.asString())
        ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "JSON 解析失败")
    return json
}

/** 断言非空并**返回它**（JUnit 的 `assertNotNull` 返回 void）。 */
internal fun <T> assertNotNull(value: T?): T {
    if (value == null) throw AssertionError("期望非空")
    return value
}
