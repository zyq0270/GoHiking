package com.gohiking.core.designsystem.component.wear

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason

/**
 * 状态行（§9.0.3 状态词汇表）：图标 + **整句**。
 *
 * 记录页设备指标卡 / 设备列表行 / 设备详情页三处**共用这一件** —— 同一状态必然同一句同一图标（§9.7.1）。
 *
 * - 图标是装饰性的（`contentDescription = null`），信息由旁边的文字承担 ⇒ 读屏只念一句整句（§9.7.3）。
 * - 不可用时把**原因短句**嵌进整句；行动句（下一步做什么）只在详情页与配对失败面板出现。
 */
@Composable
fun WearStatusLine(
    state: DeviceConnectionState,
    reason: DeviceReason?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = state.statusIcon(),
            contentDescription = null,
            tint = wearStatusAccent(state),
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = wearStatusText(state, reason),
            fontSize = 12.sp,
            color = if (state == DeviceConnectionState.UNAVAILABLE) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 2,
        )
    }
}

/**
 * 状态整句（§9.0.3）。
 *
 * `UNAVAILABLE` 时把原因短句填进 `wear_status_unavailable` 的 `%1$s`。
 * ⚠ 原因缺失（null）**不得静默**：按 `UNKNOWN` 处理，至少给出「暂时用不了」（§9.0.3 末行）。
 */
@Composable
fun wearStatusText(state: DeviceConnectionState, reason: DeviceReason?): String {
    val res = state.statusTextRes()
    return if (state == DeviceConnectionState.UNAVAILABLE) {
        val short = stringResource((reason ?: DeviceReason.UNKNOWN).reasonTextRes())
        stringResource(res, short)
    } else {
        stringResource(res)
    }
}

/** 原因短句（列表行 / 配对失败面板）。 */
@Composable
fun wearReasonText(reason: DeviceReason?): String =
    stringResource((reason ?: DeviceReason.UNKNOWN).reasonTextRes())

/** 原因行动句（详情页 / 配对失败面板）。 */
@Composable
fun wearReasonFixText(reason: DeviceReason?): String =
    stringResource((reason ?: DeviceReason.UNKNOWN).reasonFixRes())

/** 状态行的强调色：不可用用 error，其余用次要文字色（§9.0.2 色彩纪律）。 */
@Composable
internal fun wearStatusAccent(state: DeviceConnectionState) = if (state == DeviceConnectionState.UNAVAILABLE) {
    MaterialTheme.colorScheme.error
} else {
    MaterialTheme.colorScheme.onSurfaceVariant
}

/** 不可信 / 未采集 / 过期 的值一律显示这个占位符（§9.0.4）。 */
@Composable
internal fun wearPlaceholder(): String = stringResource(CoreR.string.wear_metric_placeholder)
