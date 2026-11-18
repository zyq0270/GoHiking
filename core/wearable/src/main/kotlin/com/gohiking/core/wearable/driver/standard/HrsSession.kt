package com.gohiking.core.wearable.driver.standard

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleGattClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.flowOn

/**
 * **标准 HRS 会话**（§5 的 [DeviceSession] 实现）。
 *
 * ## 三条与 JRing 不同的口径（标准 BLE 服务 vs 私有协议）
 *
 * 1. **没有设备时钟** ⇒ 样本的 `measuredAtMs` **恒为 null**，只用 `receivedAtMs`
 *    （D-77 ③：设备无时钟 ⇒ 跳过同步，只用接收时间）。
 * 2. **没有测量窗口** ⇒ [measurementRenewalMs] = `null` ⇒ 上层**不启续开协程**
 *    （D-87 ②：标准服务自己持续推）。
 * 3. **不谎报能力** ⇒ HRS 没有电量 ⇒ **不声明 `BATTERY`**（D-76 ③ / D-85 ②：
 *    谎报能力比不报更糟）。
 *
 * @property device 连接时复核过的设备。
 * @property client GATT 客户端（通用 BLE 层）。
 * @property spec 心率测量特征值的定位描述。
 * @property firstFrame 连接握手期收到的**首帧**（连接成功 ≠ 有数据 ⇒ 必须等首帧）。
 */
internal class HrsSession(
    override val device: HealthDevice,
    private val client: BleGattClient,
    private val spec: BleCharacteristicSpec,
    firstFrame: ByteArray?,
    private val clock: () -> Long = System::currentTimeMillis,
) : DeviceSession {

    /** 认领本会话的驱动（**非空** = 已认领；见 [DeviceSession.vendorId]）。 */
    override val vendorId: String = StandardHrsDiscovery.VENDOR_ID

    /**
     * 首帧补发槽（`replay = 1`）。
     *
     * ⚠ 握手期那一帧已经被 `connect()` 消费掉了（用来判定「真的收到数据」），
     * 若不补发 ⇒ 会话的第一个样本要等到**下一帧**（~1 s 后）。
     */
    private val pendingFirstFrame = MutableSharedFlow<ByteArray>(replay = 1)

    init {
        firstFrame?.let { pendingFirstFrame.tryEmit(it) }
    }

    override val linkLost: Flow<Unit> get() = client.linkLost()

    /**
     * 标准服务自己持续推 ⇒ **没有测量窗口概念** ⇒ `null`（D-87 ②：不启续开协程）。
     */
    override val measurementRenewalMs: Long? = null

    override fun samples(): Flow<HealthSample> =
        merge(pendingFirstFrame, client.notifications(spec))
            .transform { bytes ->
                // ⚠ 非法帧**直接丢弃**（不产出样本）—— 不用 null 值样本占位
                val measurement = HrsMeasurementParser.parse(bytes) ?: return@transform
                emit(
                    HealthSample(
                        capability = HealthCapability.HEART_RATE,
                        // ⚠ 心率 0 也是合法数据（与「帧里没有心率字段」是两回事）
                        value = measurement.heartRateBpm.toDouble(),
                        // ⚠ 标准 HRS **不带设备时钟** ⇒ measuredAtMs 恒为 null（D-77 ③）
                        measuredAtMs = null,
                        receivedAtMs = clock(),
                        origin = SampleOrigin.DEVICE_STREAM,
                    ),
                )
            }
            // BLE 回调落在 binder 线程 ⇒ 解析切到默认调度器（§10「已知的实现陷阱」）
            .flowOn(Dispatchers.Default)

    /** 已订阅即视为开启（标准服务不需要「开测量窗口」）；其余能力本驱动不支持。 */
    override suspend fun startMeasurement(capability: HealthCapability): Boolean =
        capability == HealthCapability.HEART_RATE

    override fun close() {
        client.close()
    }
}
