package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import timber.log.Timber
import java.io.IOException
import java.security.SecureRandom

/**
 * **HiChain3 握手流程**（协议层，纯逻辑 ⇒ 可用**假 channel** 在 PC 上跑通全流程）。
 *
 * ```
 * ① 0x0101 LinkParams  → protocolVersion / sliceSize / mtu / interval / authVersion /
 *                          serverNonce / deviceSupportType(必须 = 4 ⇒ HiChain3) / encryptMethod / bondState
 * ② 0x0116 QueryAvailable（软步骤：表不答也继续）
 * ③ 0x0133 安全协商      → 设备 authId（64 字符）/ 设备 BT MAC
 * ④ 0x012C PinCode      → 用内置 DIGEST_SECRET 解出 pin code（**用户不需要账号 ID**）
 * ⑤ 0x0128 deviceAuth
 *      op=0x01（首配，四个 step）：
 *        step1 → 响应含 token（**KDF 链的自检目标**）
 *        step2 → 响应含 returnCodeMac（**第二个自检**）
 *        step3 → 请求带 GCM 加密的 challenge；响应含 encAuthToken ⇒ **authCode**
 *        step4 → 请求带 GCM 加密的结果；**表侧不回包** ⇒ 发完即成功
 *      op=0x02（认证，**首配之后必跑一次**，三个 step）：
 *        step1 → 响应含 token
 *        step2 → 响应含 returnCodeMac
 *        step4 → **表侧不回包** ⇒ 发完即成功
 * ⑥ KDF 派生 → sessionKey → dataKey（**op=0x02 的那份**才是业务数据通道的密钥）
 * ```
 *
 * ## ⚠ 为什么首配之后还要再跑一次 op=0x02
 *
 * - **op=0x01（绑定）不产出 dataKey**（官方：`OP_BIND` 时 `keyLen = 0`）；
 * - op=0x02 的 **PSK = `HMAC-SHA256(authCode, seed)`**（authCode = 首配 step3 产出的
 *   32 字节**长期密钥**，它充当「PSK 别名」；**不是** `SHA256(pin)` 那一套）；
 * - op=0x02 的 `sessionKey` / `dataKey` 才是**业务数据通道**用的那一份。
 *
 * ## ⚠ 重连：**有 authCode ⇒ 只跑 op=0x02**
 *
 * - **首配产出的 authCode 是长期密钥** ⇒ 必须**持久化**（编排层负责，落在本机 DataStore）；
 * - 表侧对**第二次 op=0x01** 会回 `"The peer device already exists in the group!"`
 *   ⇒ 重连**不能**再跑首配 ⇒ 走 op=0x02（PSK = `HMAC(authCode, seed)`）；
 * - ⇒ [knownAuthCode] 非空 ⇒ **跳过 op=0x01**（默认行为不变：没有它照旧首配）。
 *
 * ## ⚠ step4 **没有服务端响应**
 *
 * 官方实现里表侧校验完 `encResult` 就结束（**不回任何包**）⇒
 * **发完 step4 即视为成功**；只有收到**错误帧**才算失败（见 [awaitStep4Outcome]）。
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
     *
     * ⚠ **op=0x01 跑完会自动再跑一次 op=0x02**（见类注释）。
     */
    private val operationCode: Int = HuaweiHiChain.OPERATION_FIRST_PAIR,
    /**
     * **已知的 authCode**（编排层从本机持久化里取出来的长期密钥）。
     *
     * ⚠⚠ **有它 ⇒ 跳过 op=0x01（首配），只跑 op=0x02（认证）** ——
     *   这正是「重连」该走的路：表侧对第二次 op=0x01 会回
     *   `"The peer device already exists in the group!"` ⇒ 重跑首配必然被拒。
     *   ⇒ op=0x02 的 PSK = `HMAC-SHA256(authCode, seed)`（authCode 充当「PSK 别名」）。
     *
     * ⚠ **没有它（null）⇒ 照旧跑 op=0x01 首配**（默认行为不变）。
     */
    private val knownAuthCode: ByteArray? = null,
    /** 随机源（**测试可注入** ⇒ 流程可确定复现）。 */
    private val random: () -> ByteArray = { ByteArray(32).also { SecureRandom().nextBytes(it) } },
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
    /**
     * step4 之后的「短等」时长（毫秒）。
     *
     * ⚠ **官方实现里 step4 没有响应** ⇒ 这个等待只是「**万一**表侧回了个错误帧」的兜底，
     * 不是「等成功信号」。
     */
    private val step4SettleTimeoutMs: Long = DEFAULT_STEP4_SETTLE_TIMEOUT_MS,
    /**
     * **协议级截止时间**（PRD `F-WEAR-50`）。
     *
     * ⚠⚠ **握手阶段也必须用它** —— `withTimeout` 把定时任务挂在**全局唯一**的
     * `kotlinx.coroutines.DefaultExecutor` 线程上 ⇒ 那根线程被第三方 SDK 卡住时
     * （真机实测 **342.9 s**）**握手也会挂**（连接界面一直转）。
     *
     * ⚠ **可注入** ⇒ 单测能换成**虚拟时钟**实现。
     */
    private val deadline: HuaweiDeadline = HuaweiDeadline.Default,
) {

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

        // ⑤ 0x0128
        //
        // ⚠ **op=0x01（首配）跑完必须再跑一次 op=0x02**（op=0x01 不产出 dataKey）。
        // ⚠ **有已知 authCode ⇒ 跳过 op=0x01**（重连只跑 op=0x02；
        //   表侧对第二次 op=0x01 会回「peer device already exists in the group」⇒ 必被拒）。
        val bind: HuaweiBindOutcome? = if (shouldRunFirstPair()) {
            runFirstPair(pinCode)
        } else {
            if (knownAuthCode != null) {
                Timber.i("wearable.huawei.step 0128 已有 authCode ⇒ 只跑 op=0x02（跳过首配）")
            }
            null
        }
        val auth = runAuthenticate(
            // ⚠ 首配产出的 authCode **优先**；没有首配（重连）⇒ 用已知的那个
            authCode = bind?.authCode ?: knownAuthCode,
            pinCode = pinCode,
            requestIdMillis = nextRequestIdMillis(bind?.requestIdMillis),
        )
        Timber.i(
            "HiChain 握手完成（appId=%s, message 顺序=%s）",
            auth.appId,
            auth.keys.messageOrder.name,
        )

        return HuaweiHandshakeResult(
            linkParams = linkParams,
            negotiation = negotiation,
            // ⚠ **op=0x02 的那份密钥**才是业务数据通道用的（op=0x01 不产出 dataKey）
            keys = auth.keys,
            appId = auth.appId,
            bindKeys = bind?.keys,
            // ⚠ **新签发的 authCode**（只有跑了首配才有）⇒ 编排层据此持久化
            issuedAuthCode = bind?.authCode,
        )
    }

    /**
     * **要不要跑 op=0x01（首配）**。
     *
     * ⚠ 默认行为不变：op=0x01 ⇒ 跑首配。
     * ⚠ **有已知 authCode ⇒ 不跑**（重连只跑 op=0x02；表侧会拒第二次首配）。
     */
    private fun shouldRunFirstPair(): Boolean =
        operationCode == HuaweiHiChain.OPERATION_FIRST_PAIR && knownAuthCode == null

    // ------------------------------------------------------------------ op=0x01（首配）

    /**
     * **op=0x01（首配）**：step1 → step2 → step3 → step4 ⇒ 产出 **authCode**（长期密钥）。
     *
     * - step3：`encData = GCM(sessionKey, nonce3, challenge, "hichain_iso_exchange")`，
     *   响应解出 **authCode**；
     * - step4：`encResult = GCM(sessionKey, nonce4, 00000000, "hichain_iso_result")`，
     *   **表侧不回包** ⇒ 发完即成功。
     */
    private suspend fun runFirstPair(pinCode: ByteArray): HuaweiBindOutcome {
        val requestIdMillis = System.currentTimeMillis()
        val requestId = HuaweiHiChain.requestIdFrom(requestIdMillis)
        val randSelf = random().copyOf(HuaweiHiChain.RAND_SALT_BYTES)
        val seed = random().copyOf(HuaweiHiChain.SEED_BYTES)

        channel.writeFrame(
            HuaweiHiChain.step1RequestFrame(
                randSelf = randSelf,
                seed = seed,
                authIdSelf = localAuthId,
                operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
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
        // ⚠ 首配要等**用户在手表上确认配对** ⇒ 单独用更长的超时，并留痕
        Timber.i("wearable.huawei.step 0128 等待在手表上确认配对（最多 %d ms）", firstPairTimeoutMs)
        val step1Frame = readExpecting(
            HuaweiHiChain.DEVICE_AUTH_COMMAND,
            firstPairTimeoutMs,
            accept = ::isJsonDeviceAuthFrame,
        )
        val step1 = try {
            HuaweiHiChain.parseStep1Response(step1Frame)
        } catch (e: DeviceConnectionException) {
            // ⚠ **先把原始字节记进日志再抛**：表侧回了我们看不懂的东西时，原文是唯一的线索
            logStep1ParseFailure(step1Frame)
            throw e
        }

        // ⑤ KDF 派生（**token 必须与表侧给的逐字节相同** ⇒ 链的自检）
        val keys = try {
            deriveKeys(
                pinCode = pinCode,
                authCode = null,
                seed = seed,
                randSelf = randSelf,
                randPeer = step1.randPeer,
                authIdPeer = step1.peerAuthId,
                expectedToken = step1.token,
            )
        } catch (e: DeviceConnectionException) {
            Timber.w("wearable.huawei.step 0128 token=MISMATCH")
            throw e
        }
        Timber.i("wearable.huawei.step 0128 token=OK")

        // step2：**发「客户端视角」的 token**
        val step2 = exchangeStep2(keys, requestId, HuaweiHiChain.OPERATION_FIRST_PAIR)
        checkReturnCodeMac(keys.psk, step2)

        // step3：challenge **本地生成**；encData = GCM(sessionKey, nonce3, challenge, "hichain_iso_exchange")
        val step3 = HuaweiHiChain.step3Exchange(
            sessionKey = keys.sessionKey,
            authIdSelf = localAuthId,
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = requestId,
            random = random,
        )
        channel.writeFrame(step3.frame)
        val authCode = HuaweiHiChain.parseStep3Response(
            frame = readExpecting(
                HuaweiHiChain.DEVICE_AUTH_COMMAND,
                responseTimeoutMs,
                accept = ::isJsonDeviceAuthFrame,
            ),
            sessionKey = keys.sessionKey,
            challenge = step3.challenge,
        )
        Timber.i("wearable.huawei.step 0128 step3 authCode=OK len=%d", authCode.size)

        // step4：encResult = GCM(sessionKey, nonce4, 00000000, "hichain_iso_result")；**无响应**
        val step4 = HuaweiHiChain.step4Exchange(
            sessionKey = keys.sessionKey,
            authIdSelf = localAuthId,
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = requestId,
            random = random,
        )
        channel.writeFrame(step4.frame)
        val appId = awaitStep4Outcome("op01")

        return HuaweiBindOutcome(
            authCode = authCode,
            keys = keys,
            appId = appId,
            requestIdMillis = requestIdMillis,
        )
    }

    // ------------------------------------------------------------------ op=0x02（认证）

    /**
     * **op=0x02（认证）**：step1 → step2 → step4（**没有 step3**）。
     *
     * @param authCode 首配 step3 产出的长期密钥（非 null ⇒ PSK = `HMAC(authCode, seed)`）。
     * @param pinCode 手表回传的 pin code（`authCode` 为 null 时按 pin 派生 PSK）。
     */
    private suspend fun runAuthenticate(
        authCode: ByteArray?,
        pinCode: ByteArray,
        requestIdMillis: Long,
    ): HuaweiAuthOutcome {
        val requestId = HuaweiHiChain.requestIdFrom(requestIdMillis)
        val randSelf = random().copyOf(HuaweiHiChain.RAND_SALT_BYTES)
        val seed = random().copyOf(HuaweiHiChain.SEED_BYTES)

        channel.writeFrame(
            HuaweiHiChain.step1RequestFrame(
                randSelf = randSelf,
                seed = seed,
                authIdSelf = localAuthId,
                operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
                requestId = requestId,
            ),
        )
        val step1Frame = readExpecting(
            HuaweiHiChain.DEVICE_AUTH_COMMAND,
            responseTimeoutMs,
            accept = ::isJsonDeviceAuthFrame,
        )
        val step1 = try {
            HuaweiHiChain.parseStep1Response(step1Frame)
        } catch (e: DeviceConnectionException) {
            // ⚠ **先把原始字节记进日志再抛**：表侧回了我们看不懂的东西时，原文是唯一的线索
            logStep1ParseFailure(step1Frame)
            throw e
        }
        val keys = try {
            deriveKeys(
                pinCode = pinCode,
                authCode = authCode,
                seed = seed,
                randSelf = randSelf,
                randPeer = step1.randPeer,
                authIdPeer = step1.peerAuthId,
                expectedToken = step1.token,
            )
        } catch (e: DeviceConnectionException) {
            Timber.w("wearable.huawei.step 0128 op02 token=MISMATCH")
            throw e
        }
        Timber.i("wearable.huawei.step 0128 op02 token=OK")

        val step2 = exchangeStep2(keys, requestId, HuaweiHiChain.OPERATION_BIND_OR_RECONNECT)
        checkReturnCodeMac(keys.psk, step2)

        // step4（message = 19）：encResult = GCM(sessionKey, nonce4, 00000000, "hichain_iso_result")
        val step4 = HuaweiHiChain.step4Exchange(
            sessionKey = keys.sessionKey,
            authIdSelf = localAuthId,
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = requestId,
            random = random,
        )
        channel.writeFrame(step4.frame)
        val appId = awaitStep4Outcome("op02")

        return HuaweiAuthOutcome(keys = keys, appId = appId)
    }

    // ------------------------------------------------------------------ 公共片段

    /**
     * step2：**发「客户端视角」的 token**；表回**错误帧**时**换下一个候选次序再试**。
     *
     * ⚠⚠ **不能回填 step1 响应里表给的那个 token** —— 那是**服务端视角**的值
     *   （native：`IsoServerGenRandomAndToken` vs `IsoClientCheckAndGenToken`
     *   ⇒ 两边各自按「自己=self、对端=peer」拼 message ⇒ 两个 token **必然不同**）。
     *   回填服务端那个 ⇒ 表用客户端视角重算 ⇒ 对不上 ⇒ 回 `errorCode 0x3FFE`（真机实测）。
     */
    private suspend fun exchangeStep2(
        keys: HuaweiSessionKeys,
        requestId: ByteArray,
        operation: Int,
    ): HuaweiStep2Response {
        var lastErrorCode: String? = null
        for (candidate in keys.clientTokenCandidates) {
            channel.writeFrame(
                HuaweiHiChain.step2RequestFrame(
                    authIdSelf = localAuthId,
                    token = candidate,
                    operationCode = operation,
                    requestId = requestId,
                ),
            )
            val response = readExpecting(
                HuaweiHiChain.DEVICE_AUTH_COMMAND,
                responseTimeoutMs,
                accept = ::isJsonDeviceAuthFrame,
            )
            val errorCode = HuaweiHiChain.errorCodeOf(response)
            if (errorCode != null) {
                lastErrorCode = errorCode
                Timber.w(
                    "wearable.huawei.step 0128 step2 被拒 errorCode=%s（换下一个 token 顺序再试）",
                    errorCode,
                )
                continue
            }
            return HuaweiHiChain.parseStep2Response(response)
        }
        throw DeviceConnectionException(
            DeviceReason.DEVICE_NOT_POWERED,
            "step2 被手表拒绝（errorCode=$lastErrorCode）",
        )
    }

    /** `returnCodeMac` 校验（**第二个自检**；**必须完整 32 字节**）。 */
    private fun checkReturnCodeMac(psk: ByteArray, step2: HuaweiStep2Response) {
        if (!HuaweiSessionKeys.checkReturnCodeMac(psk, step2.returnCodeMac)) {
            Timber.w("wearable.huawei.step 0128 returnCodeMac=MISMATCH")
            throw DeviceConnectionException(
                DeviceReason.DEVICE_NOT_POWERED,
                "returnCodeMac 校验失败 ⇒ 派生链有误",
            )
        }
        Timber.i("wearable.huawei.step 0128 returnCodeMac=OK")
    }

    /**
     * 派生密钥（**op=0x01 与 op=0x02 的差别只在 PSK 的来源**）。
     *
     * - `authCode != null`（首配之后跑 op=0x02）⇒ PSK = `HMAC(authCode, seed)`；
     * - `authCode == null` ⇒ PSK = `HMAC(SHA256(hex(pin)), seed)`（首配 / 兼容旧路径）。
     */
    private fun deriveKeys(
        pinCode: ByteArray,
        authCode: ByteArray?,
        seed: ByteArray,
        randSelf: ByteArray,
        randPeer: ByteArray,
        authIdPeer: ByteArray,
        expectedToken: ByteArray,
    ): HuaweiSessionKeys {
        val authIdSelf = localAuthId.toByteArray(Charsets.US_ASCII)
        return if (authCode != null) {
            HuaweiSessionKeys.deriveFromKey(
                key = authCode,
                seed = seed,
                randSelf = randSelf,
                randPeer = randPeer,
                authIdSelf = authIdSelf,
                authIdPeer = authIdPeer,
                expectedToken = expectedToken,
                authCode = authCode,
            )
        } else {
            HuaweiSessionKeys.derive(
                pinCode = pinCode,
                seed = seed,
                randSelf = randSelf,
                randPeer = randPeer,
                authIdSelf = authIdSelf,
                authIdPeer = authIdPeer,
                expectedToken = expectedToken,
            )
        }
    }

    /**
     * **step4 之后只短等一下**。
     *
     * ⚠⚠ **官方实现里 step4 没有服务端响应**（表侧校验完 `encResult` 就结束）
     *   ⇒ **发完 step4 即视为成功**，**不要死等一个响应**。
     *
     * ## 等待策略
     *
     * | 情况 | 判定 |
     * |---|---|
     * | 收到 **0x0128 错误帧**（带 `errorCode` / `groupErrorMsg`） | **失败**（抛 [DeviceConnectionException]） |
     * | 收到 **0x0128 正常帧**（真机抓包里 step4 的响应就是 **appId 回显**） | 成功（顺带取回 appId） |
     * | 收到别的命令（手表主动推送） | **跳过**（继续等） |
     * | 超时（`step4SettleTimeoutMs`） | **成功**（官方即无响应） |
     * | 通道结束（IOException） | **成功**（官方即无响应） |
     *
     * @return appId（表回显时才有；否则空串）。
     */
    private suspend fun awaitStep4Outcome(tag: String): String {
        val deadlineNs = System.nanoTime() + step4SettleTimeoutMs * 1_000_000L
        while (true) {
            val remainMs = (deadlineNs - System.nanoTime()) / 1_000_000L
            if (remainMs <= 0L) {
                Timber.i("wearable.huawei.step 0128 %s step4 无响应（官方实现即无响应）⇒ 视为成功", tag)
                return ""
            }
            val frame = try {
                // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）—— 后者挂在全局
                //   `kotlinx.coroutines.DefaultExecutor` 上 ⇒ 那根线程被卡住时**超时也会失效**
                //   （真机实测：20 s 的超时迟了 343.5 s 才触发 ⇒ 连接流程挂 5 分 43 秒）。
                // ⚠ **到点返回 null**（= 没拿到帧）⇒ 这里当「step4 无响应」处理。
                deadline.within(remainMs, "0128 step4 $tag") { channel.readFrame() }
            } catch (e: IOException) {
                Timber.w("wearable.huawei.step 0128 %s step4 等待期间通道结束 ⇒ 视为成功", tag)
                return ""
            }
            if (frame == null) {
                Timber.i("wearable.huawei.step 0128 %s step4 超时无响应 ⇒ 视为成功", tag)
                return ""
            }
            if (frame.command != HuaweiHiChain.DEVICE_AUTH_COMMAND) {
                // ⚠ 跳过的帧也要留痕（真机排查全靠它）
                Timber.w(
                    "wearable.huawei.skip cmd=%04x expect=0128 len=%d",
                    frame.command,
                    frame.payload.size,
                )
                continue
            }
            val errorCode = HuaweiHiChain.errorCodeOf(frame)
            if (errorCode != null) {
                throw DeviceConnectionException(
                    DeviceReason.DEVICE_NOT_POWERED,
                    "step4 被手表拒绝（errorCode=$errorCode）",
                )
            }
            return try {
                HuaweiHiChain.parseStep4Response(frame)
            } catch (e: DeviceConnectionException) {
                Timber.w("wearable.huawei.step 0128 %s step4 响应无法解析 ⇒ 按无响应处理", tag)
                ""
            }
        }
    }

    /** 下一个 operation 的 requestId 毫秒值（**不得与上一个 operation 重复**）。 */
    private fun nextRequestIdMillis(previous: Long?): Long {
        val now = System.currentTimeMillis()
        return if (previous == null) now else maxOf(now, previous + 1)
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
        val end = if (raw.isNotEmpty() && raw.last() == 0.toByte()) raw.size - 1 else raw.size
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
     * @param accept 额外的**接受条件**（不满足 ⇒ 当噪声帧跳过）。
     * @throws DeviceConnectionException 超时未等到期望命令。
     */
    private suspend fun readExpecting(
        expectedCommand: Int,
        timeoutMs: Long,
        accept: (HuaweiFrame) -> Boolean = { true },
    ): HuaweiFrame {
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
                // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）⇒ 不依赖全局定时器线程
                //   （真机实测：那根线程被卡 342.9 s ⇒ 握手会跟着挂几分钟）。
                // ⚠ **到点返回 null**（= 没拿到帧）⇒ 下面按「表没回包」处理。
                deadline.within(remainMs, "握手 %s".format(hex4(expectedCommand))) {
                    channel.readFrame()
                }
            } catch (e: IOException) {
                throw DeviceConnectionException(
                    DeviceReason.DEVICE_NOT_POWERED,
                    "手表未响应 " + hex4(expectedCommand) + "（等待 " + timeoutMs + " ms）",
                )
            }
            if (frame == null) {
                throw DeviceConnectionException(
                    DeviceReason.DEVICE_NOT_POWERED,
                    "手表未响应 " + hex4(expectedCommand) + "（等待 " + timeoutMs + " ms）",
                )
            }
            if (frame.command == expectedCommand && accept(frame)) return frame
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
        accept: (HuaweiFrame) -> Boolean = { true },
    ): HuaweiFrame? {
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            val remainMs = (deadlineNs - System.nanoTime()) / 1_000_000L
            if (remainMs <= 0L) return null
            val frame = try {
                // ⚠⚠ 用**自有的截止时间**（不是 `withTimeout`）⇒ 不依赖全局定时器线程。
                // ⚠ **到点返回 null**（= 没拿到帧）⇒ 这里就是「软步骤没等到」。
                deadline.within(remainMs, "握手软步骤 %s".format(hex4(expectedCommand))) {
                    channel.readFrame()
                }
            } catch (e: IOException) {
                return null
            }
            if (frame == null) return null
            if (frame.command == expectedCommand && accept(frame)) return frame
            Timber.w(
                "wearable.huawei.skip cmd=%04x expect=%04x len=%d",
                frame.command,
                expectedCommand,
                frame.payload.size,
            )
        }
    }

    /**
     * **0x0128 的响应帧是不是 JSON 帧**。
     *
     * ⚠⚠ **step4 的响应（appId 回显）不是 JSON**（真机抓包：TLV 0x01 = `com.huawei.health`）
     *   ⇒ 它若**晚到**（我们已经在等 op=0x02 的 step1 响应）**绝不能**被当成 step1/step2 的响应
     *   去解析（那会让「已成功的首配」在下一步崩掉）。
     *
     * ⇒ 等 step1 / step2 / step3 的响应时**只收 JSON 帧**。
     */
    private fun isJsonDeviceAuthFrame(frame: HuaweiFrame): Boolean {
        val raw = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?.firstOrNull { it.tag == 0x01 }
            ?.value
            ?: return false
        val end = if (raw.isNotEmpty() && raw.last() == 0.toByte()) raw.size - 1 else raw.size
        return HuaweiJson.parse(String(raw, 0, end, Charsets.UTF_8)) != null
    }

    companion object {
        /** 普通步骤等响应的超时（毫秒）。 */
        const val DEFAULT_RESPONSE_TIMEOUT_MS: Long = 30_000L

        /**
         * 首配 step1 等响应的超时（毫秒）—— 比普通步骤长（要等用户在表上确认配对）。
         *
         * ⚠ **90 s**（依据 DEV §9.3 **D-97 ②** 登记的契约「首配 step1 90 s」）。
         *
         * ⚠⚠ **审查修复：STD-2-05** —— 原值是 `180_000L`（2026-11-18 真机实测订正的
         *   「用户走到表前再按确认可能超过 90 s」），与 D-97 ② 登记的「90 s」**不一致**
         *   ⇒ ⇒ **订正为 90 s**（以**已登记的契约**为准 ⇒ 不擅自改规格）。
         */
        const val DEFAULT_FIRST_PAIR_TIMEOUT_MS: Long = 90_000L

        /**
         * 0x0116（QueryAvailable）等响应的超时（毫秒）—— **短**：
         * 它是「软步骤」，等太久只是白等。
         */
        const val QUERY_AVAILABLE_TIMEOUT_MS: Long = 5_000L

        /**
         * step4 之后的「短等」时长（毫秒）。
         *
         * ⚠ **5 s**：官方实现里 step4 **没有响应** ⇒ 这个等待只是「万一表侧回了个错误帧」
         *   的兜底 ⇒ **不宜太长**（表不回时不能让界面一直转圈）。
         */
        const val DEFAULT_STEP4_SETTLE_TIMEOUT_MS: Long = 5_000L

        /** 命令字 → 四位十六进制（不带 Locale 依赖）。 */
        private fun hex4(value: Int): String =
            "0x" + value.toString(16).padStart(4, '0')
    }
}

/** op=0x01（首配）的结果。 */
private data class HuaweiBindOutcome(
    /** step3 产出的 **authCode**（32 字节长期密钥）—— op=0x02 的 PSK 来源。 */
    val authCode: ByteArray,
    /** op=0x01 这一轮的密钥（**不产出 dataKey** ⇒ 只作诊断）。 */
    val keys: HuaweiSessionKeys,
    /** step4 响应回显的 appId（没有响应 ⇒ 空串）。 */
    val appId: String,
    /** 本轮 operation 的 requestId 毫秒值（下一轮要避开它）。 */
    val requestIdMillis: Long,
)

/** op=0x02（认证）的结果。 */
private data class HuaweiAuthOutcome(
    /** op=0x02 的密钥（**含业务数据通道的 dataKey**）。 */
    val keys: HuaweiSessionKeys,
    /** step4 响应回显的 appId（没有响应 ⇒ 空串）。 */
    val appId: String,
)

/** 握手完成的结果。 */
data class HuaweiHandshakeResult(
    /** 0x0101 的协商结果。 */
    val linkParams: HuaweiLinkParams,
    /** 0x0133 的协商结果（设备 authId / MAC）。 */
    val negotiation: HuaweiNegotiationResult,
    /** 派生出的密钥材料（**op=0x02 的那份** ⇒ 业务数据通道用）。 */
    val keys: HuaweiSessionKeys,
    /** step4 响应回显的 appId（真机 = `com.huawei.health`；没有响应 ⇒ 空串）。 */
    val appId: String,
    /** op=0x01 首配那一轮的密钥（**没跑首配 ⇒ null**）。 */
    val bindKeys: HuaweiSessionKeys? = null,
    /**
     * **本次新签发的 authCode**（op=0x01 首配 step3 产出，32 字节长期密钥）。
     *
     * ⚠ **没跑首配 ⇒ null**（用的是编排层给的旧凭据 ⇒ 没有新的可存）。
     * ⚠ **编排层（`:core:data`）据此持久化**（驱动不碰 DataStore）。
     */
    val issuedAuthCode: ByteArray? = null,
)
