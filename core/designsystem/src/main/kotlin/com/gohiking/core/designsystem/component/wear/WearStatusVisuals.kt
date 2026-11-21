package com.gohiking.core.designsystem.component.wear

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SelfImprovement
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Watch
import androidx.compose.ui.graphics.vector.ImageVector
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability

/**
 * 领域枚举 → **图标** 的唯一映射（docs/WEARABLE-HEALTH-DEVICE.md §9.0.3）。
 *
 * 与 [statusTextRes] 一一对应：**同一状态三屏同一句同一图标**（§9.7.1）。
 * 图标只表达"是什么状态"，**不靠颜色单独传达**（§9.7.3）。
 */
fun DeviceConnectionState.statusIcon(): ImageVector = when (this) {
    DeviceConnectionState.READY -> Icons.Filled.BluetoothConnected
    DeviceConnectionState.IDLE -> Icons.Filled.BluetoothDisabled
    DeviceConnectionState.DISCOVERING -> Icons.AutoMirrored.Filled.BluetoothSearching
    DeviceConnectionState.CONNECTING -> Icons.Filled.Bluetooth
    DeviceConnectionState.SYNCING_CLOCK -> Icons.Filled.Schedule
    DeviceConnectionState.RECONNECTING -> Icons.Filled.Sync
    DeviceConnectionState.UNAVAILABLE -> Icons.Filled.ErrorOutline
}

/** 不可用原因图标（原因短句旁的图标）。 */
fun DeviceReason.reasonIcon(): ImageVector = when (this) {
    DeviceReason.PERMISSION_MISSING -> Icons.Filled.Lock
    DeviceReason.ADAPTER_OFF -> Icons.Filled.BluetoothDisabled
    DeviceReason.NOT_PAIRED -> Icons.Filled.LinkOff
    DeviceReason.NOT_BOUND_TO_THIS_PHONE -> Icons.Filled.PhoneAndroid
    DeviceReason.HOST_OCCUPIED -> Icons.Filled.Apps
    DeviceReason.DEVICE_NOT_POWERED -> Icons.Filled.PowerOff
    DeviceReason.UNSUPPORTED -> Icons.Filled.ReportProblem
    DeviceReason.NO_SUPPORTED_DRIVER -> Icons.Filled.Block
    DeviceReason.UNKNOWN -> Icons.AutoMirrored.Filled.HelpOutline
}

/** 健康能力图标（能力明细行）。 */
fun HealthCapability.capabilityIcon(): ImageVector = when (this) {
    HealthCapability.HEART_RATE -> Icons.Filled.MonitorHeart
    HealthCapability.SPO2 -> Icons.Filled.Air
    HealthCapability.BATTERY -> Icons.Filled.BatteryFull
    HealthCapability.DEVICE_INFO -> Icons.Filled.Info
    HealthCapability.SLEEP -> Icons.Filled.Bedtime
    HealthCapability.STRESS -> Icons.Filled.SelfImprovement
    HealthCapability.TEMPERATURE -> Icons.Filled.Thermostat
    HealthCapability.STEPS -> Icons.AutoMirrored.Filled.DirectionsWalk
    HealthCapability.DISTANCE -> Icons.Filled.Straighten
    HealthCapability.CALORIES -> Icons.Filled.LocalFireDepartment
    // ⚠ 血压用**实心心形**（与心率的「心 + 脉搏线」[MonitorHeart] 区分开 ⇒ 一眼能分辨）
    HealthCapability.BLOOD_PRESSURE -> Icons.Filled.Favorite
    HealthCapability.UNKNOWN -> Icons.Filled.Info
}

/** 通用"可穿戴设备"图标（设备列表行 / 空态 / 详情页头部）。 */
val WearDeviceIcon: ImageVector = Icons.Filled.Watch
