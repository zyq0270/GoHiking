package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceCredential
import com.gohiking.core.wearable.driver.DeviceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.security.SecureRandom

/**
 * **华为会话**（[DeviceSession] 实现）。
 *
 * ## ⚠ 已知与未知的边界
 *
 * | 项 | 状态 |
 * |---|---|
 * | RFCOMM 连接 / HiChain3 握手 / 加密通道 | ✅ 已打通 |
 * | **业务数据通道的解密** | ✅ **已打通**（真机实测的加密帧能解开 ⇒ 见 [decryptIfNeeded]） |
 * | **业务命令的语义** | ❌ **未确证**（载荷解开了，但**结构还没摸清**）⇒ **不产出猜出来的样本** |
 * | **开测量** | ❌ 没有确证过的命令 ⇒ `startMeasurement` 一律返回 `false` |
 *
 * ⚠ **PRD 红线：数据不编造** ⇒ 解析到**未知**命令时**只记一条日志**（命令字 + 长度，
 * **不含载荷内容**），**不产出样本**。
 *
 * ⚠ **`linkLost` 是简化实现**：通道接口（D2a）**没有断链信号** ⇒ 这里用 `emptyFlow()`
 * （**断链不会触发上层重连**）⇒ 真机复测时需要补（见 D-95 的遗留项）。
 */
class HuaweiSession(
    override val device: HealthDevice,
    override val vendorId: String = HuaweiHealthDriver.VENDOR_ID,
    private val channel: HuaweiChannel,
    private val keys: HuaweiSessionKeys,
    /**
     * **本次新签发的长期凭据**（首配 step3 产出的 authCode）⇒ **编排层负责持久化**。
     *
     * ⚠ 只有**跑过首配**才有（重连用的是旧凭据 ⇒ 没有新的可存 ⇒ null）。
     */
    override val issuedCredential: DeviceCredential? = null,
) : DeviceSession {

    /** 标准服务自己持续推 ⇒ **没有测量窗口概念** ⇒ `null`（D-87 ②）。 */
    override val measurementRenewalMs: Long? = null

    /**
     * 断链信号。
     *
     * ⚠ **简化实现**：通道接口目前**没有断链信号** ⇒ 空流（**断链不会触发上层重连**）。
     */
    override val linkLost: Flow<Unit> = emptyFlow()

    /**
     * 样本流：持续读帧 → **解密**（加密容器）→ 解析业务命令 → 产出样本。
     *
     * ⚠ **未知命令 ⇒ 只记日志、不产出样本**（不猜语义、不编造数据）。
     */
    override fun samples(): Flow<HealthSample> = flow {
        while (true) {
            val frame = try {
                channel.readFrame()
            } catch (e: Exception) {
                // 通道结束（对端断开 / 本地关闭）⇒ 结束流（**不抛给上层**）
                Timber.w("wearable.huawei.fail 读取帧结束：%s", e.message)
                return@flow
            }
            val decrypted = decryptIfNeeded(frame) ?: continue
            val payload = decrypted.payload()
            val samples = parseSamples(frame.command, payload)
            if (samples.isEmpty()) {
                // ⚠ 未知命令 ⇒ 记命令字与长度（**不记载荷内容**）
                Timber.i("wearable.huawei.frame cmd=%04x len=%d", frame.command, payload.raw.size)
                continue
            }
            for (sample in samples) {
                emit(sample)
            }
        }
    }

    /**
     * 开测量。
     *
     * ⚠ **当前没有任何确证过的业务命令** ⇒ 一律返回 `false`
     * （**不能假装开了** —— 上层会以为在采集，实际没有数据）。
     */
    override suspend fun startMeasurement(capability: HealthCapability): Boolean {
        Timber.w("wearable.huawei.frame startMeasurement 未实现（能力=%s）", capability)
        return false
    }

    /**
     * **跑官方关联收尾序列**（握手成功后调用）。
     *
     * ## 为什么需要它
     *
     * 握手只完成「互相认证」；手表要收到设备信息 / 时间 / 能力 / 位图 / 账号 /
     * 主设备 / 表状态这一串业务命令，才会离开「扫描手表二维码添加设备」的配对界面。
     *
     * ## 容错（**收尾失败绝不阻断连接**）
     *
     * - 写失败 ⇒ 记日志、**继续下一条**；
     * - `awaitResponse` 的命令**等不到回包**（超时 / 读帧失败）⇒ 记
     *   `wearable.huawei.tail cmd=%04x timeout`、**不抛异常**、继续；
     * - `0x0131` 的位图**只能来自 `0x0137` 的响应** ⇒ 拿不到就**跳过并 warn**，
     *   **绝不编造位图**。
     *
     * @param accountId 华为账号 ID（`huid`；`null` = 没登录）。
     * @param deviceName 主设备名（`0x013E` 用）。
     * @param responseTimeoutMs 单步等回包的超时（默认 [ASSOCIATION_RESPONSE_TIMEOUT_MS]）。
     * @return 每一步的执行结果（**包括被跳过的步骤**）。
     */
    suspend fun runAssociation(
        accountId: String?,
        deviceName: String,
        responseTimeoutMs: Long = ASSOCIATION_RESPONSE_TIMEOUT_MS,
    ): List<HuaweiAssociationOutcome> {
        val outcomes = mutableListOf<HuaweiAssociationOutcome>()
        // `0x0137` 响应里的位图（原始字节）—— 给 `0x0131` 用；没拿到就保持 null
        var bitmap: ByteArray? = null
        val steps = HuaweiAssociationTail.steps(accountId = accountId, deviceName = deviceName)
        Timber.i("wearable.huawei.tail start steps=%d", steps.size)

        for (step in steps) {
            // ⚠ `0x0131` 的载荷在 steps() 里只是占位（位图来自响应）
            val payload = if (step.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP) {
                val known = bitmap
                if (known == null || known.isEmpty()) {
                    Timber.w(
                        "wearable.huawei.tail cmd=%04x skipped（0x0137 没给位图 ⇒ 不编造）",
                        step.command,
                    )
                    outcomes += HuaweiAssociationOutcome(
                        command = step.command,
                        resultCode = null,
                        skipped = true,
                        reason = "无 0x0137 位图",
                    )
                    continue
                }
                HuaweiBusinessCommand.setBitmapPayload(known)
            } else {
                step.payload
            }

            try {
                sendCommand(step.command, payload)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // ⚠ 单步写失败 ⇒ 记日志后继续（不阻断整串收尾）
                Timber.w("wearable.huawei.tail cmd=%04x write failed：%s", step.command, e.message)
                outcomes += HuaweiAssociationOutcome(
                    command = step.command,
                    resultCode = null,
                    skipped = false,
                    reason = "写失败：${e.message}",
                )
                continue
            }

            if (!step.awaitResponse) {
                // 官方不回包 / 未确证有响应 ⇒ 发了就当成了
                outcomes += HuaweiAssociationOutcome(step.command, null, skipped = false, reason = null)
                continue
            }

            val response = awaitResponseOrNull(step.command, responseTimeoutMs)
            if (response == null) {
                Timber.w("wearable.huawei.tail cmd=%04x timeout", step.command)
                outcomes += HuaweiAssociationOutcome(
                    command = step.command,
                    resultCode = null,
                    skipped = false,
                    reason = "无响应（超时 / 读帧失败）",
                )
                continue
            }

            val resultCode = HuaweiBusinessCommand.parseResultCode(response)
            if (step.command == HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP) {
                // ⚠ 解析只用于**诊断与校验**：真正给 0x0131 的是原始位图字节
                val bits = HuaweiBusinessCommand.parseExtendedBitmap(response)
                val bytes = bitmapBytesOf(response)
                if (bytes == null || bytes.isEmpty()) {
                    Timber.w(
                        "wearable.huawei.tail cmd=%04x 响应里没有位图 ⇒ 0x0131 将被跳过",
                        step.command,
                    )
                } else {
                    bitmap = bytes
                    Timber.i(
                        "wearable.huawei.tail cmd=%04x bitmap len=%d bits=%d",
                        step.command,
                        bytes.size,
                        bits.size,
                    )
                }
            }
            outcomes += HuaweiAssociationOutcome(
                command = step.command,
                resultCode = resultCode,
                skipped = false,
                reason = null,
            )
        }
        return outcomes
    }

    /** 关闭会话（**幂等**）：关通道（连带关传输层）。 */
    override fun close() {
        channel.close()
    }

    /**
     * **发一条业务命令**（加密信封 + 写帧）。
     *
     * - IV = **16 字节全随机**（type=4 设备 ⇒ 每帧重新随机；**同一 IV 复用 = GCM 灾难**）；
     * - 信封由 [HuaweiCryptoChannel.encrypt] 拼（`0x7c/0x7d/0x7e` + 命令字 2 字节），
     *   **不另写一份**；
     * - 日志**只打命令字与明文长度**（**绝不打明文内容**）。
     */
    private suspend fun sendCommand(command: Int, payload: ByteArray) {
        val iv = ByteArray(HuaweiCryptoChannel.IV_BYTES)
        IV_RANDOM.nextBytes(iv)
        val frame = HuaweiCryptoChannel.encrypt(
            dataKey = keys.dataKey,
            command = command,
            plainTlvPayload = payload,
            iv = iv,
        )
        channel.writeFrame(frame)
        Timber.i("wearable.huawei.tx cmd=%04x len=%d", command, payload.size)
    }

    /**
     * 等一条**指定命令**的回包（超时 / 读失败 ⇒ `null`，**不抛异常**）。
     *
     * 收到别的心跳 / 推送帧 ⇒ **继续读**（它们不是这一条的响应）。
     */
    private suspend fun awaitResponseOrNull(command: Int, timeoutMs: Long): ByteArray? = try {
        // ⚠ 用 withTimeoutOrNull 而不是 withTimeout：超时是**预期分支**
        //   （收尾序列不该因为表侧不回包就把整串打断）
        withTimeoutOrNull(timeoutMs) {
            var result: ByteArray? = null
            while (result == null) {
                val frame = channel.readFrame()
                if (frame.command != command) {
                    Timber.i(
                        "wearable.huawei.tail 跳过非响应帧 cmd=%04x（等 %04x）",
                        frame.command,
                        command,
                    )
                    continue
                }
                val decrypted = decryptIfNeeded(frame)
                if (decrypted == null) {
                    // ⚠ 解密失败 = 本步失败 ⇒ 交给调用方记 outcome
                    Timber.w("wearable.huawei.tail cmd=%04x 解密失败 ⇒ 本步无响应", command)
                    return@withTimeoutOrNull null
                }
                result = responsePayload(decrypted, command)
            }
            result
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // 通道断开 / 读帧异常 ⇒ 视同「没有响应」（**不阻断收尾**）
        Timber.w("wearable.huawei.tail cmd=%04x 读帧失败：%s", command, e.message)
        null
    }

    /**
     * 从解出来的帧里取**业务响应载荷**（命令字之后的部分）。
     *
     * - **明文帧**：帧层已剥掉命令字 ⇒ 载荷就是 TLV；
     * - **加密帧**：明文通常自带命令字（与请求同字）⇒ 一致时剥掉；
     *   不一致时按整串 TLV 用（**保留原始字节，不猜结构**）。
     */
    private fun responsePayload(frame: DecryptedFrame, expectedCommand: Int): ByteArray =
        when (frame) {
            is DecryptedFrame.Plain -> frame.bytes
            is DecryptedFrame.Encrypted -> {
                val payload = frame.payload()
                if (payload.commandWord == expectedCommand) payload.body else payload.raw
            }
        }

    /**
     * 取 `0x0137` 响应里的**原始位图字节**（`tag=0x01` 的值）。
     *
     * ⚠ 与 [HuaweiBusinessCommand.parseExtendedBitmap] 同一个 TLV 口径；
     * 后者返回「置位的 bit 序号全集」，**无法还原尾部的零字节**
     * ⇒ 给 `0x0131` 用**原始字节**，不自己重建位图。
     */
    private fun bitmapBytesOf(payload: ByteArray): ByteArray? {
        val tlvs = HuaweiTlvCodec.parse(payload) ?: return null
        // 0x0137 响应：TLV tag=0x01 的值就是位图（见 parseExtendedBitmap）
        return HuaweiTlvCodec.find(tlvs, 0x01)?.value
    }

    /**
     * 解密一帧（**只有加密容器才解**）。
     *
     * ## 判定与流程（2026-11-18 真机实测）
     *
     * 1. **判定**：TLV 里**同时有** `0x7c` / `0x7d` / `0x7e` ⇒ **加密帧**；
     *    否则 ⇒ 明文帧（载荷原样返回）；
     * 2. **算法**：`0x7c` 的值（**1 = AES-GCM**；其它 ⇒ 记日志「未知算法」并**放弃**，**不崩**）；
     * 3. **解密**：**先 `dataKey`，解不开再试 `sessionKey`** ⇒ 日志里记**命中哪个密钥**；
     * 4. **失败**：记日志、**丢弃这一帧**（不产出任何东西）。
     *
     * @return 这一帧的明文；**解密失败 ⇒ null**（丢弃该帧）。
     */
    private fun decryptIfNeeded(frame: HuaweiFrame): DecryptedFrame? {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes) ?: return null
        if (!HuaweiEncryptedEnvelopeCodec.isEncrypted(tlvs)) {
            // 明文帧：载荷（去掉命令字）就是业务 TLV
            // ⚠ 命令字**已被帧层剥掉** ⇒ 这里**没有内层命令字**（别把第一个 TLV 的头两字节当命令字）
            return DecryptedFrame.Plain(frame.tlvBytes)
        }
        val envelope = HuaweiEncryptedEnvelopeCodec.of(tlvs)
        if (envelope == null) {
            Timber.w("wearable.huawei.fail cmd=%04x 信封解析失败 ⇒ 放弃这一帧", frame.command)
            return null
        }
        return when (val outcome = HuaweiDataChannel.decrypt(envelope, keys.dataKey, keys.sessionKey)) {
            is HuaweiDecryptOutcome.Decrypted -> {
                logDecrypted(frame.command, outcome)
                DecryptedFrame.Encrypted(outcome.plain)
            }
            is HuaweiDecryptOutcome.UnknownAlgorithm -> {
                // ⚠ 未知算法 ⇒ **放弃**（不猜、不崩）
                Timber.w(
                    "wearable.huawei.enc cmd=%04x algo=%d 未知算法 ⇒ 放弃解密",
                    frame.command,
                    outcome.algorithm,
                )
                null
            }
            is HuaweiDecryptOutcome.Failed -> {
                Timber.w("wearable.huawei.fail cmd=%04x 解密失败：%s", frame.command, outcome.reason)
                null
            }
        }
    }

    /**
     * **一帧解完之后的样子**（区分「明文帧」与「加密帧解出来的明文」）。
     *
     * ⚠ 两者**载荷的来源不同** ⇒ **内层命令字的有无也不同**（见 [HuaweiPlainPayload]）。
     */
    private sealed interface DecryptedFrame {

        /** 这一帧的载荷。 */
        fun payload(): HuaweiPlainPayload

        /** **明文帧**：命令字已被帧层剥掉 ⇒ 载荷就是业务 TLV。 */
        data class Plain(val bytes: ByteArray) : DecryptedFrame {
            override fun payload(): HuaweiPlainPayload = HuaweiPlainPayload.ofTlv(bytes)
        }

        /** **加密帧**：解出来的明文 ⇒ **可能有内层命令字**（假设 A）。 */
        data class Encrypted(val bytes: ByteArray) : DecryptedFrame {
            override fun payload(): HuaweiPlainPayload = HuaweiPlainPayload.of(bytes)
        }
    }

    /**
     * 记一条**解密成功**的日志（**业务明文**，不是密钥 ⇒ 可以打）。
     *
     * ⚠ **绝不**打 `sessionKey` / `dataKey` / `pinCode` / `authCode` 的**值**
     * （仓库纪律：只打长度与校验结果）⇒ 这里只打**命中的密钥名**。
     *
     * 日志格式（抓真机数据用）：
     * `wearable.huawei.enc cmd=%04x key=%s layout=%s plain=%s text=%s %s`
     */
    private fun logDecrypted(command: Int, outcome: HuaweiDecryptOutcome.Decrypted) {
        val payload = HuaweiPlainPayload.of(outcome.plain)
        Timber.i(
            "wearable.huawei.enc cmd=%04x key=%s layout=%s plain=%s text=%s %s",
            command,
            outcome.keyName,
            outcome.layout.wire,
            payload.hex(),
            payload.printableText(),
            payload.describe(),
        )
    }

    /**
     * 解析业务命令 → 样本。
     *
     * ⚠ **当前为空**（业务命令语义未确证）⇒ **一律不产出样本**。
     */
    private fun parseSamples(command: Int, payload: HuaweiPlainPayload): List<HealthSample> =
        HuaweiHealthCommands.parse(command, payload)

    companion object {

        /** 收尾序列**单步等回包**的默认超时（毫秒）。 */
        const val ASSOCIATION_RESPONSE_TIMEOUT_MS: Long = 3_000

        /**
         * IV 随机源（**进程内共享**；[SecureRandom] 每次新建开销大）。
         *
         * ⚠ **共用随机源 ≠ 共用 IV**：每个 IV 都重新 `nextBytes` ⇒ 不复用。
         */
        private val IV_RANDOM: SecureRandom = SecureRandom()

        /**
         * 构造一条样本（**确证语义后**才用；当前没有命令能走到这里）。
         *
         * ⚠ **来源留空 / 未标注**：`sourceId` 取缺省的 `UNKNOWN_SOURCE_ID`、`sourceName` = null
         * ⇒ 来源列的接线是**仲裁层 A3** 的活（**不是本驱动**）⇒ 这里**不编**来源。
         */
        fun sample(
            capability: HealthCapability,
            value: Double,
            receivedAtMs: Long,
        ): HealthSample = HealthSample(
            capability = capability,
            value = value,
            // ⚠ 标准服务不带设备时钟 ⇒ measuredAtMs 为 null（D-77 ③）
            measuredAtMs = null,
            receivedAtMs = receivedAtMs,
            origin = SampleOrigin.DEVICE_STREAM,
        )
    }
}

/**
 * **已确证的业务命令表**。
 *
 * ⚠ **当前为空** —— 载荷**虽然能解开了**（2026-11-18 真机实测），但**真实结构还没摸清**
 * （华为的载荷是不是 TLV、字段怎么排，**都还是假设**）⇒ **不登记任何命令** ⇒
 * 会话对所有帧都走「未知命令 ⇒ 只记日志、不产出样本」。
 *
 * ⇒ **确证一条命令后在此登记**（命令字 → 解析器），会话无需改动。
 *
 * ## 命令字取哪个？
 *
 * - **加密帧**：外层命令字是**通道命令**（如 `0x1f01`）⇒ 真正的业务命令字在
 *   **解出来的明文前 2 字节** ⇒ 用**内层**的；
 * - **明文帧**：明文就是载荷 ⇒ 没有内层命令字 ⇒ 用**外层**的。
 */
object HuaweiHealthCommands {

    /** 已确证语义的命令字 → 解析器（**当前为空**）。 */
    val PARSERS: Map<Int, (HuaweiPlainPayload) -> List<HealthSample>> = emptyMap()

    /** 已确证的业务能力（**当前为空** ⇒ `startMeasurement` 一律 `false`）。 */
    val CONFIRMED_CAPABILITIES: Set<HealthCapability> = emptySet()

    /**
     * 解析一帧业务命令。
     *
     * @param outerCommand 外层（帧头）命令字。
     * @param payload 解密后的明文载荷（**内含假设 A 的命令字**）。
     * @return 样本列表；**命令未确证 ⇒ 空列表**（调用方记日志并跳过）。
     */
    fun parse(outerCommand: Int, payload: HuaweiPlainPayload): List<HealthSample> {
        val command = payload.commandWord ?: outerCommand
        return PARSERS[command]?.invoke(payload) ?: emptyList()
    }
}

/**
 * **关联收尾序列里一步的结果**。
 *
 * @property command 命令字。
 * @property resultCode 表侧的结果码（`100000` = 成功）；**没等回包 / 没解出 ⇒ null**。
 * @property skipped 这一步**被主动跳过**（如 `0x0131` 拿不到位图）。
 * @property reason 跳过 / 失败的原因（成功且未跳过 ⇒ `null`）。
 */
data class HuaweiAssociationOutcome(
    val command: Int,
    val resultCode: Int?,
    val skipped: Boolean,
    val reason: String?,
)
