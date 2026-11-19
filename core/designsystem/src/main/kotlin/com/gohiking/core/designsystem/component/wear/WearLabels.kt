package com.gohiking.core.designsystem.component.wear

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability

/**
 * 领域枚举 → **文案资源 id** 的唯一映射（docs/WEARABLE-HEALTH-DEVICE.md §9.0.3 / §9.0.7）。
 *
 * 为什么落在设计系统而不是 `:core:wearable`：
 * - `:core:wearable` 是纯领域层（DEV §1.6：**core 层不放面向用户的文案**）；
 * - 而"同一状态三屏同一句同一图标"（§9.7.1）要求映射**只有一份** ——
 *   `feature:recording` 与 `feature:settings` 各写一份就是第二份口径（D-37）。
 *   两边都依赖 `:core:designsystem`，映射放这里天然只有一份。
 *
 * ⚠ 本文件只产出 **资源 id**，真正的中英文案在 `core/resources` 的两份 `strings.xml`。
 */
@StringRes
fun DeviceConnectionState.statusTextRes(): Int = when (this) {
    DeviceConnectionState.READY -> CoreR.string.wear_status_ready
    DeviceConnectionState.IDLE -> CoreR.string.wear_status_idle
    DeviceConnectionState.DISCOVERING -> CoreR.string.wear_status_discovering
    DeviceConnectionState.CONNECTING -> CoreR.string.wear_status_connecting
    DeviceConnectionState.SYNCING_CLOCK -> CoreR.string.wear_status_syncing_clock
    DeviceConnectionState.RECONNECTING -> CoreR.string.wear_status_reconnecting
    DeviceConnectionState.UNAVAILABLE -> CoreR.string.wear_status_unavailable
}

/** 状态胶囊用的**短词**（§9.4 设备详情页头部）。 */
@StringRes
fun DeviceConnectionState.pillTextRes(): Int = when (this) {
    DeviceConnectionState.READY -> CoreR.string.wear_pill_ready
    DeviceConnectionState.IDLE -> CoreR.string.wear_pill_idle
    DeviceConnectionState.DISCOVERING -> CoreR.string.wear_pill_discovering
    DeviceConnectionState.CONNECTING -> CoreR.string.wear_pill_connecting
    DeviceConnectionState.SYNCING_CLOCK -> CoreR.string.wear_pill_syncing_clock
    DeviceConnectionState.RECONNECTING -> CoreR.string.wear_pill_reconnecting
    DeviceConnectionState.UNAVAILABLE -> CoreR.string.wear_pill_unavailable
}

/** 不可用原因的**短句**（嵌进状态句）。 */
@StringRes
fun DeviceReason.reasonTextRes(): Int = when (this) {
    DeviceReason.PERMISSION_MISSING -> CoreR.string.wear_reason_permission
    DeviceReason.ADAPTER_OFF -> CoreR.string.wear_reason_adapter
    DeviceReason.NOT_PAIRED -> CoreR.string.wear_reason_notpaired
    DeviceReason.NOT_BOUND_TO_THIS_PHONE -> CoreR.string.wear_reason_bound
    DeviceReason.HOST_OCCUPIED -> CoreR.string.wear_reason_occupied
    DeviceReason.DEVICE_NOT_POWERED -> CoreR.string.wear_reason_notpowered
    DeviceReason.UNSUPPORTED -> CoreR.string.wear_reason_unsupported
    DeviceReason.NO_SUPPORTED_DRIVER -> CoreR.string.wear_reason_nodriver
    DeviceReason.UNKNOWN -> CoreR.string.wear_reason_unknown
}

/** 不可用原因的**行动句**（用户下一步该做什么）。 */
@StringRes
fun DeviceReason.reasonFixRes(): Int = when (this) {
    DeviceReason.PERMISSION_MISSING -> CoreR.string.wear_reason_permission_fix
    DeviceReason.ADAPTER_OFF -> CoreR.string.wear_reason_adapter_fix
    DeviceReason.NOT_PAIRED -> CoreR.string.wear_reason_notpaired_fix
    DeviceReason.NOT_BOUND_TO_THIS_PHONE -> CoreR.string.wear_reason_bound_fix
    DeviceReason.HOST_OCCUPIED -> CoreR.string.wear_reason_occupied_fix
    DeviceReason.DEVICE_NOT_POWERED -> CoreR.string.wear_reason_notpowered_fix
    DeviceReason.UNSUPPORTED -> CoreR.string.wear_reason_unsupported_fix
    DeviceReason.NO_SUPPORTED_DRIVER -> CoreR.string.wear_reason_nodriver_fix
    DeviceReason.UNKNOWN -> CoreR.string.wear_reason_unknown_fix
}

/**
 * 健康能力的名称。
 *
 * ⚠ 与「指标全集」的映射表（[MetricClass.labelRes]）**共用同一批字符串键**
 * ⇒ 同一个概念在设备详情页与指标列表里**永远是同一个名字**（一份口径，D-37）。
 */
@StringRes
fun HealthCapability.labelRes(): Int = when (this) {
    HealthCapability.HEART_RATE -> CoreR.string.wear_metric_heart_rate
    HealthCapability.SPO2 -> CoreR.string.wear_metric_spo2
    HealthCapability.BATTERY -> CoreR.string.wear_metric_battery
    HealthCapability.DEVICE_INFO -> CoreR.string.wear_device_info_section
    HealthCapability.SLEEP -> CoreR.string.wear_metric_sleep
    HealthCapability.STRESS -> CoreR.string.wear_metric_stress
    HealthCapability.TEMPERATURE -> CoreR.string.wear_metric_temperature
    HealthCapability.STEPS -> CoreR.string.rec_stat_steps
    HealthCapability.DISTANCE -> CoreR.string.wear_metric_distance
    HealthCapability.CALORIES -> CoreR.string.wear_metric_calories
    HealthCapability.UNKNOWN -> CoreR.string.wear_metric_placeholder
}

/** 健康能力的单位（**null = 无单位**；单位不在 core 写死，§9.0.2 第 9 条）。 */
@StringRes
fun HealthCapability.unitRes(): Int? = when (this) {
    HealthCapability.HEART_RATE -> CoreR.string.wear_unit_bpm
    HealthCapability.SPO2 -> CoreR.string.wear_unit_percent
    HealthCapability.BATTERY -> CoreR.string.wear_unit_percent
    HealthCapability.TEMPERATURE -> CoreR.string.wear_unit_celsius
    HealthCapability.STEPS -> CoreR.string.wear_unit_steps
    HealthCapability.DISTANCE -> CoreR.string.wear_unit_meters
    HealthCapability.CALORIES -> CoreR.string.wear_unit_kcal
    HealthCapability.DEVICE_INFO -> null
    HealthCapability.SLEEP -> null
    HealthCapability.STRESS -> null
    HealthCapability.UNKNOWN -> null
}

/** 能力的单位文案（无单位的能力给空串）。 */
@Composable
fun HealthCapability.unitText(): String {
    val res = unitRes() ?: return ""
    return stringResource(res)
}
