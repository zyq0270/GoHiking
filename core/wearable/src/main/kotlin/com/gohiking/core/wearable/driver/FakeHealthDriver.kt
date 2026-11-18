package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow

/**
 * [HealthDriver] 的测试替身（DEV D-29：假实现放 **main 源集**，镜像 `FakeAltitudeFuser`）。
 *
 * 放 main 源集是为了让 `core:data` 等下游模块的单测也能引用（本工程尚未建立 testFixtures）；
 * 生产路径一律走真实驱动。
 *
 * 可编排的维度：
 * - [discover] 返回哪些设备 / 失败原因；
 * - [connect] 返回哪种会话；
 * - 会话吐出的样本序列（[FakeHealthSession] + [FakeHealthSamples]）。
 */
class FakeHealthDriver(
    private val devices: List<HealthDevice> = listOf(DEFAULT_DEVICE),
    private val discoveryFailure: DeviceReason? = null,
    private val sessionFactory: (HealthDevice) -> DeviceSession = { FakeHealthSession(device = it) },
) : HealthDriver {

    override val vendorId: String = VENDOR_ID

    /** 每次 discover() 的调用记录（断言用）。 */
    var discoverCount: Int = 0
        private set

    /** 每次 connect() 的调用记录（断言用）。 */
    val connectedDevices: MutableList<HealthDevice> = mutableListOf()

    override suspend fun discover(): DeviceDiscoveryResult {
        discoverCount++
        return DeviceDiscoveryResult(devices = devices, failure = discoveryFailure)
    }

    override suspend fun connect(device: HealthDevice): DeviceSession {
        connectedDevices += device
        return sessionFactory(device)
    }

    companion object {
        /** 驱动标识（**唯一口径**：驱动与会话都用它）。 */
        const val VENDOR_ID: String = "fake"

        /** 默认假设备：四项健康能力齐备，连接态 [DeviceConnectionState.IDLE]。 */
        val DEFAULT_DEVICE: HealthDevice = HealthDevice(
            deviceId = "fake-device-0001",
            vendorId = VENDOR_ID,
            modelName = "Fake Band",
            identity = null,
            firmwareVersion = 1,
            capabilities = setOf(
                HealthCapability.HEART_RATE,
                HealthCapability.SPO2,
                HealthCapability.BATTERY,
                HealthCapability.DEVICE_INFO,
            ),
            connection = DeviceConnectionState.IDLE,
        )
    }
}

/**
 * [DeviceSession] 的测试替身（DEV D-29）。
 *
 * @param sampleSource 样本流（实时流 + 快照都走这一个流）。
 * @param renewalIntervalMs 「测量窗口」的续开间隔；null = 不需要续开（默认，模拟标准 BLE 服务）。
 */
class FakeHealthSession(
    override val device: HealthDevice,
    private val sampleSource: Flow<HealthSample> = emptyFlow(),
    override val measurementRenewalMs: Long? = null,
) : DeviceSession {

    /** 认领本会话的驱动（**非空** = 已认领；见 [DeviceSession.vendorId]）。 */
    override val vendorId: String = FakeHealthDriver.VENDOR_ID

    /** 每次 [startMeasurement] 的调用记录（断言用）。 */
    val startedMeasurements: MutableList<HealthCapability> = mutableListOf()

    /** 是否已关闭（断言资源释放用）。 */
    var closed: Boolean = false
        private set

    private val linkLostEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override val linkLost: Flow<Unit> = linkLostEvents.asSharedFlow()

    override fun samples(): Flow<HealthSample> = sampleSource

    override suspend fun startMeasurement(capability: HealthCapability): Boolean {
        startedMeasurements += capability
        return device.capabilities.contains(capability)
    }

    override fun close() {
        closed = true
    }

    /** 模拟断链（一次性事件，测试里触发上层重连用）。 */
    fun simulateLinkLoss() {
        linkLostEvents.tryEmit(Unit)
    }
}

/**
 * 假样本构造器（DEV D-29）：把「心率 / 血氧 / 电量」序列拼成领域层的 [HealthSample]。
 */
object FakeHealthSamples {

    /**
     * 造一条样本。
     *
     * @param value ⭐ 可空：传 null 模拟「设备没上报」（≠ 值是 0，教训 6）。
     * @param measuredAtMs 设备侧时间；null = 设备无时钟。
     * @param receivedAtMs 手机侧接收时间（新鲜度判定用它）。
     */
    fun sample(
        capability: HealthCapability,
        value: Double?,
        receivedAtMs: Long,
        measuredAtMs: Long? = receivedAtMs,
        origin: SampleOrigin = SampleOrigin.DEVICE_STREAM,
    ): HealthSample = HealthSample(
        capability = capability,
        value = value,
        measuredAtMs = measuredAtMs,
        receivedAtMs = receivedAtMs,
        origin = origin,
    )

    /**
     * 造一条样本序列（等间隔）。
     *
     * @param values 值序列；null 元素表示「设备没上报」。
     */
    fun stream(
        capability: HealthCapability,
        values: List<Double?>,
        startReceivedAtMs: Long,
        intervalMs: Long = 1_000L,
        origin: SampleOrigin = SampleOrigin.DEVICE_STREAM,
    ): Flow<HealthSample> = flow {
        values.forEachIndexed { index, value ->
            emit(
                sample(
                    capability = capability,
                    value = value,
                    receivedAtMs = startReceivedAtMs + index * intervalMs,
                    measuredAtMs = startReceivedAtMs + index * intervalMs,
                    origin = origin,
                ),
            )
        }
    }
}

/**
 * 假设备构造器：按连接状态 / 能力集造设备（覆盖 §9.1 状态矩阵的每一行）。
 */
object FakeHealthDevices {

    /** 造一台指定连接状态与能力集的设备。 */
    fun device(
        connection: DeviceConnectionState,
        capabilities: Set<HealthCapability> = setOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
            HealthCapability.BATTERY,
        ),
        deviceId: String = "fake-device-0001",
        modelName: String = "Fake Band",
        firmwareVersion: Int? = 1,
    ): HealthDevice = HealthDevice(
        deviceId = deviceId,
        vendorId = "fake",
        modelName = modelName,
        identity = null,
        firmwareVersion = firmwareVersion,
        capabilities = capabilities,
        connection = connection,
    )
}
