package com.gohiking.feature.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gohiking.core.designsystem.component.wear.unitText
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthPoint
import com.gohiking.core.wearable.domain.HealthSummary
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.lineSeries
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 记录详情 · 健康数据区块（WEARABLE §9.5）。
 *
 * - **只在该行程有健康样本时出现**（调用方保证 summary != null；没有样本时整块不画，不留空壳）；
 * - 指标行**复用概览网格的形态**（label 12sp 次要色 / value 14sp SemiBold，每行两列）；
 * - 曲线**复用 Vico 形态**（同 `AltitudeChartCard`：CartesianChartModelProducer + lineSeries +
 *   CartesianChartHost，高 180dp），x = 时间，y = bpm；**样本 < 3 点不画曲线**；
 * - 纯展示、不可编辑。
 */
@Composable
fun HealthDataBlock(
    summary: HealthSummary,
    modifier: Modifier = Modifier,
) {
    val hr = summary.heartRate
    val spo2 = summary.spo2
    val points = summary.series.filter { it.capability == HealthCapability.HEART_RATE }
    // 单位在 UI 层由枚举映射（core 不写死 "bpm" / "%"）
    val hrUnit = HealthCapability.HEART_RATE.unitText()
    val spo2Unit = HealthCapability.SPO2.unitText()
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // 标题行：健康数据 + 来源（设备名可空 ⇒ 不显示这一段）
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(CoreR.string.wear_detail_health_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                summary.deviceName?.let { name ->
                    Text(
                        text = stringResource(CoreR.string.wear_detail_health_source, name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            // 指标行（与概览网格同款：每行两列 label / value）
            val cells = buildList {
                if (hr != null) {
                    add(stringResource(CoreR.string.wear_detail_health_hr_avg) to "${hr.average.toInt()} $hrUnit")
                    add(stringResource(CoreR.string.wear_detail_health_hr_max) to "${hr.max.toInt()} $hrUnit")
                    add(stringResource(CoreR.string.wear_detail_health_hr_min) to "${hr.min.toInt()} $hrUnit")
                }
                if (spo2 != null) {
                    add(stringResource(CoreR.string.wear_detail_health_spo2_avg) to "${spo2.average.toInt()} $spo2Unit")
                    add(stringResource(CoreR.string.wear_detail_health_spo2_min) to "${spo2.min.toInt()} $spo2Unit")
                }
            }
            cells.chunked(2).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    row.forEach { (label, value) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = value,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            // 曲线：心率序列 ≥ 3 点才画（§9.5）
            if (points.size >= MIN_CHART_POINTS) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(CoreR.string.wear_detail_health_chart),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                HeartRateChart(points)
            }
        }
    }
}

/** 心率曲线（Vico 形态，与 `AltitudeChartCard` 同款：x = 时间，y = bpm）。 */
@Composable
private fun HeartRateChart(points: List<HealthPoint>) {
    val xs = points.map { it.timestamp.toDouble() }
    val ys = points.map { it.value }
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(points) {
        producer.runTransaction {
            lineSeries { series(xs, ys) }
        }
    }
    CartesianChartHost(
        chart = rememberCartesianChart(
            rememberLineCartesianLayer(),
            startAxis = VerticalAxis.rememberStart(),
            bottomAxis = HorizontalAxis.rememberBottom(
                valueFormatter = CartesianValueFormatter { _, value, _ ->
                    Instant.ofEpochMilli(value.toLong())
                        .atZone(ZoneId.systemDefault())
                        .format(HM_FORMAT)
                },
            ),
        ),
        modelProducer = producer,
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp),
    )
}

/** 曲线最少点数（少于它不画曲线，只显示指标行）。 */
private const val MIN_CHART_POINTS = 3

/** 横轴时间格式。 */
private val HM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
