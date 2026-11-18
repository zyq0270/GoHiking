package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import timber.log.Timber
import java.security.SecureRandom

/**
 * **HiChain3 握手流程**（协议层，纯逻辑 ⇒ 可用**假 channel** 在 PC 上跑通全流程）。
 *
 * ```
 * ① 0x0101 LinkParams  → protocolVersion / sliceSize / mtu / interval / authVersion /
 *                          serverNonce / deviceSupportType(必须 = 4 ⇒ HiChain3) / encryptMethod / bondState
 * ② 0x012C PinCode      → 用内置 DIGEST_SECRET 解出 pin code（**用户不需要账号 ID**）
 * ③ 0x0133 安全协商      → 设备 authId（64 字符）/ 设备 BT MAC
 * ④ 0x0128 deviceAuth 四步（op = 0x01 首配 / 0x02 绑定复连）
 *      step1 → 响应含 token（**KDF 链的���检目标**）
 *      step2 → 响应含 returnCodeMac（**第二个自检**）
 *      step3 → 仅 op = 0x01
 *      step4 → 响应回显 appId
 * ⑤ KDF 派生 → sessionKey → dataKey
 * ⑥ returnCodeMac 校验：必须 == HMAC-SHA256(psk, 00 00 00 00)
 * ```
 *
 * ⚠ **失败一律用 [DeviceConnectionException]**：
 * - 协议层不认识（`deviceSupportType ≠ 4`）⇒ `UNSUPPORTED`；
 * - 其它（解密失败 / token 对不上 / 校验不过）⇒ `DEVICE_NOT_POWERED`。
 *   **不用 `NOT_BOUND_TO_THIS_PHONE`**（那是「绑在别的手机上」，与这里的情形无关）。
 */
class HuaweiHandshake(
    private val channel: HuaweiChannel,
    /** 本机 authId（**ASCII**，真机 16 字符，如 `365ef28a15e17329`）。 */
    private val localAuthId: String,
    /** 本机设备名（**UTF-8**，真机如 `hxzhang的手机`）。 */
    private val localDeviceName: String,
    /**
     * 认证方式：0x01 首配 / 0x02 绑定复连。
     *
     * ⚠ **默认必须是 0x01（首配）** —— 真机实测（2026-11-18）：
     * 用 0x02 时手表**直接拒绝**，回 `{"groupErrorMsg":"32896"}`（= 0x8080），
     * **且手表不弹确认**（它根本没进入首配流程 —— 0x02 的语义是「我已绑过你，重新认一下」，
     * 而我们从没绑过 ⇒ 手表不认识我们的 peerAuthId）。
     * ⇒ 0x02 只适用于「本机此前已绑过该表」的复连场景。
     */
    private val operationCode: Int = HuaweiHiChain.OPERATION_FIRST_PAIR,
    /** 随机源（**测试可注入** ⇒ 流程可确定复现）。 */
    private val random: () -> ByteArray = { ByteArray(32).also { SecureRandom().nextBytes(it) } },
    /** step4 的 `encResult` 计算（**协议规格未定义该字段的推导** ⇒ 可替换）。 */
    private val encResultFactory: EncResultFactory = EncResultFactory.Default,
) {

    /**
     * step4 的 `encResult` 计算策略。
     *
     * ⚠ **协议规格没有定义 `encResult` 怎么算**（只给了字段名与长度 20 字节）⇒
     * 做成**可替换**的策略：默认实现见 [Default]，**未经真机验证** ⇒
     * D2b 拿到 pin code 后若发现不符，**换策略即可**（不改握手流程）。
     */
    fun interface EncResultFactory {
        /**
         * @param psk 派生出的 psk。
         * @param nonce step4 的 nonce（12 B）。
         * @param returnCodeMac step2 响应里的 returnCodeMac（32 B）。
         */
        fun compute(psk: ByteArray, nonce: ByteArray, returnCodeMac: ByteArray): ByteArray

        /**
         * 默认实现：`HMAC-SHA256(psk, nonce || returnCodeMac)` **截断到 20 字节**
         * （长度与真机抓包一致：真机 step4 的 `encResult` 是 20 字节）。
         *
         * ⚠ **未经真机验证**（抓包缺 pin code ⇒ 无法反推）⇒ 只保证「长度与形态对得上」。
         */
        object Default : EncResultFactory {
            override fun compute(
                psk: ByteArray,
                nonce: ByteArray,
                returnCodeMac: ByteArray,
            ): ByteArray {
                val mac = HuaweiCrypto.hmacSha256(psk, nonce + returnCodeMac)
                return mac.copyOf(HuaweiHiChain.ENC_RESULT_BYTES)
            }
        }
    }

    /**
     * 跑完整个握手。
     *
     * @throws DeviceConnectionException 任一步失败。
     */
    suspend fun handshake(): HuaweiHandshakeResult = try {
        handshakeSteps()
    } catch (e: DeviceConnectionException) {
        // ⚠ 失败统一记一条（**只打原因与一句话，不打密钥材料**）
        Timber.w("wearable.huawei.fail reason=%s %s", e.reason, e.message)
        throw e
    }

    /** 握手的实际步骤（异常由 [handshake] 统一兜住并记日志）。 */
    private suspend fun handshakeSteps(): HuaweiHandshakeResult {
        // ① 0x0101
        channel.writeFrame(HuaweiLinkParams.requestFrame())
        val linkParams = HuaweiLinkParams.parse(channel.readFrame())
        Timber.i(
            "wearable.huawei.step 0101 deviceSupportType=%d authVersion=%d mtu=%d",
            linkParams.deviceSupportType,
            linkParams.authVersion,
            linkParams.mtu,
        )

        // ② 0x012C（pin code 由手表回传 ⇒ 用户不需要账号 ID）
        channel.writeFrame(HuaweiPinCode.requestFrame())
        val pinCode = HuaweiPinCode.decrypt(
            frame = channel.readFrame(),
            authVersion = linkParams.authVersion,
            encryptMethod = linkParams.encryptMethod,
        )
        // ⚠ 只打**长度**，不打 pin code 的值
        Timber.i("wearable.huawei.step 012c pinCodeLen=%d decrypt=ok", pinCode.size)

        // ③ 0x0133 安全协商
        channel.writeFrame(HuaweiHiChain.negotiationRequestFrame(localAuthId, localDeviceName))
        val negotiation = HuaweiHiChain.parseNegotiationResponse(channel.readFrame())

        // ④ 0x0128 四步
        val requestId = random().copyOf(8)
        val randSelf = random().copyOf(HuaweiHiChain.RAND_SALT_BYTES)
        val seed = random().copyOf(HuaweiHiChain.SEED_BYTES)

        channel.writeFrame(
            HuaweiHiChain.step1RequestFrame(
                randSelf = randSelf,
                seed = seed,
                authIdSelf = localAuthId,
                operationCode = operationCode,
                requestId = requestId,
            ),
        )
        val step1 = HuaweiHiChain.parseStep1Response(channel.readFrame())

        // ⑤ KDF 派生（**token 必须与表侧给的逐字节相同** ⇒ 链的自检）
        val keys = try {
            HuaweiSessionKeys.derive(
                pinCode = pinCode,
                seed = seed,
                randSelf = randSelf,
                randPeer = step1.randPeer,
                authIdSelf = localAuthId.toByteArray(Charsets.US_ASCII),
                authIdPeer = step1.peerAuthId,
                expectedToken = step1.token,
            )
        } catch (e: DeviceConnectionException) {
            Timber.w("wearable.huawei.step 0128 token=MISMATCH")
            throw e
        }
        Timber.i("wearable.huawei.step 0128 token=OK")

        channel.writeFrame(
            HuaweiHiChain.step2RequestFrame(
                authIdSelf = localAuthId,
                token = keys.token,
                operationCode = operationCode,
                requestId = requestId,
            ),
        )
        val step2 = HuaweiHiChain.parseStep2Response(channel.readFrame())

        // ⑥ returnCodeMac 校验（**第二个自检**）
        if (!HuaweiSessionKeys.checkReturnCodeMac(keys.psk, step2.returnCodeMac)) {
            Timber.w("wearable.huawei.step 0128 returnCodeMac=MISMATCH")
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "returnCodeMac 校验失败 ⇒ 派生链有误",
            )
        }
        Timber.i("wearable.huawei.step 0128 returnCodeMac=OK")

        // step3（**仅 op=0x01 首配**）
        if (operationCode == HuaweiHiChain.OPERATION_FIRST_PAIR) {
            channel.writeFrame(
                HuaweiHiChain.step3RequestFrame(
                    nonce = random().copyOf(HuaweiHiChain.NONCE_BYTES),
                    encData = ByteArray(0),
                    authIdSelf = localAuthId,
                    operationCode = operationCode,
                    requestId = requestId,
                ),
            )
            // step3 的响应内容本批次不解析（协议规格未给出字段结构）⇒ 只确认「收到了」
            channel.readFrame()
        }

        // step4：证明持有密钥 ⇒ 表侧回显 appId
        val nonce = random().copyOf(HuaweiHiChain.NONCE_BYTES)
        val encResult = encResultFactory.compute(keys.psk, nonce, step2.returnCodeMac)
        channel.writeFrame(
            HuaweiHiChain.step4RequestFrame(
                nonce = nonce,
                encResult = encResult,
                authIdSelf = localAuthId,
                operationCode = operationCode,
                requestId = requestId,
            ),
        )
        val appId = HuaweiHiChain.parseStep4Response(channel.readFrame())
        Timber.i("HiChain 握手完成（appId=%s, message 顺序=%s）", appId, keys.messageOrder.name)

        return HuaweiHandshakeResult(
            linkParams = linkParams,
            negotiation = negotiation,
            keys = keys,
            appId = appId,
        )
    }
}

/** 握手完成的结果。 */
data class HuaweiHandshakeResult(
    /** 0x0101 的协商结果。 */
    val linkParams: HuaweiLinkParams,
    /** 0x0133 的协商结果（设备 authId / MAC）。 */
    val negotiation: HuaweiNegotiationResult,
    /** 派生出的密钥材料。 */
    val keys: HuaweiSessionKeys,
    /** step4 响应回显的 appId（真机 = `com.huawei.health`）。 */
    val appId: String,
)
