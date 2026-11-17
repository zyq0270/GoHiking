package com.gohiking.core.designsystem.component.wear

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.HealthCapability

/**
 * 能力明细行（§9.4）：图标 + 名称 + 当前值 + 取值形态。
 *
 * 只列**已映射的健康能力**（§9.4 纪律）：表盘 / 通知 / 门禁卡这类位永远不列。
 * 当前值不可信时显示「—」（§9.0.4）。
 */
@Composable
fun WearCapabilityRow(
    capability: HealthCapability,
    value: String?,
    modifier: Modifier = Modifier,
    deliveryText: String? = null,
) {
    val name = stringResource(capability.labelRes())
    val placeholder = wearPlaceholder()
    val spoken = buildString {
        append(name)
        if (value != null) {
            append(' ')
            append(value)
        } else {
            append(' ')
            append(stringResource(CoreR.string.wear_metric_no_data))
        }
    }
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = capability.capabilityIcon(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = name,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value ?: placeholder,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (value == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
        )
        if (deliveryText != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = deliveryText,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** 能力明细的标题行：标题 + 「已支持 N 项」（§9.4）。 */
@Composable
fun WearCapabilityHeader(
    count: Int?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(CoreR.string.wear_capability_section),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (count == null) {
                wearPlaceholder()
            } else {
                stringResource(CoreR.string.wear_capability_count, count)
            },
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 能力为空 / 未知时的说明块（§9.4 状态矩阵）。 */
@Composable
fun WearCapabilityEmpty(
    titleRes: Int,
    descRes: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 14.dp, vertical = 18.dp),
    ) {
        Text(
            text = stringResource(titleRes),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(descRes),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
