package com.gohiking.core.designsystem.component.wear

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.wearable.domain.DeviceConnectionState

/**
 * 状态胶囊（§9.4 设备详情页头部；§9.2 设备列表行右侧）。
 *
 * 底色只表达**好 / 坏**：已连接 = primaryContainer，不可用 = errorContainer，其余 = 中性（§9.0.2 / §9.7.3）。
 * 文字仍然说清状态 ⇒ 不靠颜色单独传达。
 */
@Composable
fun WearStatusPill(
    state: DeviceConnectionState,
    modifier: Modifier = Modifier,
) {
    val container = when (state) {
        DeviceConnectionState.READY -> MaterialTheme.colorScheme.primaryContainer
        DeviceConnectionState.UNAVAILABLE -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when (state) {
        DeviceConnectionState.READY -> MaterialTheme.colorScheme.onPrimaryContainer
        DeviceConnectionState.UNAVAILABLE -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = container,
        modifier = modifier,
    ) {
        Text(
            text = stringResource(state.pillTextRes()),
            fontSize = 11.sp,
            color = content,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
