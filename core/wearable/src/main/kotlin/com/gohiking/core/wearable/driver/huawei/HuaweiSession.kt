package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import timber.log.Timber

/**
 * **华为会话**（[DeviceSession] 实现）。
 *
 * ## ⚠ 已知与未知的边界（**本批次只打通链路**）
 *
 * | 项 | 状态 |
 * |---|---|
 * | RFCOMM 连接 / HiChain3 握手 / 加密通道 | ✅ 已打通 |
 * | **业务命令的语义** | ❌ **未确证**（真实载荷从未解密过）⇒ **不产出猜出来的样本** |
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
            val plain = decryptIfNeeded(frame) ?: continue
            val samples = parseSamples(frame.command, plain)
            if (samples.isEmpty()) {
                // ⚠ 未知命令 ⇒ 记命令字与长度（**不记载荷内容**）
                Timber.i("wearable.huawei.frame cmd=%04x len=%d", frame.command, plain.size)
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

    /** 关闭会话（**幂等**）：关通道（连带关传输层）。 */
    override fun close() {
        channel.close()
    }

    /**
     * 解密一帧（**只有加密容器才解**）。
     *
     * @return 明文 TLV 字节；**不是加密容器** ⇒ 原样返回载荷；**解密失败 ⇒ null**（丢弃该帧）。
     */
    private fun decryptIfNeeded(frame: HuaweiFrame): ByteArray? {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes) ?: return null
        val isEncrypted = tlvs.any { it.tag == HuaweiCryptoChannel.TAG_ALGORITHM }
        if (!isEncrypted) {
            // 明文帧：载荷（去掉命令字）就是业务 TLV
            return frame.tlvBytes
        }
        return HuaweiCryptoChannel.decrypt(keys.dataKey, frame)
    }

    /**
     * 解析业务命令 → 样本。
     *
     * ⚠ **当前为空**（业务命令语义未确证）⇒ **一律不产出样本**。
     */
    private fun parseSamples(command: Int, plain: ByteArray): List<HealthSample> =
        HuaweiHealthCommands.parse(command, plain)

    companion object {

        /** 构造一条样本（**确证语义后**才用；当前没有命令能走到这里）。 */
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
 * ⚠ **当前为空** —— 真实载荷从未解密过（华为的 protobuf 报文字段语义未确证）⇒
 * **不登记任何命令** ⇒ 会话对所有帧都走「未知命令 ⇒ 只记日志、不产出样本」。
 *
 * ⇒ **确证一条命令后在此登记**（命令字 → 解析器），会话无需改动。
 */
object HuaweiHealthCommands {

    /** 已确证语义的命令字 → 解析器（**当前为空**）。 */
    val PARSERS: Map<Int, (ByteArray) -> List<HealthSample>> = emptyMap()

    /** 已确证的业务能力（**当前为空** ⇒ `startMeasurement` 一律 `false`）。 */
    val CONFIRMED_CAPABILITIES: Set<HealthCapability> = emptySet()

    /**
     * 解析一帧业务命令。
     *
     * @return 样本列表；**命令未确证 ⇒ 空列表**（调用方记日志并跳过）。
     */
    fun parse(command: Int, plain: ByteArray): List<HealthSample> =
        PARSERS[command]?.invoke(plain) ?: emptyList()
}
