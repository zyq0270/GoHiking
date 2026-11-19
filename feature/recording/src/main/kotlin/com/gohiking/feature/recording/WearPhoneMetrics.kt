package com.gohiking.feature.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.unitRes
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.wearable.arbitration.MetricClass

/**
 * 记录页 · **手机侧**的指标条目（PRD §6.11.6 指标全集里的手机侧那几项）。
 *
 * ## 来源怎么定的
 *
 * | 指标 | 来源 | 依据 |
 * | --- | --- | --- |
 * | 气压 | 本机气压计 | 本机气压传感器链（**当前没有读数接口 ⇒ 无数据**） |
 * | 海拔 / 爬升 | 本机气压计 / 本机 GPS | 本机有气压计 ⇒ 融合海拔（否则纯 GPS） |
 * | 步数 | 本机计步器 / 手动输入 | 既有计步链（四级降级；`MANUAL` = 手动录入） |
 * | 配速 / 速度 | 本机 GPS | 轨迹与海拔同一坐标系 |
 *
 * ⚠ **手机口径是这些量的唯一权威**（PRD `F-WEAR-33` / D-37）：设备若也上报 ⇒ 由仲裁选源，
 * 界面上**显示的那一条的来源即生效源**（见 `pickEffectiveEntry`）。
 *
 * ⚠ 这六项是**仲裁候选**，不等于「指标卡要逐项列出来的东西」：记录页的指标卡通过
 * `hiddenMetrics` 把气压 / 海拔 / 爬升 / 配速 / 速度交给 recstats 展示（所有者 2026-11-19）；
 * 但**候选一个都不能少** —— 删掉候选会让步数在「表没报步数」时退化成「无数据」。
 *
 * ⚠ **气压读数目前拿不到**（`SessionState.Active` 不含 hPa）⇒ 该项无数据；
 * 记录页里它本来也由 recstats 负责展示，所以卡片不会再列它。
 * 数据层把气压读数暴露出来后，这里自然就有值了。
 */
@Composable
fun phoneMetricEntries(
    active: SessionState.Active?,
    hasBarometer: Boolean,
): List<WearMetricEntry> {
    val altitudeSourceId = remember(hasBarometer) {
        wearPhoneSourceId(if (hasBarometer) WearPhoneChannel.BAROMETER else WearPhoneChannel.GPS)
    }
    val stepSourceId = remember(active?.stepWire) {
        wearPhoneSourceId(
            if (active?.stepWire == STEP_WIRE_MANUAL) WearPhoneChannel.MANUAL else WearPhoneChannel.STEP_COUNTER,
        )
    }
    val gpsSourceId = remember { wearPhoneSourceId(WearPhoneChannel.GPS) }
    val barometerSourceId = remember { wearPhoneSourceId(WearPhoneChannel.BAROMETER) }
    val altitudeSource = wearSourceLabel(altitudeSourceId, null)
    val stepSource = wearSourceLabel(stepSourceId, null)
    val gpsSource = wearSourceLabel(gpsSourceId, null)
    val stepsUnit = MetricClass.STEPS.unitRes()?.let { stringResource(it) }

    return remember(active, altitudeSource, stepSource, gpsSource, stepsUnit) {
        listOf(
            // 气压：本机气压计链（⚠ 当前拿不到读数 ⇒ 无数据；指标卡里也不列它，由 recstats 负责）
            WearMetricEntry(
                metric = MetricClass.PRESSURE,
                value = null,
                source = null,
                sourceId = barometerSourceId,
            ),
            // 海拔：本机融合海拔（气压计优先，否则 GPS）
            WearMetricEntry(
                metric = MetricClass.ALTITUDE,
                value = active?.currentAltitudeM?.let { Formatters.metersText(it) },
                source = altitudeSource,
                sourceId = altitudeSourceId,
            ),
            // 爬升：累计爬升（可累加量 ⇒ 记录期锁定来源）
            WearMetricEntry(
                metric = MetricClass.ASCENT,
                value = active?.let { Formatters.metersText(it.ascentM) },
                source = altitudeSource,
                sourceId = altitudeSourceId,
            ),
            // 步数：既有计步链（手机口径唯一权威）
            WearMetricEntry(
                metric = MetricClass.STEPS,
                value = active?.stepCount?.takeIf { it >= 0 }?.toString(),
                unit = stepsUnit,
                source = stepSource,
                sourceId = stepSourceId,
            ),
            // 配速：与轨迹 / 海拔同一坐标系 ⇒ 本机 GPS
            WearMetricEntry(
                metric = MetricClass.PACE,
                value = active?.avgPaceSecPerKm?.let { Formatters.paceText(it.toLong()) },
                source = gpsSource,
                sourceId = gpsSourceId,
            ),
            // 速度：同上
            WearMetricEntry(
                metric = MetricClass.SPEED,
                value = active?.currentSpeedMps?.let { Formatters.speedText(it) },
                source = gpsSource,
                sourceId = gpsSourceId,
            ),
        )
    }
}

/** 手动录入的步数来源（`TripEntity.stepSource` 的 wire 值）。 */
private const val STEP_WIRE_MANUAL = "MANUAL"
