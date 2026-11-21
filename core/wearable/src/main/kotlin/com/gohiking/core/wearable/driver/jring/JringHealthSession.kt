package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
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
 * @property initialSnapshots 握手阶段已经拿到、但订阅者还没到场的回包（当前是电量 `0x0B`）。
 *   ⚠ `link.frames` 是 `replay = 0` 的热流 ⇒ 握手期读到的电量**必然**被丢掉，
 *   这是「电量永远为 null」的根因；这里用一个 `replay = 1` 的补发流把它接住。
 */
internal class JringHealthSession(
    override val device: HealthDevice,
    private val link: JringHealthLink,
    private val deviceClockTrusted: Boolean,
    private val initialSnapshots: List<ByteArray> = emptyList(),
    private val clock: () -> Long = System::currentTimeMillis,
) : DeviceSession {

    /** 认领本会话的驱动（**非空** = 已认领；见 [DeviceSession.vendorId]）。 */
    override val vendorId: String = JringHealthDriver.VENDOR_ID

    /** 握手期回包的补发槽（`replay = 1` ⇒ 首个订阅者一定收到，晚到的订阅者也不会漏）。 */
    private val pendingSnapshots = MutableSharedFlow<ByteArray>(replay = 1)

    init {
        initialSnapshots.forEach { pendingSnapshots.tryEmit(it) }
    }

    override val linkLost: Flow<Unit> get() = link.linkLost

    /**
     * 心率窗口 180 s ⇒ 续开间隔取 5/6（**150 s**）：留 30 s 余量给 BLE 排队与重试，
     * 避免正好卡在窗口边界上「关—开」抖动。
     */
    override val measurementRenewalMs: Long =
        RingCommand.HEART_RATE_WINDOW_SECONDS * 1000L * RENEWAL_MARGIN_NUMERATOR / RENEWAL_MARGIN_DENOMINATOR

    override fun samples(): Flow<HealthSample> = merge(link.frames, pendingSnapshots)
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

        // 电量是快照：按需查询。回包同时会走 link.frames ⇒ 已订阅的 samples() 自然收到样本
        HealthCapability.BATTERY -> link.request(
            RingCommand.GetDeviceBattery,
            RingResponseParser.CODE_BATTERY,
        ) != null

        // 设备信息是连接阶段读到的，不存在「开测量」
        // ⚠ 戒指**不报**睡眠 / 压力 / 体温（2026-11-18 扩展能力集合后新增的三项）⇒ 无对应命令
        HealthCapability.DEVICE_INFO,
        HealthCapability.UNKNOWN,
        HealthCapability.SLEEP,
        HealthCapability.STRESS,
        HealthCapability.TEMPERATURE,
        // ⚠ 戒指的步数随 0x03 今日汇总 / 心率历史块的步数字段一起上报（**不是独立测量**）
        //   ⇒ 由仲裁把「设备步数」与「手机计步链」一起选源，**这里不开测量窗口**。
        HealthCapability.STEPS,
        // ⚠ 戒指**不报**活动距离 / 活动卡路里（PRD F-WEAR-46/47 是华为表的能力）⇒ 无对应命令
        HealthCapability.DISTANCE,
        HealthCapability.CALORIES,
        // ⚠⚠ **血压本轮不开启**。
        //   JRing 协议层**其实能解析血压**（`RingCommand.SET_BLOOD_PRESSURE_MODE(0x23)` +
        //   `RingResponse.CompositeMeasurement` 带 `systolic` / `diastolic`，
        //   见 `driver/jring/RingResponseParser.kt`），
        //   但本会话的 `toSamples` **把血压丢掉了**（只产心率 + 血氧）⇒ ⇒ 协议层有、
        //   **产出侧没有** ⇒ 这里**保守返回 `false`**（不改 JRing 既有行为、不改它的产出）。
        //   ⚠ 待**血压口径与真机验证**坐实后再开启（⚠ 血压是**双值** ⇒ 落库形态也要一并定）。
        HealthCapability.BLOOD_PRESSURE,
        -> false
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

    private companion object {
        /** 续开间隔 = 窗口 × 5/6（150 s / 180 s），留 30 s 余量防边界抖动。 */
        const val RENEWAL_MARGIN_NUMERATOR: Long = 5
        const val RENEWAL_MARGIN_DENOMINATOR: Long = 6
    }
}
