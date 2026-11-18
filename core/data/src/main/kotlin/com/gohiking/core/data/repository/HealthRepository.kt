package com.gohiking.core.data.repository

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.HealthSummary
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 健康设备接入的**公开契约**（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * 为什么放在 `core:data` 而不是让 feature 直接用 `:core:wearable` 的驱动：
 * - **连接只有一个主人**。记录页要实时值、健康设备页要连接状态、配对页要驱动 ——
 *   三处若各自去 connect，会互相把对方的会话踢掉（BLE 单连接）。
 *   由 `core:data` 持有唯一会话，feature 只订阅状态、发起命令。
 * - feature 不接触厂商协议字节、不做时钟同步、不处理「连接失败原因」。
 *
 * 领域类型（`DeviceConnectionState` / `DeviceReason` / `HealthDevice`）来自 `:core:wearable`，
 * **本模块不重新定义**（D-37：不旁路开第二份口径）。
 *
 * ⚠ **本文件只定义契约**，实现见 `core/data/impl/health/`（Phase C-1）。
 */
interface HealthRepository {

    /**
     * 当前连接状态（状态 + 原因 + 设备名）。
     *
     * UI 用它渲染**跨屏统一**的状态文案与图标（PRD §6.11.2 的状态词汇表）：
     * 记录页 / 健康设备页 / 设备详情页**同一状态同一句同一图标**。
     */
    val connection: StateFlow<HealthConnection>

    /**
     * 当前实时指标快照。
     *
     * ⚠ **字段为 null = 未采集 / 不可信**，UI 一律显示「—」，
     * **绝不显示 0、冻结值或估算值**（PRD F-WEAR-11）。
     */
    val snapshot: StateFlow<HealthSnapshot>

    /**
     * 已绑定设备的**登记信息**（v1 最多一台，DEV §9.3 D-82）；未绑定为 null。
     *
     * ⚠ 只暴露登记里真实存在的字段（id / 厂商 / 显示名）—— 登记来自 `core:datastore`，
     * **不包含型号与能力**（那些只有连上设备时才知道，重启后拿不到）。
     * 要完整的设备信息请用 [HealthDevice]，它来自 [discover] / 连接流程。
     */
    val boundDevice: StateFlow<BoundHealthDevice?>

    /**
     * **原始样本流**（未聚合、未降采样）。
     *
     * [snapshot] 是给界面看的**聚合值**（每个能力一个当前值）；这个流是给
     * **落库**用的 —— 记录期要按 10 秒降采样后写进行程（§8.3）。
     *
     * ⚠ 未连接时没有数据（不是空流报错，而是干脆不发）。
     */
    val samples: Flow<HealthSample>

    /** 扫描附近设备；扫不到时**不抛异常**，在结果的 `failure` 里给原因。 */
    suspend fun discover(): DeviceDiscoveryResult

    /**
     * **重连已登记的设备**（App 冷启动 / 记录开始时用）。
     *
     * 登记里有设备的 MAC（`wearDeviceIdentity`），驱动据此直接连 —— 不必重新扫描。
     * 未登记设备 ⇒ 返回 [HealthResult.Failure] 且原因 `NOT_PAIRED`。
     */
    suspend fun connectBound(): HealthResult

    /**
     * 连接并绑定设备（连接 → 服务发现 → **时钟同步** → 能力复核，由驱动内部完成）。
     *
     * 成功后设备登记写入 `core:datastore`（D-82）。
     */
    suspend fun connectAndBind(device: HealthDevice): HealthResult

    /**
     * **作废某台设备的连接失败负缓存**（**用户主动重试前**必须调用）。
     *
     * ⚠ 负缓存是**防手抖连点**的（一次探测要逐个驱动试、每个传输层 8 s 超时），
     * **不是**为了阻止用户**主动**重试 ⇒ 不作废它，PRD §6.11.5 写的
     * 「去官方 App 解绑后**一键重试**」会被负缓存挡 60 s。
     */
    suspend fun invalidateConnectCache(device: HealthDevice)

    /** 断开连接（**不解除绑定**）；已写入行程的健康样本不受影响（F-WEAR-19）。 */
    suspend fun disconnect(): HealthResult

    /**
     * 解除绑定（断开 + 清登记）。
     *
     * ⚠ **已写入行程的健康样本不受影响** —— 数据属于行程，不属于设备（F-WEAR-19）。
     * 解绑后记录详情的「数据来源」解析不到设备名（显示为无来源），统计值照常显示。
     */
    suspend fun unbind(): HealthResult

    /**
     * 某次行程的**健康数据汇总**（记录详情页「健康数据」区块；F-WEAR-16）。
     *
     * - 返回 null = 该行程**没有健康样本** ⇒ UI **整块不显示**（不留空壳、不显示「—」）。
     * - 汇总值由**查询时聚合**得出（AVG / MIN / MAX），`trip` 主表不加列（§8.1）。
     * - `deviceName` 从设备登记解析；设备已解绑时为 null（**样本与统计照常返回**）。
     */
    suspend fun healthSummary(tripId: String): HealthSummary?
}

/**
 * 已绑定设备的登记信息（D-82）。
 *
 * @property deviceId 本地生成的稳定 UUID（**不是 MAC**）。
 * @property vendorId 驱动标识（如 "jring"）。
 * @property displayName 显示名（记录详情「数据来源」用）。
 */
data class BoundHealthDevice(
    val deviceId: String,
    val vendorId: String,
    val displayName: String,
)

/**
 * 连接状态 + 不可用原因（UI 的唯一状态来源）。
 *
 * @property state 连接状态。
 * @property reason 不可用原因；`state = UNAVAILABLE` 时**必填**，其余状态为 null。
 * @property deviceName 设备显示名；未绑定 / 不可用时为 null。
 */
data class HealthConnection(
    val state: DeviceConnectionState,
    val reason: DeviceReason? = null,
    val deviceName: String? = null,
)

/**
 * 实时指标快照（记录页设备指标卡消费）。
 *
 * ⚠ 全部字段**可空**：null = 该指标未采集 / 值不可信 ⇒ UI 显示「—」。
 */
data class HealthSnapshot(
    val heartRateBpm: Double? = null,
    val spo2Percent: Double? = null,
    val batteryPercent: Int? = null,
)

/**
 * 连接类操作的结果。
 *
 * ⚠ 不用 `core:common` 的 `GhResult`：`GhError` 若要携带 `DeviceReason`
 * 就会产生 `core:common → core:wearable` 的**反向依赖**；
 * 原因枚举由本模块（`core:data`）向 UI 透传即可。
 */
sealed interface HealthResult {

    /** 成功。 */
    data object Success : HealthResult

    /** 失败，带**原因枚举**（不是文案 —— 文案在 UI 层按 `wear_reason_*` 键映射）。 */
    data class Failure(val reason: DeviceReason) : HealthResult
}
