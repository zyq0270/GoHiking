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
import com.gohiking.core.data.arbitration.HealthStepSourceWire
import com.gohiking.core.data.repository.HealthSourceStat
import com.gohiking.core.data.repository.HealthSummaryBySource
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearMetricFoldRow
import com.gohiking.core.designsystem.component.wear.WearMetricGroupTitle
import com.gohiking.core.designsystem.component.wear.WearMetricRow
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.altitudeSourceChannel
import com.gohiking.core.designsystem.component.wear.groupedByMetricGroup
import com.gohiking.core.designsystem.component.wear.unitRes
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.location.step.StepWire
import com.gohiking.core.model.AltitudeSource
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthPoint
import com.gohiking.core.wearable.domain.HealthSummary
import com.gohiking.core.wearable.domain.MetricSummary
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
 * - 逐项覆盖 `MetricClass` 的 **16 项**（**唯一口径**，见 `core/designsystem` 的映射表）；
 * - **每一项标注来源**（设备名 /「本机气压计」…）⇒ 这个数哪来的，一眼看见。
 *
 * ## 统计**按来源分组**（`F-WEAR-25`；审查修复：SPC-7-04）
 *
 * ⚠ 多源并存时 avg / max / min **不得混算**（否则是伪数据）。
 * ⇒ 统计一律取**「按来源分组」**的结果（[HealthSummaryBySource]）里**当前生效源**那一份
 *   （最近还在报的那个）⇒ **绝不**把两个来源的 avg 混成一个用户从没测过的平均值。
 * ⚠ 读不到（没有窗口行 / 数据层只统计窗口行）⇒ **不显示数值**（**绝不显 0**）。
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
 * @param summary 扁平的健康汇总（心率 / 血氧 + 曲线）—— 分组数据读不到时的**兜底**。
 * @param bySource **按来源分组**的健康统计（`F-WEAR-25`）—— 统计的**权威口径**。
 * @param trip 本次行程（手机侧那几项的**权威口径**：海拔 / 爬升 / 步数 / 配速 / 速度，
 *   PRD `F-WEAR-33` / D-37「手机口径仍是唯一权威」）；可空 ⇒ 这几项收进「无数据」折叠行。
 */
@Composable
fun HealthDataBlock(
    summary: HealthSummary,
    modifier: Modifier = Modifier,
    bySource: List<HealthSummaryBySource> = emptyList(),
    trip: TripEntity? = null,
) {
    val entries = healthMetricEntries(summary, bySource, trip)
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
 * 一个能力在**当前生效源**上的统计（**绝不跨源混算**）。
 *
 * @property average 平均值（**null = 没有可用样本** ⇒ 界面不显示数值，**绝不显 0**）。
 * @property max 最高值（同上）。
 * @property min 最低值（同上）。
 * @property sourceLabel 来源显示名（已本地化；null = 拿不到 ⇒ 界面不显示来源那一行）。
 */
private data class DeviceStat(
    val average: Double?,
    val max: Double?,
    val min: Double?,
    val sourceLabel: String?,
)

/**
 * 取某能力**当前生效源**的那一份统计（PRD `F-WEAR-25`「按来源分组」）。
 *
 * ⚠ 「当前生效源」= **最近还在报**的那个（[HealthSourceStat.lastAtMs] 最大；null 排最后）。
 * ⚠ **绝不**把多个来源的 avg 混成一个（混出来的「平均心率」根本不存在）。
 *
 * @return 找不到该能力 ⇒ **null**（⇒ 界面按「无数据」显示）。
 */
private fun effectiveSourceStat(
    capability: HealthCapability,
    bySource: List<HealthSummaryBySource>,
): HealthSourceStat? {
    val group = bySource.firstOrNull { it.capability == capability } ?: return null
    return group.sources.maxByOrNull { it.lastAtMs ?: Long.MIN_VALUE }
}

/**
 * 指标全集 → 展示条目。
 *
 * ⚠ **统计按来源分组**（`F-WEAR-25`）：设备侧一律取「当前生效源」那一份；
 *   手机侧（海拔 / 爬升 / 步数 / 配速 / 速度）用**行程落库的来源字段**判定，**不猜**。
 */
@Composable
private fun healthMetricEntries(
    summary: HealthSummary,
    bySource: List<HealthSummaryBySource>,
    trip: TripEntity?,
): List<WearMetricEntry> {
    // 设备侧来源 = 设备名（设备已解绑 ⇒ null ⇒ **不显示来源那一行**，绝不写「未知来源」）
    val deviceSource = summary.deviceName?.takeIf { it.isNotBlank() }
    val hrUnit = stringResource(CoreR.string.wear_unit_bpm)
    val spo2Unit = stringResource(CoreR.string.wear_unit_percent)
    val stepsUnit = MetricClass.STEPS.unitRes()?.let { stringResource(it) }
    val metersUnit = MetricClass.DISTANCE.unitRes()?.let { stringResource(it) }
    val kcalUnit = MetricClass.CALORIES.unitRes()?.let { stringResource(it) }

    // 手机侧的来源（按行程落库的来源字段判定，不猜）
    // ⚠ 审查修复：STD-7-10 —— **不再抄一份** `"BAROMETER_FUSED"` 字面量 ⇒ 用权威的
    //   [AltitudeSource] 枚举 + 设计系统的统一映射（`altitudeSourceChannel`）。
    val altitudeSource = trip?.altitudeSource?.let { raw ->
        runCatching { AltitudeSource.valueOf(raw) }.getOrNull()
    } ?: AltitudeSource.GPS_ONLY
    val altitudeSourceId = wearPhoneSourceId(altitudeSourceChannel(altitudeSource))
    // ⚠ 审查修复：STD-7-10 —— 步数来源用 **`core:location` 的 [StepWire]**（权威出处）
    //   ⇒ 不再抄一份 `"MANUAL"` / `"SENSOR_COUNTER"` 字面量（值漂移会把设备侧步数误标成手机计步器）。
    val stepSourceId = wearPhoneSourceId(
        if (trip?.stepSource == StepWire.MANUAL) WearPhoneChannel.MANUAL else WearPhoneChannel.STEP_COUNTER,
    )
    val gpsSourceId = wearPhoneSourceId(WearPhoneChannel.GPS)
    val altitudeLabel = wearSourceLabel(altitudeSourceId, null)
    // ⚠ 步数的来源是**仲裁选出来的**：本机计步链 ⇒「本机计步器」；设备（手表 / 戒指）赢了 ⇒ 设备名。
    val stepWire = trip?.stepSource
    val stepLabel = when (stepWire) {
        null -> null
        StepWire.MANUAL -> wearSourceLabel(wearPhoneSourceId(WearPhoneChannel.MANUAL), null)
        StepWire.SENSOR_COUNTER,
        StepWire.SENSOR_DETECTOR,
        StepWire.ACCEL_ALGORITHM,
        -> wearSourceLabel(stepSourceId, null)
        // ⚠ 设备侧（手表 / 戒指）赢下了仲裁 ⇒ 来源就是设备名
        HealthStepSourceWire.WEARABLE -> deviceSource
        // ⚠ 「不可用」/ 认不出来的值 ⇒ **没有来源**（绝不硬凑成手机计步器）
        else -> null
    }
    val gpsSource = wearSourceLabel(gpsSourceId, null)

    // —— 设备侧：按来源分组取「当前生效源」那一份（分组数据读不到 ⇒ 退回扁平汇总）——
    val hr = deviceStat(HealthCapability.HEART_RATE, bySource, summary.heartRate, deviceSource)
    val spo2 = deviceStat(HealthCapability.SPO2, bySource, summary.spo2, deviceSource)
    val distance = deviceStat(HealthCapability.DISTANCE, bySource, null, deviceSource)
    val calories = deviceStat(HealthCapability.CALORIES, bySource, null, deviceSource)

    return listOf(
        // —— 生理量 ——
        WearMetricEntry(
            metric = MetricClass.HEART_RATE,
            value = hr.average?.let {
                stringResource(CoreR.string.wear_detail_health_stat_avg, "${it.toInt()} $hrUnit")
            },
            detail = statDetail(hr, hrUnit),
            source = hr.sourceLabel,
        ),
        WearMetricEntry(
            metric = MetricClass.SPO2,
            value = spo2.average?.let {
                stringResource(CoreR.string.wear_detail_health_stat_avg, "${it.toInt()} $spo2Unit")
            },
            detail = statDetail(spo2, spo2Unit),
            source = spo2.sourceLabel,
        ),
        // 体温 / 压力 / 睡眠：设备上报了才有值；数据层未提供 ⇒ 无数据
        WearMetricEntry(metric = MetricClass.TEMPERATURE, value = null, source = deviceSource),
        WearMetricEntry(metric = MetricClass.STRESS, value = null, source = deviceSource),
        // ⚠ 血压：与其它项**同构** —— 本轮没有驱动产出 ⇒ **无数据** ⇒ 收进「N 项无数据」折叠行
        //   （⚠ 取不到就收起；⚠ 绝不编数据、不推算、不用哨兵值）。
        WearMetricEntry(metric = MetricClass.BLOOD_PRESSURE, value = null, source = deviceSource),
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
            // ⚠ `metersText` 现在对 null 返回 null（不把「没测到」渲染成 0 m）
            value = trip?.maxAltitudeM?.let {
                stringResource(
                    CoreR.string.wear_detail_health_stat_max,
                    Formatters.metersText(it) ?: stringResource(CoreR.string.common_stat_unknown),
                )
            },
            detail = trip?.minAltitudeM?.let {
                stringResource(
                    CoreR.string.wear_detail_health_stat_min,
                    Formatters.metersText(it) ?: stringResource(CoreR.string.common_stat_unknown),
                )
            },
            source = altitudeLabel,
        ),
        WearMetricEntry(
            metric = MetricClass.ASCENT,
            value = trip?.let { Formatters.metersText(it.totalAscentM) },
            source = altitudeLabel,
        ),
        WearMetricEntry(
            metric = MetricClass.STEPS,
            value = trip?.steps?.takeIf { it >= 0 }?.toString(),
            unit = stepsUnit,
            source = stepLabel,
        ),
        // ⚠ 活动距离 / 活动卡路里（F-WEAR-46/47）：**设备侧**上报 ⇒ 按来源分组取当前生效源那一份
        //   （读不到 ⇒ 无数据，**绝不显 0**）
        WearMetricEntry(
            metric = MetricClass.DISTANCE,
            value = distance.average?.let { Formatters.metersText(it) },
            unit = metersUnit,
            source = distance.sourceLabel,
        ),
        WearMetricEntry(
            metric = MetricClass.CALORIES,
            value = calories.average?.let { "${it.toInt()}" },
            unit = kcalUnit,
            source = calories.sourceLabel,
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

/**
 * 设备侧某能力的统计（**按来源分组**优先，分组数据读不到 ⇒ 退回扁平汇总）。
 *
 * @param capability 数据类。
 * @param bySource 按来源分组的统计（权威口径）。
 * @param legacy 扁平汇总（**兜底**：分组数据为空时用；心率 / 血氧本来就有）。
 * @param legacySource 扁平汇总的来源显示名（设备名）。
 */
@Composable
private fun deviceStat(
    capability: HealthCapability,
    bySource: List<HealthSummaryBySource>,
    legacy: MetricSummary?,
    legacySource: String?,
): DeviceStat {
    val stat = effectiveSourceStat(capability, bySource)
    if (stat != null) {
        return DeviceStat(
            average = stat.average,
            max = stat.max,
            min = stat.min,
            sourceLabel = wearSourceLabel(stat.sourceId, stat.sourceName),
        )
    }
    return DeviceStat(
        average = legacy?.average,
        max = legacy?.max,
        min = legacy?.min,
        sourceLabel = legacySource,
    )
}

/** 统计的副信息（「最高 · 最低」）；没有平均数 ⇒ 不给副信息（**不显 0**）。 */
@Composable
private fun statDetail(stat: DeviceStat, unit: String): String? {
    if (stat.average == null) return null
    val parts = listOfNotNull(
        stat.max?.let { stringResource(CoreR.string.wear_detail_health_stat_max, "${it.toInt()} $unit") },
        stat.min?.let { stringResource(CoreR.string.wear_detail_health_stat_min, "${it.toInt()} $unit") },
    )
    return parts.takeIf { it.isNotEmpty() }?.joinToString(STAT_SEPARATOR)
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

/** 横轴时间格式。 */
private val HM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
