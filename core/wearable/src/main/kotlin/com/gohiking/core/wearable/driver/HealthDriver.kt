package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import kotlinx.coroutines.flow.Flow

/**
 * 厂商驱动（docs/WEARABLE-HEALTH-DEVICE.md §5 驱动 SPI）。
 *
 * 保持最小：**新增一个品牌 = 新增一个实现类**。协议字节布局是**驱动私有类**，
 * 不做通用编解码 SPI（各家私有协议差异极大，提前抽象只会造一个谁都不合适的中间层）。
 */
interface HealthDriver {

    /** 驱动标识（如 "jring" / "generic"）；不翻译。 */
    val vendorId: String

    /**
     * 设备发现。
     *
     * **两种来源都要支持**（§12 差异 6）：
     * - 扫描发现（戒指 / 手环等可广播设备）；
     * - 已配对设备枚举（标准 BLE 手表往往不可发现，只能从 bond 列表拿）。
     *
     * **不抛异常**：扫不到时在 [DeviceDiscoveryResult.failure] 里给出原因（§6.3：
     * 驱动尽量在 discover() 阶段判定并返回原因，UI 显示原因而不是「连接失败」）。
     */
    suspend fun discover(): DeviceDiscoveryResult

    /**
     * 建立会话。
     *
     * 实现必须自己完成：**连接 → 服务 / 能力发现 → 时间同步与校验 → 能力复核**（§5 / §6.1）。
     */
    suspend fun connect(device: HealthDevice): DeviceSession
}

/**
 * 发现结果（§5）。
 *
 * @property devices 发现的设备（可空列表）。
 * @property failure 失败原因（null = 成功）；**用 [DeviceReason] 而不是文案** ——
 *   `GhError.DeviceUnavailable` 需要在 `core:common` 侧持有 `DeviceReason`，会造成
 *   `core:common → core:wearable` 的反向依赖，因此映射到 `GhError` 由下游 `core:data` 编排。
 */
data class DeviceDiscoveryResult(
    val devices: List<HealthDevice>,
    val failure: DeviceReason?,
)

/**
 * 一次会话（§5）。
 *
 * 实时流 + 快照都走**同一个流**（快照 = 只出一条的一次性样本）。
 */
interface DeviceSession : AutoCloseable {

    /** 本次会话对应的设备（能力 / 固件等已在连接阶段复核过）。 */
    val device: HealthDevice

    /**
     * ⭐ **认领本会话的驱动标识**（**非空**）。
     *
     * 一个会话只可能来自**一个**驱动 ⇒ 非空；由注册表在**认领成功**后**强制写入**
     * （驱动不必操心这件事）。
     *
     * ⚠ 与 [HealthDevice.vendorId] 的区别：后者是**候选设备**的属性（**可空** = 尚未认领），
     * 本成员是**会话**的属性（**恒非空** = 已认领）。
     */
    val vendorId: String

    /** 实时流 + 快照都走这一个流。 */
    fun samples(): Flow<HealthSample>

    /**
     * 主动开启某能力的测量。
     *
     * 需要测量窗口的能力（心率 / 血氧 / ECG）在开流前调用；返回 false 表示该设备不支持。
     *
     * ⚠ **窗口有限** ⇒ 上层要按 [measurementRenewalMs] 周期续开，否则窗口一过设备就停发
     * （JRing 的 `0x14` 窗口 = 180 s，上层 **必须** 在到期前重发，WEARABLE §6.2）。
     */
    suspend fun startMeasurement(capability: HealthCapability): Boolean

    /**
     * 测量窗口时长有限时，上层的**续开间隔**（毫秒）；`null` = 本驱动没有窗口概念（不需续开）。
     *
     * 默认 null：标准 BLE 服务（HRS / PLX）由设备自己持续推送，不存在「开窗口」。
     */
    val measurementRenewalMs: Long? get() = null

    /**
     * **链路断开信号**（一次性事件流；主动 [close] 不触发）。
     *
     * 驱动只负责「告诉上层断了」——**重连是上层的事**（退避、状态机、重新同步时钟都在
     * `:core:data` 的编排里，WEARABLE §6.2）。这样驱动保持无状态，也不会两处各重连一次。
     */
    val linkLost: Flow<Unit>
}

/**
 * 连接失败（驱动内部用）。
 *
 * ⚠ 领域层不出现面向用户的文案（DEV §1.6）：这里只带**原因枚举**，
 * 文案由 UI 层按 `wear_reason_*` 键映射（§9.0.3）。
 */
class DeviceConnectionException(
    val reason: DeviceReason,
    message: String,
) : Exception(message)
