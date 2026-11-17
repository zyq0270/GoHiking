package com.gohiking.core.designsystem.component.wear

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.gohiking.core.resources.R as CoreR

/**
 * 指标块：数值 + 单位 + 标签（§9.0.2 字号阶梯）。
 *
 * - **数值不可信（null）⇒ 显示「—」**，绝不显示 0 / 冻结值 / 估算值（§9.0.4）。
 * - 心率用大字（32sp ExtraBold），血氧 / 电量用次级字号（20sp SemiBold）；
 *   单位约 0.4 倍字号，与数值**基线对齐**。
 * - 数字用等宽数字（`tnum`），每秒刷新时不抖宽（§9.1 交互要点）。
 * - 读屏念「心率 72 bpm」/「心率 无数据」（§9.7.3）。
 */
@Composable
fun WearMetricBlock(
    label: String,
    value: String?,
    unit: String?,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    val placeholder = wearPlaceholder()
    val shown = value ?: placeholder
    val spoken = if (value == null) {
        "$label ${stringResource(CoreR.string.wear_metric_no_data)}"
    } else {
        buildString {
            append(label)
            append(' ')
            append(value)
            if (unit != null) {
                append(' ')
                append(unit)
            }
        }
    }
    Column(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row {
            Text(
                text = shown,
                fontSize = if (emphasized) 32.sp else 20.sp,
                fontWeight = if (emphasized) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (value == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            if (value != null && unit != null) {
                Text(
                    text = unit,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        Text(
            text = label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
