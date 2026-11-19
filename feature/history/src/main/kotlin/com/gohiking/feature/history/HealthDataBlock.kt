package com.gohiking.feature.history

import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearMetricFoldRow
import com.gohiking.core.designsystem.component.wear.WearMetricGroupTitle
import com.gohiking.core.designsystem.component.wear.WearMetricRow
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.groupedByMetricGroup
import com.gohiking.core.designsystem.component.wear.unitRes
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.MetricClass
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
 * 记录详情 · 健康数据区块（WEARABLE §9.5 / PRD `F-WEAR-16` / `F-WEAR-34`）。
 *
 * ## 列什么：**指标全集**，不是「设备当时报了什么」
 *
 * - 逐项覆盖 `MetricClass` 的 13 项（**唯一口径**，见 `core/designsystem` 的映射表）；
 * - **每一项标注来源**（设备名 /「本机气压计」…）⇒ 这个数哪来的，一眼看见。
 *
 * ## 统计**不混算**（`F-WEAR-25`）
 *
 * ⚠ 多源并存时 avg / max / min **不得混算**（否则是伪数据）。
 * 数据层按 `GROUP BY capability, sourceId` 分组的能力由 A3 线接入；
 * 在它接进来之前，这里**只渲染调用方给的那一项 / 那一个来源**，
 * **绝不自己把不同来源的样本平均到一起**。
 *
 * ## 怎么显示（所有者 2026-11-18 定的口径）
 *
 * ① **有数据的项 ⇒ 直接显示**（数值 + 来源）；
 * ② **没有数据的项 ⇒ 默认收起**（折叠行「N 项无数据」，**可手动展开**；展开后逐项写明「无数据」），
 *    —— 不是不列，只是默认不占版面；
 * ③ **只有「整个健康链路不可用」才让整块不出现** = 该行程**没有健康样本**
 *    （无设备 / 未采集 / 未连接过）⇒ 调用方不画这一块。
 *    ⇒ 「某几项没数据」**不构成**整块消失的理由。
 *
 * @param trip 本次行程（手机侧那几项的**权威口径**：海拔 / 爬升 / 步数 / 配速 / 速度，
 *   PRD `F-WEAR-33` / D-37「手机口径仍是唯一权威」）；可空 ⇒ 这几项收进「无数据」折叠行。
 */
@Composable
fun HealthDataBlock(
    summary: HealthSummary,
    modifier: Modifier = Modifier,
    trip: TripEntity? = null,
) {
    val entries = healthMetricEntries(summary, trip)
    // ① 有数据的项直接显示；② 没有数据的项默认收起（可手动展开）
    val (withData, withoutData) = entries.partition { it.hasData }
    var showNoData by rememberSaveable { mutableStateOf(false) }
    val points = summary.series.filter { it.capability == HealthCapability.HEART_RATE }
    Surface(
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // 标题行：健康数据（**来源逐项标注**，不再在这里写一个总来源 —— 多源并存时总来源会骗人）
            Text(
                text = stringResource(CoreR.string.wear_detail_health_title),
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(4.dp))
            // 指标全集：按类别分节，逐项列出**有数据的项**
            withData.groupedByMetricGroup().forEach { (group, groupEntries) ->
                WearMetricGroupTitle(group)
                groupEntries.forEach { entry ->
                    WearMetricRow(entry = entry, modifier = Modifier.padding(vertical = 5.dp))
                }
            }
            // ② 没有数据的项：默认收起，点一下展开（逐项列出，不是隐藏）
            if (withoutData.isNotEmpty()) {
                WearMetricFoldRow(
                    count = withoutData.size,
                    expanded = showNoData,
                    onToggle = { showNoData = !showNoData },
                )
                if (showNoData) {
                    // 展开后逐项写明「无数据」：一行「—」读起来像「数值是 —」，
                    // 而这里要说的是「这项压根没有数」（所有者 2026-11-19 定）
                    val noDataText = stringResource(CoreR.string.wear_metric_no_data)
                    withoutData.forEach { entry ->
                        WearMetricRow(
                            entry = entry,
                            modifier = Modifier.padding(vertical = 5.dp),
                            emptyText = noDataText,
                        )
                    }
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

/**
 * 指标全集 → 展示条目。
 *
 * ⚠ **统计按来源分组**：这里只取**一项**（当前唯一来源）的汇总，
 * 绝不把不同来源的样本混在一起（`F-WEAR-25`）。
 * 数据层接上 `GROUP BY capability, sourceId` 之后，这里改成逐来源逐项渲染即可。
 */
@Composable
private fun healthMetricEntries(
    summary: HealthSummary,
    trip: TripEntity?,
): List<WearMetricEntry> {
    // 设备侧来源 = 设备名（设备已解绑 ⇒ null ⇒ **不显示来源那一行**，绝不写「未知来源」）
    val deviceSource = summary.deviceName?.takeIf { it.isNotBlank() }
    val hrUnit = stringResource(CoreR.string.wear_unit_bpm)
    val spo2Unit = stringResource(CoreR.string.wear_unit_percent)
    val stepsUnit = MetricClass.STEPS.unitRes()?.let { stringResource(it) }

    // 手机侧的来源（按行程落库的来源字段判定，不猜）
    val altitudeSourceId = wearPhoneSourceId(
        if (trip != null && trip.altitudeSource == ALTITUDE_SOURCE_BAROMETER) {
            WearPhoneChannel.BAROMETER
        } else {
            WearPhoneChannel.GPS
        },
    )
    val stepSourceId = wearPhoneSourceId(
        if (trip?.stepSource == STEP_SOURCE_MANUAL) WearPhoneChannel.MANUAL else WearPhoneChannel.STEP_COUNTER,
    )
    val gpsSourceId = wearPhoneSourceId(WearPhoneChannel.GPS)
    val altitudeSource = wearSourceLabel(altitudeSourceId, null)
    // ⚠ 步数的来源是**仲裁选出来的**：本机计步链 ⇒「本机计步器」；设备（手表 / 戒指）赢了 ⇒ 设备名。
    val stepWire = trip?.stepSource
    val stepSource = when {
        stepWire == null -> null
        stepWire == STEP_SOURCE_MANUAL -> wearSourceLabel(wearPhoneSourceId(WearPhoneChannel.MANUAL), null)
        stepWire in PHONE_STEP_SOURCES -> wearSourceLabel(stepSourceId, null)
        else -> deviceSource // 设备侧（手表 / 戒指）赢下了仲裁 ⇒ 来源就是设备名
    }
    val gpsSource = wearSourceLabel(gpsSourceId, null)

    val hr = summary.heartRate
    val spo2 = summary.spo2
    return listOf(
        // —— 生理量 ——
        WearMetricEntry(
            metric = MetricClass.HEART_RATE,
            value = hr?.let {
                stringResource(CoreR.string.wear_detail_health_stat_avg, "${it.average.toInt()} $hrUnit")
            },
            detail = hr?.let {
                listOf(
                    stringResource(CoreR.string.wear_detail_health_stat_max, "${it.max.toInt()} $hrUnit"),
                    stringResource(CoreR.string.wear_detail_health_stat_min, "${it.min.toInt()} $hrUnit"),
                ).joinToString(STAT_SEPARATOR)
            },
            source = deviceSource,
        ),
        WearMetricEntry(
            metric = MetricClass.SPO2,
            value = spo2?.let {
                stringResource(CoreR.string.wear_detail_health_stat_avg, "${it.average.toInt()} $spo2Unit")
            },
            detail = spo2?.let {
                listOf(
                    stringResource(CoreR.string.wear_detail_health_stat_max, "${it.max.toInt()} $spo2Unit"),
                    stringResource(CoreR.string.wear_detail_health_stat_min, "${it.min.toInt()} $spo2Unit"),
                ).joinToString(STAT_SEPARATOR)
            },
            source = deviceSource,
        ),
        // 体温 / 压力 / 睡眠：设备上报了才有值；数据层未提供 ⇒ 无数据
        WearMetricEntry(metric = MetricClass.TEMPERATURE, value = null, source = deviceSource),
        WearMetricEntry(metric = MetricClass.STRESS, value = null, source = deviceSource),
        // —— 睡眠 ——
        WearMetricEntry(metric = MetricClass.SLEEP, value = null, source = deviceSource),
        // —— 设备属性 ——
        WearMetricEntry(metric = MetricClass.BATTERY, value = null, source = deviceSource),
        WearMetricEntry(metric = MetricClass.DEVICE_INFO, value = null, source = deviceSource),
        // —— 环境量（手机侧）——
        // 气压读数不落行程表 ⇒ 无数据（展开后写明「无数据」）
        WearMetricEntry(metric = MetricClass.PRESSURE, value = null),
        // —— 派生量（手机口径唯一权威，PRD F-WEAR-33）——
        WearMetricEntry(
            metric = MetricClass.ALTITUDE,
            value = trip?.maxAltitudeM?.let {
                stringResource(CoreR.string.wear_detail_health_stat_max, Formatters.metersText(it))
            },
            detail = trip?.minAltitudeM?.let {
                stringResource(CoreR.string.wear_detail_health_stat_min, Formatters.metersText(it))
            },
            source = altitudeSource,
        ),
        WearMetricEntry(
            metric = MetricClass.ASCENT,
            value = trip?.let { Formatters.metersText(it.totalAscentM) },
            source = altitudeSource,
        ),
        WearMetricEntry(
            metric = MetricClass.STEPS,
            value = trip?.steps?.takeIf { it >= 0 }?.toString(),
            unit = stepsUnit,
            source = stepSource,
        ),
        WearMetricEntry(
            metric = MetricClass.PACE,
            value = trip?.avgPaceSecPerKm?.let { Formatters.paceText(it) },
            source = gpsSource,
        ),
        WearMetricEntry(
            metric = MetricClass.SPEED,
            value = trip?.avgSpeedMps?.let { Formatters.speedText(it) },
            source = gpsSource,
        ),
    )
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

/** 统计项之间的分隔（标点，不随语言变）。 */
private const val STAT_SEPARATOR = " · "

/** 海拔来源：气压计融合（`TripEntity.altitudeSource` 的 wire 值）。 */
private const val ALTITUDE_SOURCE_BAROMETER = "BAROMETER_FUSED"

/** 步数来源：手动录入（`TripEntity.stepSource` 的 wire 值）。 */
private const val STEP_SOURCE_MANUAL = "MANUAL"

/**
 * 步数来源：**本机计步链**（`TripEntity.stepSource` 的 wire 值）。
 *
 * ⚠ 不在这三个值里的 ⇒ 就是**设备侧**（手表 / 戒指）赢下了仲裁
 * （PRD `F-WEAR-33`：「手机没随身带，但手表一直戴着」）⇒ 来源显示**设备名**。
 */
private val PHONE_STEP_SOURCES = setOf("SENSOR_COUNTER", "SENSOR_DETECTOR", "ACCEL_ALGORITHM")

/** 横轴时间格式。 */
private val HM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
