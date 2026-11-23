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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearMetricFoldRow
import com.gohiking.core.designsystem.component.wear.WearMetricTile
import com.gohiking.core.designsystem.component.wear.WearStatusLine
import com.gohiking.core.designsystem.component.wear.pickEffectiveEntry
import com.gohiking.core.designsystem.component.wear.statusIcon
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthSample

/**
 * 记录页 · 设备指标卡（docs/WEARABLE-HEALTH-DVICE.md §9.1 / PRD `F-WEAR-34`）。
 *
 * ## 列什么：**指标全集**，不是「这台设备声称能报什么」
 *
 * - 清单 = 仲裁层 `MetricClass`（**16 项**，**唯一口径**）⇒ 本卡逐项列出；
 * - **每一项标注当前来源**（设备名 /「本机气压计」…）⇒ 谁报的这个数，一眼看见。
 *
 * ## 怎么显示（所有者 2026-11-18 定的口径）
 *
 * ① **有数据的项 ⇒ 直接显示**（数值 + 来源）；
 * ② **没有数据的项 ⇒ 默认收起**（折叠行「N 项无数据」，**可手动展开**；展开后逐项写明「无数据」），
 *    —— 不是不列，只是默认不占版面；
 * ③ **只有「整个健康链路不可用」才让整卡不出现**：无设备 / 未采集 ⇒ 调用方不画这张卡；
 *    未连接时卡片仍在（状态行说明为什么没数 —— §9.1「状态行永远存在」）。
 *    ⇒ 「某几项没数据」**不构成**整卡消失的理由。
 *
 * ## ⚠ 手机侧那几项**照列**（审查修复：SPC-7-09）
 *
 * ⚠ PRD `F-WEAR-34`（P0）：「**记录页指标卡**…**逐项列出全集指标**
 *   （…气压 / 海拔 / 爬升 / 步数 / 配速 / 速度）」⇒ **不用「隐藏项」**。
 * ⚠ 此前本卡用 `hiddenMetrics` 把 recstats 已经展示过的那几项**藏起来**
 *   ⇒ 与规格不符（PRD / DEV 修订记录均无此口径）⇒ **参数与筛选逻辑一并删除**。
 * ⚠ 同一屏出现两份同样的数是**布局问题** ⇒ 由布局解决，**不靠隐藏数据**解决。
 *
 * ⚠ **候选不能跟着删**：步数必须「设备优先、手机降级为候选」——
 *   手机没随身带时，手表有步数也要能显示；手机在旁边时，手机步数也是候选之一。
 *   删掉手机候选 ⇒ 表没报步数时就会退化成「无数据」，那是错的。
 *   ⇒ [phoneCandidates]（**参与仲裁**）与「要渲染哪些项」是两件事。
 *
 * ## 硬约束
 *
 * - 非 `READY` ⇒ 设备侧的值**全部不可信** ⇒ 显示「无数据」，**绝不显示冻结值**（§9.0.4）。
 *
 * @param phoneCandidates **手机侧**的指标条目（气压 / 海拔 / 爬升 / 步数 / 配速 / 速度）。
 *   来源名已由调用方本地化（"本机气压计"…）。
 * @param deviceStepSample 设备侧的**最新步数样本**（可空）。有它 ⇒ 步数由设备提供
 *   （「手机没随身带，但手表一直戴着」的场景）⇒ 与手机步数一起进仲裁，
 *   **显示生效源的那一个**（`MetricClass.STEPS` = 设备优先）。
 */
@Composable
fun WearDeviceCard(
    connection: HealthConnection,
    snapshot: HealthSnapshot,
    deviceName: String,
    modifier: Modifier = Modifier,
    phoneCandidates: List<WearMetricEntry> = emptyList(),
    deviceStepSample: HealthSample? = null,
) {
    val state = connection.state
    // 非 READY 时，所有值都不可信（断链 / 时钟未同步 ⇒ 立即过期，§9.0.4）
    // ⚠ 可信号由领域层给（唯一出处），UI 不再自己比较枚举（CLAUDE.md §3.3 红线）
    val trusted = state.dataTrustworthy
    val deviceEntries = deviceMetricEntries(snapshot, deviceName, trusted, deviceStepSample)
    // 逐项按「指标全集」列出：设备侧与手机侧都是候选源 ⇒ 按仲裁缺省优先级选出生效的那一条。
    val entries = remember(deviceEntries, phoneCandidates) {
        resolveCardEntries(deviceEntries, phoneCandidates)
    }
    // 口径（所有者 2026-11-18 定）：**有数据的项直接显示；没有数据的项默认收起**（可手动展开）。
    val (withData, withoutData) = entries.partition { it.hasData }
    var showNoData by rememberSaveable { mutableStateOf(false) }
    // 展开后的空项要写明「无数据」，而不是画一个「—」（所有者 2026-11-19 定）
    val noDataText = stringResource(CoreR.string.wear_metric_no_data)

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
            // 指标全集：**有数据的项直接显示**（值 + 来源）；**没有数据的项收进折叠行**（可展开）
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                MetricTileGrid(withData)
                if (withoutData.isNotEmpty()) {
                    WearMetricFoldRow(
                        count = withoutData.size,
                        expanded = showNoData,
                        onToggle = { showNoData = !showNoData },
                    )
                    if (showNoData) MetricTileGrid(withoutData, emptyText = noDataText)
                }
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

/**
 * 指标全集 → 卡片要渲染的条目（**选源**）。
 *
 * 步骤：逐项把「设备侧 + 手机侧」的条目并成候选，交给 [pickEffectiveEntry] 按仲裁缺省优先级
 *   选出生效的那一条；都没有数据 ⇒ 造一个空条目（空态 ⇒ 折叠行 / 展开后「无数据」）。
 *
 * ⚠ 审查修复：SPC-7-09 —— **不再有「隐藏项」**（PRD `F-WEAR-34`：逐项列出全集指标）。
 *
 * ⚠ **血压与其它项同构**：本轮没有驱动产出 ⇒ 空条目 ⇒ **收进「N 项无数据」折叠行**
 *   （可手动展开；⚠ 取不到就收起，**绝不**编数据）。
 *
 * ⚠ 纯函数（不含 Composable 调用）⇒ 选源判定可以直接单元测试。
 */
internal fun resolveCardEntries(
    deviceEntries: List<WearMetricEntry>,
    phoneCandidates: List<WearMetricEntry>,
): List<WearMetricEntry> =
    MetricClass.entries.map { metric ->
        val candidates = deviceEntries.filter { it.metric == metric } +
            phoneCandidates.filter { it.metric == metric }
        pickEffectiveEntry(candidates, metric) ?: WearMetricEntry(metric = metric, value = null)
    }

/** 指标格两列排布。 */
@Composable
private fun MetricTileGrid(
    entries: List<WearMetricEntry>,
    emptyText: String? = null,
) {
    entries.chunked(2).forEach { row ->
        Row(modifier = Modifier.fillMaxWidth()) {
            row.forEach { entry ->
                WearMetricTile(
                    entry = entry,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = if (row.size == 2) 8.dp else 0.dp),
                    emptyText = emptyText,
                )
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/**
 * 设备侧的指标条目（实时快照）。
 *
 * ⚠ 快照里**没有**的项（体温 / 压力 / 睡眠 / 设备信息 / 活动距离 / 活动卡路里）⇒ **没有数据**
 *   ⇒ 收进折叠行，展开后写明「无数据」。
 *   数据层把 `HealthSnapshot` 扩项之后，这里自然就会显示真值（UI 不用改）。
 *
 * ⚠ `sourceId` 暂缺：设备侧条目的来源**显示名**就是设备名（`deviceName`），
 * 而选源只需要区分「手机侧 / 设备侧」，故这里留 null（等价于「设备侧」）。
 * 数据层接入仲裁输出后，这里改用仲裁给出的 `sourceId`。
 */
@Composable
private fun deviceMetricEntries(
    snapshot: HealthSnapshot,
    deviceName: String,
    trusted: Boolean,
    deviceStepSample: HealthSample?,
): List<WearMetricEntry> {
    val source = deviceName.takeIf { it.isNotBlank() }
    val hrUnit = stringResource(CoreR.string.wear_unit_bpm)
    val percentUnit = stringResource(CoreR.string.wear_unit_percent)
    val celsiusUnit = stringResource(CoreR.string.wear_unit_celsius)
    val stepsUnit = stringResource(CoreR.string.wear_unit_steps)
    // ⚠ 审查修复：SPC-7-05 —— 活动距离 / 活动卡路里（F-WEAR-46/47）**也要进候选**
    //   ⇒ 快照里没有它们时显示「无数据」（**不编造数值**），数据层接上后自然就有值。
    val metersUnit = stringResource(CoreR.string.wear_unit_meters)
    val kcalUnit = stringResource(CoreR.string.wear_unit_kcal)
    // 设备侧步数：样本自带来源（设备自述名 + wire 标识）⇒ 与手机步数一起进仲裁
    // ⚠ 非 READY（断链 / 过期）⇒ 设备侧的值一律不可信 ⇒ 不显示（绝不显示冻结值，§9.0.4）
    val deviceSteps = if (trusted) deviceStepSample?.value else null
    val deviceStepsSource = deviceStepSample?.sourceName?.takeIf { it.isNotBlank() } ?: source
    return remember(
        snapshot,
        trusted,
        source,
        hrUnit,
        percentUnit,
        celsiusUnit,
        stepsUnit,
        metersUnit,
        kcalUnit,
        deviceSteps,
        deviceStepsSource,
    ) {
        listOf(
            WearMetricEntry(
                metric = MetricClass.HEART_RATE,
                value = if (trusted) snapshot.heartRateBpm?.let { formatNumber(it) } else null,
                unit = hrUnit,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.SPO2,
                value = if (trusted) snapshot.spo2Percent?.let { formatNumber(it) } else null,
                unit = percentUnit,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.TEMPERATURE,
                value = null,
                unit = celsiusUnit,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.STRESS,
                value = null,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.SLEEP,
                value = null,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.BATTERY,
                value = if (trusted) snapshot.batteryPercent?.toString() else null,
                unit = percentUnit,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.DEVICE_INFO,
                value = null,
                source = source,
            ),
            // 步数：设备侧候选（「手机没随身带、手表一直戴着」⇒ 设备报步数）
            WearMetricEntry(
                metric = MetricClass.STEPS,
                value = deviceSteps?.let { formatNumber(it) },
                unit = stepsUnit,
                source = deviceStepsSource,
                sourceId = deviceStepSample?.sourceId,
            ),
            // ⚠ 活动距离 / 活动卡路里（F-WEAR-46/47）：快照里还没有 ⇒ **无数据**（不编造）
            WearMetricEntry(
                metric = MetricClass.DISTANCE,
                value = null,
                unit = metersUnit,
                source = source,
            ),
            WearMetricEntry(
                metric = MetricClass.CALORIES,
                value = null,
                unit = kcalUnit,
                source = source,
            ),
        )
    }
}

/** 低电量阈值（§9.0.3：≤ 20%）。 */
private const val LOW_BATTERY_PERCENT = 20

/** 数值取整显示（心率 72.4 → 72；血氧 96.8 → 97）。 */
private fun formatNumber(v: Double): String = v.toInt().toString()
