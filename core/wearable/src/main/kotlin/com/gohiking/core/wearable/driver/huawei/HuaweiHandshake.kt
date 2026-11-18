package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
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
    /**
     * 普通步骤等响应的超时（毫秒）。
     *
     * ⚠ **不给无限等待** —— 真机实测（2026-11-18）：手表不回时会让界面一直转圈。
     */
    private val responseTimeoutMs: Long = DEFAULT_RESPONSE_TIMEOUT_MS,
    /**
     * 首配（op=0x01）step1 等响应的超时（毫秒）。
     *
     * ⚠ **比普通步骤长**：首配要等**用户在手表上确认配对**（表不弹确认时就是纯等）。
     */
    private val firstPairTimeoutMs: Long = DEFAULT_FIRST_PAIR_TIMEOUT_MS,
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
        val linkParams = HuaweiLinkParams.parse(
            readExpecting(HuaweiLinkParams.COMMAND, responseTimeoutMs),
        )
        Timber.i(
            "wearable.huawei.step 0101 deviceSupportType=%d authVersion=%d mtu=%d",
            linkParams.deviceSupportType,
            linkParams.authVersion,
            linkParams.mtu,
        )

        // ② 0x0116 QueryAvailable（**官方握手的第 2 步** —— 2026-11-18 反编译实证）
        //
        // ⚠ **做成「软步骤」**：表不答也不阻断流程（继续往下走）——
        //   理由：① 官方确实有这一步，缺它可能是表**静默丢弃**后续请求的原因；
        //   ② 但我们**不能确定**这台表一定会答 ⇒ 万一不答，不能把整条握手卡死在这里。
        channel.writeFrame(HuaweiQueryAvailable.requestFrame())
        val available = readExpectingOrNull(HuaweiQueryAvailable.COMMAND, QUERY_AVAILABLE_TIMEOUT_MS)
        if (available == null) {
            Timber.w("wearable.huawei.step 0116 表未响应（继续）")
        } else {
            val status = HuaweiQueryAvailable.parseResponse(available)
            Timber.i("wearable.huawei.step 0116 status=%d", status)
        }

        // ③ 0x0133 安全协商
        channel.writeFrame(HuaweiHiChain.negotiationRequestFrame(localAuthId, localDeviceName))
        val negotiation = HuaweiHiChain.parseNegotiationResponse(
            readExpecting(HuaweiHiChain.NEGOTIATION_COMMAND, responseTimeoutMs),
        )

        // ④ 0x012C（pin code 由手表回传 ⇒ 用户不需要账号 ID）
        //
        // ⚠ **位置在 0x0133 之后**（官方 op=1 流程：0x0101 → 0x0116 → 0x0133 → 0x012C → 0x0128）——
        //   此前我们放在 0x0133 之前，与官方不一致。
        channel.writeFrame(HuaweiPinCode.requestFrame())
        val pinCode = HuaweiPinCode.decrypt(
            frame = readExpecting(HuaweiPinCode.COMMAND, responseTimeoutMs),
            authVersion = linkParams.authVersion,
            encryptMethod = linkParams.encryptMethod,
        )
        // ⚠ 只打**长度**，不打 pin code 的值
        Timber.i("wearable.huawei.step 012c pinCodeLen=%d decrypt=ok", pinCode.size)

        // ④ 0x0128 四步
        //
        // ⚠ **requestId = 毫秒时间戳**（不是随机数）：8 字节大端，
        //   TLV 0x03 与 JSON 里的 `requestId`（十进制字符串）是**同一个值**。
        //   一次 operation 的四个 step **共用**同一个 requestId。
        val requestId = HuaweiHiChain.requestIdFrom(System.currentTimeMillis())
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
        // ⚠ **诊断日志（2026-11-18）**：step1 响应里表的 token 必须与本地派生的 token
        //   **逐字节相同** ⇒ 派生链错时无法定位是哪一步错。
        //   ⇒ 把**派生链的全部输入**记下来：`randSelf`（= 本机 isoSalt）、`seed`、
        //   本机 authId、以及 pin 的长度 —— 这三项**本来就以明文躺在请求里**（不是密钥材料），
        //   离线就能据此穷举各种候选公式，**不必为每次试错重装包**。
        //   ⚠ **绝不**打印 pinCode / psk / sessionKey / dataKey 的**值**。
        Timber.i(
            "wearable.huawei.step 0128 step1 randSelf=%s seed=%s authIdSelf=%s pinLen=%d",
            randSelf.toHexUpper(),
            seed.toHexUpper(),
            localAuthId,
            pinCode.size,
        )
        val step1TimeoutMs = if (operationCode == HuaweiHiChain.OPERATION_FIRST_PAIR) {
            firstPairTimeoutMs
        } else {
            responseTimeoutMs
        }
        if (operationCode == HuaweiHiChain.OPERATION_FIRST_PAIR) {
            // ⚠ 首配要等**用户在手表上确认配对** ⇒ 单独用更长的超时，并留痕
            Timber.i("wearable.huawei.step 0128 等待在手表上确认配对（最多 %d ms）", step1TimeoutMs)
        }
        val step1Frame = readExpecting(HuaweiHiChain.DEVICE_AUTH_COMMAND, step1TimeoutMs)
        val step1 = try {
            HuaweiHiChain.parseStep1Response(step1Frame)
        } catch (e: DeviceConnectionException) {
            // ⚠ **先把原始字节记进日志再抛**：表侧回了我们看不懂的东西时，原文是唯一的线索
            logStep1ParseFailure(step1Frame)
            throw e
        }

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

        // ⑥ step2：**发「客户端视角」的 token**
        //
        // ⚠⚠ **不能回填 step1 响应里表给的那个 token** —— 那是**服务端视角**的值
        //   （native：`IsoServerGenRandomAndToken` vs `IsoClientCheckAndGenToken`
        //   ⇒ 两边各自按「自己=self、对端=peer」拼 message ⇒ 两个 token **必然不同**）。
        //   回填服务端那个 ⇒ 表用客户端视角重算 ⇒ 对不上 ⇒ 回 `errorCode 0x3FFE`（真机实测）。
        //
        // ⇒ 客户端视角的顺序**主选 + 若干备选**；表回**错误帧**（而不是结束会话）时**换下一个再试**。
        var step2Result: HuaweiStep2Response? = null
        var lastErrorCode: String? = null
        for (candidate in keys.clientTokenCandidates) {
            channel.writeFrame(
                HuaweiHiChain.step2RequestFrame(
                    authIdSelf = localAuthId,
                    token = candidate,
                    operationCode = operationCode,
                    requestId = requestId,
                ),
            )
            val response = readExpecting(HuaweiHiChain.DEVICE_AUTH_COMMAND, responseTimeoutMs)
            val errorCode = HuaweiHiChain.errorCodeOf(response)
            if (errorCode != null) {
                lastErrorCode = errorCode
                Timber.w(
                    "wearable.huawei.step 0128 step2 被拒 errorCode=%s（换下一个 token 顺序再试）",
                    errorCode,
                )
                continue
            }
            step2Result = HuaweiHiChain.parseStep2Response(response)
            break
        }
        val step2 = step2Result ?: throw DeviceConnectionException(
            DeviceReason.DEVICE_NOT_POWERED,
            "step2 被手表拒绝（errorCode=$lastErrorCode）",
        )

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
            readExpecting(HuaweiHiChain.DEVICE_AUTH_COMMAND, responseTimeoutMs)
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
        val appId = HuaweiHiChain.parseStep4Response(
            readExpecting(HuaweiHiChain.DEVICE_AUTH_COMMAND, responseTimeoutMs),
        )
        Timber.i("HiChain 握手完成（appId=%s, message 顺序=%s）", appId, keys.messageOrder.name)

        return HuaweiHandshakeResult(
            linkParams = linkParams,
            negotiation = negotiation,
            keys = keys,
            appId = appId,
        )
    }

    /**
     * step1 响应**解析失败** ⇒ 把**原始字节**记进日志（真机排查全靠它）。
     *
     * 记两样：**原始 payload 的 hex** + **JSON 原文（前 400 字）**。
     *
     * ⚠ 只记响应内容（表侧给的东西），**不打任何密钥材料**。
     * ⚠ **行为不变**：本方法只记录日志，抛异常由调用方原样抛出（DeviceReason 不变）。
     */
    private fun logStep1ParseFailure(frame: HuaweiFrame) {
        val raw = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?.firstOrNull { it.tag == 0x01 }
            ?.value
        if (raw == null) {
            // ⚠ 连 JSON TLV 都没有 ⇒ 只能记整帧 payload
            Timber.w(
                "wearable.huawei.step 0128 解析失败 cmd=%04x payloadHex=%s json=<无 JSON TLV>",
                frame.command,
                frame.payload.toHexUpper(),
            )
            return
        }
        val end = if (raw.isNotEmpty() && raw[raw.size - 1] == 0.toByte()) raw.size - 1 else raw.size
        Timber.w(
            "wearable.huawei.step 0128 解析失败 cmd=%04x payloadHex=%s json=%s",
            frame.command,
            raw.toHexUpper(),
            String(raw, 0, end, Charsets.UTF_8).take(400),
        )
    }

    /**
     * 等待**指定命令字**的响应帧。
     *
     * ⚠ **绝不能盲取「下一帧」** —— 真机实测（2026-11-18 17:24）：手表在握手期间会**主动推送**
     * 其它命令（实测见过 `0x0138` / `0x070F` / `0x0F03`），盲取会把它们当成 step1 响应去解析，
     * 表现为「0x0128 响应缺少 JSON」这种看不懂的错。
     *
     * ⚠ **也必须给上限** —— 表不回时不能让界面一直转圈（实测表可以沉默好几分钟）。
     *
     * @param expectedCommand 期望的命令字（如 `0x0128`）。
     * @param timeoutMs 总超时（毫秒，**含跳过噪声帧的时间**）。
     * @throws DeviceConnectionException 超时未等到期望命令。
     */
    private suspend fun readExpecting(expectedCommand: Int, timeoutMs: Long): HuaweiFrame {
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val remainMs = (deadlineNs - System.nanoTime()) / 1_000_000L
            if (remainMs <= 0L) {
                throw DeviceConnectionException(
                    DeviceReason.DEVICE_NOT_POWERED,
                    "手表未响应 " + hex4(expectedCommand) + "（等待 " + timeoutMs + " ms）",
                )
            }
            val frame = try {
                withTimeout(remainMs) { channel.readFrame() }
            } catch (e: TimeoutCancellationException) {
                throw DeviceConnectionException(
                    DeviceReason.DEVICE_NOT_POWERED,
                    "手表未响应 " + hex4(expectedCommand) + "（等待 " + timeoutMs + " ms）",
                )
            }
            if (frame.command == expectedCommand) return frame
            // ⚠ 跳过的帧也要留痕（真机排查全靠它）
            Timber.w(
                "wearable.huawei.skip cmd=%04x expect=%04x len=%d",
                frame.command,
                expectedCommand,
                frame.payload.size,
            )
        }
    }

    /**
     * 等待**指定命令字**的响应帧；**等不到就返回 null**（**软步骤**用）。
     *
     * ⚠ 与 [readExpecting] 的差别只在于「超时 ⇒ null 而不是抛错」。
     *   用于**不确定表会不会答**的步骤（如 0x0116）⇒ 不能因为它不答就把整条握手卡死。
     */
    private suspend fun readExpectingOrNull(
        expectedCommand: Int,
        timeoutMs: Long,
    ): HuaweiFrame? {
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val remainMs = (deadlineNs - System.nanoTime()) / 1_000_000L
            if (remainMs <= 0L) return null
            val frame = try {
                withTimeout(remainMs) { channel.readFrame() }
            } catch (e: TimeoutCancellationException) {
                return null
            }
            if (frame.command == expectedCommand) return frame
            Timber.w(
                "wearable.huawei.skip cmd=%04x expect=%04x len=%d",
                frame.command,
                expectedCommand,
                frame.payload.size,
            )
        }
    }

    companion object {
        /** 普通步骤等响应的超时（毫秒）。 */
        const val DEFAULT_RESPONSE_TIMEOUT_MS: Long = 30_000L

        /**
         * 首配 step1 等响应的超时（毫秒）—— 比普通步骤长（要等用户在表上确认配对）。
         *
         * ⚠ **180 s**（2026-11-18 真机实测订正）：表侧弹配对提示后，用户走到表前
         *   再按确认，实际可能超过 90 s ⇒ 90 s 时会误判「手表不回」而中断。
         */
        const val DEFAULT_FIRST_PAIR_TIMEOUT_MS: Long = 180_000L

        /**
         * 0x0116（QueryAvailable）等响应的超时（毫秒）—— **短**：
         * 它是「软步骤」，等太久只是白等。
         */
        const val QUERY_AVAILABLE_TIMEOUT_MS: Long = 5_000L

        /** 命令字 → 四位十六进制（不带 Locale 依赖）。 */
        private fun hex4(value: Int): String =
            "0x" + value.toString(16).padStart(4, '0')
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
