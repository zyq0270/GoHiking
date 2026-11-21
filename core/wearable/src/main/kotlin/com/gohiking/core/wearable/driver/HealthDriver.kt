package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.ScannedEndpoint
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import kotlinx.coroutines.flow.Flow

/**
 * 厂商驱动（docs/WEARABLE-HEALTH-DEVICE.md §5 驱动 SPI）。
 *
 * 保持最小：**新增一个品牌 = 新增一个实现类**。协议字节布局是**驱动私有类**，
 * 不做通用编解码 SPI（各家私有协议差异极大，提前抽象只会造一个谁都不合适的中间层）。
 *
 * ## SPI 从「发现 + 连接」变成「**认领提示 + 连接**」
 *
 * **发现**是 **vendor 无关**的系统元数据读取（见 `driver/bt/BondedDeviceLister`），
 * **不属于任何驱动** ⇒ 驱动不再有 `discover()`。
 *
 * ## ⚠ BLE 扫描 = **驱动的可选能力**（不是一条独立的发现 SPI）
 *
 * 真机实测：这类设备**无法被系统蓝牙配对** ⇒ 只读 bond 列表**永远看不到它**
 * ⇒ ⇒ 需要「**BLE 扫描 → 连接**」这条路。
 *
 * ⚠ **但扫描是「驱动的可选能力」**，理由与「传输层上提、协议字节留厂商包」**同款纪律**：
 * - **广播判据是厂商私有的**（哪些广播算「本厂设备」只有厂商知道）
 *   ⇒ ⇒ **协议字节一律留在厂商包**（`driver/<厂商>/`），编排层**只拿统一类型**；
 * - 不扫描的驱动**一行都不用改**（[supportsScanning] 默认 false）。
 */
interface HealthDriver {

    /** 驱动标识（如 "jring" / "standard-hrs"）；不翻译。 */
    val vendorId: String

    /** 本驱动连设备走哪条传输层（注册表据此剪枝与分组）。 */
    val transport: DeviceTransport

    /**
     * **认领提示**：这台设备「更可能是我的」吗？
     *
     * ⚠ **只读元数据，不连接** —— 调用方已经拿到 [meta]（地址 / 名字 / 设备类型）。
     *
     * @return `> 0` = 「更可能是我」（分数越高越先试）；`0` = 没意见。
     *
     * ⚠ **只用于排序，绝不作为过滤** —— 名字缺失 / 设备改名 ⇒ 仍要能认领
     * （**认领标志只有连接并服务发现之后才知道**）。
     *
     * 默认实现返回 0 ⇒ **以后新增驱动不必实现**。
     */
    fun claimHint(meta: BondedDeviceMeta): Int = 0

    /**
     * **本驱动能否扫描发现设备**（默认 `false` ⇒ **新增驱动不必实现**）。
     *
     * ⚠ **为什么是「驱动的可选能力」而不是一条独立的发现 SPI**：
     * 「哪些广播算本厂设备」是**厂商私有判据** ⇒ ⇒ 协议字节留在厂商包，
     * 编排层只拿统一类型（见 [ScannedEndpoint]）—— 与「传输层上提、协议字节留厂商包」同款纪律。
     *
     * ⚠ 只有实现 [scanNearby] 的驱动才把它置为 `true`。
     */
    val supportsScanning: Boolean get() = false

    /**
     * **扫一轮**（**只有 [supportsScanning] 为 `true` 的驱动才实现它**）。
     *
     * ⚠ **实现方的纪律**：
     * - **广播判据留在厂商包**（协议字节不进编排层）；
     * - **扫不到 ⇒ 返回空列表**（⚠ **不要抛异常**；缺权限 / 蓝牙关着同样是空列表 + 日志）；
     * - **必须可靠停扫描**（漏停 ⇒ 持续耗电）；
     * - ⚠ **[ScannedEndpoint.vendorId] 由注册表盖上** ⇒ 驱动**不必**自己填。
     *
     * @param timeoutMs 扫描时长（毫秒）。
     * @return 扫到的端点（**空列表** = 没扫到）。
     */
    suspend fun scanNearby(timeoutMs: Long): List<ScannedEndpoint> = emptyList()

    /**
     * 建立会话。
     *
     * 实现必须自己完成：**连接 → 服务 / 能力发现 → 时间同步与校验 → 能力复核**（§5 / §6.1）。
     *
     * ⚠ **认领失败的信号**（注册表据此决定「试下一个驱动」还是「中止」）：
     * - [DeviceReason.UNSUPPORTED] ⇒ **「不是我的设备」**（服务 / 特征缺失）⇒ 注册表**继续试下一个**；
     * - [DeviceReason.PERMISSION_MISSING] / [DeviceReason.ADAPTER_OFF] / [DeviceReason.NOT_PAIRED]
     *   ⇒ **全局阻塞** ⇒ 注册表**立刻中止整个探测**；
     * - 其它原因 ⇒ **传输层失败** ⇒ 注册表**中止当前传输层组**（同组再试只是再吃一次同样的超时）。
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
     * 本驱动**支持按需刷新快照**吗（[refreshSnapshot]）？
     *
     * ⚠ **默认 false** —— 绝大多数驱动**不推流也不需要刷新**（戒指 / 心率带自己推）
     *   ⇒ 上层**不会**为它们起取数循环（省电、也不产生噪声日志）。
     *
     * ⚠ 只有「**按需查询型**」驱动（华为表这类：连上后一次性拉历史）才实现它。
     */
    val supportsSnapshotRefresh: Boolean get() = false

    /**
     * **按需刷新一次快照**（**可选能力**；默认不支持 ⇒ 见 [supportsSnapshotRefresh]）。
     *
     * ## 为什么需要它（PRD `F-WEAR-48` ②）
     *
     * ⚠ **按需查询型设备**（华为表这类「连上后一次性拉历史」）**不推流** ⇒ 数据只能靠**周期性地拉**。
     * ⚠ 周期 = **生效的输出颗粒度**（1 分钟 / 30 分钟）—— 颗粒度在仲裁层定（`:core:wearable/arbitration`）
     *   ⇒ **驱动不决定周期**，只提供「**现在拉一次**」这个动作 ⇒ 周期由编排层（`:core:data`）调度。
     *
     * ## ⚠ 失败**不阻断**后续周期
     *
     * 返回 `false` = 本轮没取到（表息屏 / 超时）⇒
     * **调用方只等下个周期**（不立刻重试、不阻塞式重试到分钟级）⇒ 本方法**绝不能抛异常**。
     *
     * ⚠ **只取「自上次以来」的新数据**（不要每次都重拉全量历史）——
     *   真机实测：表每次连接只肯给 **54 块**（分钟块 48 分钟/块 ⇒ ≈ 1.8 天）
     *   ⇒ 「查最近 7 天」**不可能一次拿完** ⇒ 必须靠**周期化取数滚动覆盖**。
     *
     * @return `true` = 本轮取到了；`false` = 没取到（**不得抛异常**）。
     */
    suspend fun refreshSnapshot(): Boolean = false

    /**
     * 测量窗口时长有限时，上层的**续开间隔**（毫秒）；`null` = 本驱动没有窗口概念（不需续开）。
     *
     * 默认 null：标准 BLE 服务（HRS / PLX）由设备自己持续推送，不存在「开窗口」。
     */
    val measurementRenewalMs: Long? get() = null

    /**
     * **本次连接新获得的长期凭据**（华为 = 首配 step3 产出的 **authCode**）。
     *
     * ⚠ **默认 null = 没有新凭据** ⇒ 绝大多数驱动不必实现（只有「有长期密钥的协议」才需要）。
     * ⚠ **由编排层（`:core:data`）负责持久化** —— 驱动不碰 DataStore（依赖方向不允许）。
     * ⚠ **不是**「本次用的凭据」：用的是旧凭据时这里是 null（没什么新的可存）。
     */
    val issuedCredential: DeviceCredential? get() = null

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
