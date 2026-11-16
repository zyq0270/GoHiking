package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform

/**
 * JRing 会话（§5 的 [DeviceSession] 实现）。
 *
 * - **实时流 + 快照走同一个流**（§5）：心率帧 / 复合测量帧 / 血氧帧 / 电量回包都从这里出去；
 * - **ACK 回显不算数据**（教训 3）：靠 [JringHealthLink.isAckEcho] 过滤；
 * - **「设备没上报」与「值是 0」可区分**（教训 6）：值为 0 ⇒ 落成 `value = null`。
 *
 * @property deviceClockTrusted 设备时钟是否已同步并复读确认（§6.1）。
 *   不可信 ⇒ 样本的 `measuredAtMs` 一律为 null（§7.2：未判定可信的时间戳不渲染）。
 */
internal class JringHealthSession(
    override val device: HealthDevice,
    private val link: JringHealthLink,
    private val deviceClockTrusted: Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) : DeviceSession {
    override fun samples(): Flow<HealthSample> = link.frames
        .filterNot { link.isAckEcho(it) }
        .transform { frame ->
            toSamples(frame).forEach { sample -> emit(sample) }
        }
        // BLE 回调落在 binder 线程 ⇒ 解析切到默认调度器（§10「已知的实现陷阱」）
        .flowOn(Dispatchers.Default)

    override suspend fun startMeasurement(capability: HealthCapability): Boolean = when (capability) {
        // 0x14 开心率测量（窗口 180 s，官方 App 同款）
        HealthCapability.HEART_RATE -> link.awaitAck(
            RingCommand.SetHeartRate(
                enabled = true,
                windowSeconds = RingCommand.HEART_RATE_WINDOW_SECONDS,
            ),
        )

        // 0x3E 开实时血氧（随后推 0x3F 帧）
        HealthCapability.SPO2 -> link.awaitAck(RingCommand.SetBloodOxygenMode(enabled = true))

        // 电量是快照：按需查询
        HealthCapability.BATTERY -> link.request(
            RingCommand.GetDeviceBattery,
            RingResponseParser.CODE_BATTERY,
        ) != null

        // 设备信息是连接阶段读到的，不存在「开测量」
        HealthCapability.DEVICE_INFO, HealthCapability.UNKNOWN -> false
    }

    override fun close() {
        link.close()
    }

    /** 把一帧回包转成领域样本（与 v1 的四个健康能力对齐）。 */
    private fun toSamples(frame: ByteArray): List<HealthSample> {
        val receivedAtMs = clock()
        return when (val response = RingResponseParser.parse(frame)) {
            is RingResponse.HeartRate -> listOf(
                sample(
                    capability = HealthCapability.HEART_RATE,
                    value = response.bpm,
                    measuredAtMs = response.timestampSeconds,
                    receivedAtMs = receivedAtMs,
                    origin = SampleOrigin.DEVICE_STREAM,
                ),
            )

            is RingResponse.CompositeMeasurement -> listOf(
                sample(
                    capability = HealthCapability.HEART_RATE,
                    value = response.heartRate,
                    measuredAtMs = null,
                    receivedAtMs = receivedAtMs,
                    origin = SampleOrigin.DEVICE_STREAM,
                ),
                sample(
                    capability = HealthCapability.SPO2,
                    value = response.spo2,
                    measuredAtMs = null,
                    receivedAtMs = receivedAtMs,
                    origin = SampleOrigin.DEVICE_STREAM,
                ),
            )

            is RingResponse.BloodOxygen -> listOf(
                sample(
                    capability = HealthCapability.SPO2,
                    value = response.spo2,
                    measuredAtMs = null,
                    receivedAtMs = receivedAtMs,
                    origin = SampleOrigin.DEVICE_STREAM,
                ),
            )

            is RingResponse.Battery -> listOf(
                sample(
                    capability = HealthCapability.BATTERY,
                    value = response.percent,
                    measuredAtMs = null,
                    receivedAtMs = receivedAtMs,
                    origin = SampleOrigin.DEVICE_SNAPSHOT,
                ),
            )

            is RingResponse.OxygenOffline -> response.values.map { value ->
                sample(
                    capability = HealthCapability.SPO2,
                    value = value,
                    measuredAtMs = response.timestampSeconds,
                    receivedAtMs = receivedAtMs,
                    origin = SampleOrigin.DEVICE_SNAPSHOT,
                )
            }

            // 其余回包（运动数据 / 心电 / 功能位图 / 设备信息）v1 没有对应健康能力 ⇒ 不产出样本
            else -> emptyList()
        }
    }

    /**
     * 造一条样本。
     *
     * @param value 设备上报值；**0 视为「没上报」⇒ null**（教训 6）。
     * @param measuredAtMs 设备侧时间（epoch 秒 → 毫秒）；设备时钟不可信时置 null。
     */
    private fun sample(
        capability: HealthCapability,
        value: Int,
        measuredAtMs: Long?,
        receivedAtMs: Long,
        origin: SampleOrigin,
    ): HealthSample = HealthSample(
        capability = capability,
        value = if (value > 0) value.toDouble() else null,
        measuredAtMs = if (deviceClockTrusted) measuredAtMs?.times(1000L) else null,
        receivedAtMs = receivedAtMs,
        origin = origin,
    )
}
