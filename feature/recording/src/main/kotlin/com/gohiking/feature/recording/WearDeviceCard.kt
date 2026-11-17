package com.gohiking.feature.recording

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.designsystem.component.wear.WearMetricBlock
import com.gohiking.core.designsystem.component.wear.WearStatusLine
import com.gohiking.core.designsystem.component.wear.statusIcon
import com.gohiking.core.designsystem.component.wear.unitText
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability

/**
 * 记录页 · 设备指标卡（docs/WEARABLE-HEALTH-DEVICE.md §9.1）。
 *
 * 硬约束：
 * - **没有设备 / 采集开关关闭 ⇒ 整张卡不画**（调用方负责判定，这里只负责画）；
 * - 非 `READY` ⇒ 三个指标**全部显示「—」**（不显示冻结值，§9.0.4）；
 * - 状态行**永远存在**（避免用户看到三个破折号却不知道为什么）。
 */
@Composable
fun WearDeviceCard(
    connection: HealthConnection,
    snapshot: HealthSnapshot,
    deviceName: String,
    modifier: Modifier = Modifier,
) {
    val state = connection.state
    // 非 READY 时，所有值都不可信（断链 / 时钟未同步 ⇒ 立即过期，§9.0.4）
    val trusted = state == DeviceConnectionState.READY
    val heartRate = if (trusted) snapshot.heartRateBpm?.let { formatNumber(it) } else null
    val spo2 = if (trusted) snapshot.spo2Percent?.let { formatNumber(it) } else null
    val battery = if (trusted) snapshot.batteryPercent?.toString() else null

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = state.statusIcon(),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = deviceName,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                WearMetricBlock(
                    label = stringResource(CoreR.string.wear_metric_heart_rate),
                    value = heartRate,
                    unit = HealthCapability.HEART_RATE.unitText(),
                    emphasized = true,
                    modifier = Modifier.weight(1f),
                )
                WearMetricBlock(
                    label = stringResource(CoreR.string.wear_metric_spo2),
                    value = spo2,
                    unit = HealthCapability.SPO2.unitText(),
                    modifier = Modifier.weight(1f),
                )
                WearMetricBlock(
                    label = stringResource(CoreR.string.wear_metric_battery),
                    value = battery,
                    unit = HealthCapability.BATTERY.unitText(),
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            WearStatusLine(
                state = state,
                reason = connection.reason,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
            )
            // 低电量：文字 + 图标（不靠颜色单独传达，§9.7.3）
            val batteryPercent = snapshot.batteryPercent
            if (trusted && batteryPercent != null && batteryPercent <= LOW_BATTERY_PERCENT) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.BatteryAlert,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(CoreR.string.wear_notice_low_battery, batteryPercent),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}

/** 低电量阈值（§9.0.3：≤ 20%）。 */
private const val LOW_BATTERY_PERCENT = 20

/** 数值取整显示（心率 72.4 → 72；血氧 96.8 → 97）。 */
private fun formatNumber(v: Double): String = v.toInt().toString()
