package com.gohiking.feature.recording

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.altitudeSourceChannelOrNull
import com.gohiking.core.designsystem.component.wear.unitRes
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.location.step.StepWire
import com.gohiking.core.model.AltitudeSource
import com.gohiking.core.wearable.arbitration.MetricClass

/**
 * 记录页 · **手机侧**的指标条目（PRD §6.11.6 指标全集里的手机侧那几项）。
 *
 * ## 来源怎么定的
 *
 * | 指标 | 来源 | 依据 |
 * | --- | --- | --- |
 * | 气压 | 本机气压计 | 本机气压传感器链（**当前没有读数接口 ⇒ 无数据**） |
 * | 海拔 / 爬升 | 本机气压计 / 本机 GPS | **真实海拔来源**（[AltitudeSource]）⇒ 见下 |
 * | 步数 | 本机计步器 / 手动输入 | 既有计步链（四级降级；`MANUAL` = 手动录入） |
 * | 配速 / 速度 | 本机 GPS | 轨迹与海拔同一坐标系 |
 *
 * ⚠ **手机口径是这些量的唯一权威**（PRD `F-WEAR-33` / D-37）：设备若也上报 ⇒ 由仲裁选源，
 *   界面上**显示的那一条的来源即生效源**（见 `pickEffectiveEntry`）。
 *
 * ## ⚠ 海拔来源**不猜**（审查修复：STD-7-08）
 *
 * ⚠ 此前这里**按「本机有没有气压计」猜**来源名 ⇒ **来源名可能说谎**
 *   （本仓红线：「来源说谎了（比数值本身更糟）」；CONTRIBUTING §2.6「数据不编造」）。
 * ⇒ 现在由**调用方**给出**真实海拔来源**（[AltitudeSource]），
 *   通道映射走设计系统的 [altitudeSourceChannel]（**一处口径**，与记录详情页一致）。
 *
 * ⚠ 步数来源用 **`core:location` 的 [StepWire]**（权威出处）⇒ **不再抄一份** `"MANUAL"`
 *   字面量（审查修复：STD-7-10）。
 *
 * ⚠ 这六项是**仲裁候选**，不等于「指标卡要逐项列出来的东西」：
 *   记录页的指标卡**逐项列出全集指标**（PRD `F-WEAR-34`，审查修复：SPC-7-09）
 *   —— 同一屏出现两份同样的数是**布局问题**，**不用「隐藏项」解决**。
 *   但**候选一个都不能少** —— 删掉候选会让步数在「表没报步数」时退化成「无数据」。
 *
 * ⚠ **气压读数目前拿不到**（`SessionState.Active` 不含 hPa）⇒ 该项无数据；
 *   数据层把气压读数暴露出来后，这里自然就有值了。
 *
 * @param active 当前记录会话（可空 ⇒ 手机侧还没有数）。
 * @param altitudeSource **真实**的海拔来源（[AltitudeSource]；由调用方从会话状态给出）。
 */
@Composable
fun phoneMetricEntries(
    active: SessionState.Active?,
    altitudeSource: AltitudeSource?,
): List<WearMetricEntry> {
    // ⚠⚠ **来源可空**（审查修复：STD-7-08）⇒ 「还没标定」⇒ **没有来源 id、没有来源名**
    //   ⇒ ⇒ 界面**不显示来源**（⚠ **不猜**：猜 = 来源说谎，比数值本身更糟）
    val altitudeSourceId = remember(altitudeSource) {
        altitudeSourceChannelOrNull(altitudeSource)?.let { wearPhoneSourceId(it) }
    }
    // ⚠ 手机步数链：只有「真的在报」的那几级才配当候选（UNAVAILABLE ⇒ 手机没有步数源）。
    val stepChannel = when (active?.stepWire) {
        null -> null
        StepWire.MANUAL -> WearPhoneChannel.MANUAL
        StepWire.SENSOR_COUNTER,
        StepWire.SENSOR_DETECTOR,
        StepWire.ACCEL_ALGORITHM,
        -> WearPhoneChannel.STEP_COUNTER
        else -> null
    }
    val stepSourceId = remember(stepChannel) { stepChannel?.let { wearPhoneSourceId(it) } }
    val gpsSourceId = remember { wearPhoneSourceId(WearPhoneChannel.GPS) }
    val barometerSourceId = remember { wearPhoneSourceId(WearPhoneChannel.BAROMETER) }
    val altitudeLabel = altitudeSourceId?.let { wearSourceLabel(it, null) }
    val stepLabel = stepSourceId?.let { wearSourceLabel(it, null) }
    val gpsSource = wearSourceLabel(gpsSourceId, null)
    val stepsUnit = MetricClass.STEPS.unitRes()?.let { stringResource(it) }

    return remember(active, altitudeLabel, stepLabel, gpsSource, stepsUnit) {
        listOf(
            // 气压：本机气压计链（⚠ 当前拿不到读数 ⇒ 无数据）
            WearMetricEntry(
                metric = MetricClass.PRESSURE,
                value = null,
                source = null,
                sourceId = barometerSourceId,
            ),
            // 海拔：**真实海拔来源**（气压计融合 / 纯 GPS / 手动校准后的 GPS 基准）
            WearMetricEntry(
                metric = MetricClass.ALTITUDE,
                value = active?.currentAltitudeM?.let { Formatters.metersText(it) },
                source = altitudeLabel,
                sourceId = altitudeSourceId,
            ),
            // 爬升：累计爬升（可累加量 ⇒ 记录期锁定来源）
            WearMetricEntry(
                metric = MetricClass.ASCENT,
                value = active?.let { Formatters.metersText(it.ascentM) },
                source = altitudeLabel,
                sourceId = altitudeSourceId,
            ),
            // 步数：既有计步链（手机口径唯一权威）
            WearMetricEntry(
                metric = MetricClass.STEPS,
                value = active?.stepCount?.takeIf { it >= 0 }?.toString(),
                unit = stepsUnit,
                source = stepLabel,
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
