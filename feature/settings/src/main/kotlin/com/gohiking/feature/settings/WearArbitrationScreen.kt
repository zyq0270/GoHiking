package com.gohiking.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gohiking.core.designsystem.component.wear.group
import com.gohiking.core.designsystem.component.wear.labelRes
import com.gohiking.core.designsystem.component.wear.metricIcon
import com.gohiking.core.designsystem.component.wear.titleRes
import com.gohiking.core.designsystem.component.wear.wearSourceLabel
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourcePreference
import com.gohiking.core.wearable.arbitration.isEditable
import com.gohiking.core.wearable.domain.EDITABLE_SLEEP_STAGES
import com.gohiking.core.wearable.domain.SleepStage

/**
 * 「数据仲裁」子页（PRD `F-WEAR-39` / `F-WEAR-41`；DEV §9.3 **D-115** ⑧）。
 *
 * ## 页面结构（自上而下）
 *
 * 1. **场景切换**：`运动（记录中）` / `日常（常态采集）` 两个筹码 —— **两套各自独立**，
 *    改一套不动另一套（`F-WEAR-41` ③）；
 * 2. 一句说明：两套互不影响 + **颗粒度只对之后新采的数据生效**（切换场景不重算历史）；
 * 3. **逐项指标**（按指标全集分组）：策略 / 优先级 / 掉线判定 / 输出颗粒度 + **当前生效源**；
 * 4. 底部「恢复全部缺省」。
 *
 * ## ⚠ 不新增视觉语言（PRD `F-WEAR-09`）
 *
 * 复用本模块既有的 `WearTopBar` / `WearSectionTitle` / `WearDivider` / 卡片（12dp 圆角 + surface），
 * 指标名与图标取设计系统的 [labelRes] / [metricIcon]，取值行复用设置页根页的「标签 + 取值 + 箭头」
 * 形态与单选对话框。**这页看起来就是同一个 App 里的另一个设置页。**
 */
@Composable
fun WearArbitrationScreen(
    viewModel: WearArbitrationViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scenario by viewModel.scenario.collectAsStateWithLifecycle()
    val config by viewModel.config.collectAsStateWithLifecycle()
    val sources by viewModel.currentSources.collectAsStateWithLifecycle()
    // ⚠⚠ 审查整改：D-151 —— 睡眠阶段优先级（⚠ 用户排的顺序）
    val sleepStagePriority by viewModel.sleepStagePriority.collectAsStateWithLifecycle()

    var choice by remember { mutableStateOf<WearArbitrationChoice?>(null) }
    var confirmResetAll by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        WearTopBar(
            title = stringResource(CoreR.string.wear_arb_page_title),
            onBack = onBack,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            // ---- 场景切换（两套各自独立） ----
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = scenario == GranularityScenario.SPORT,
                    onClick = { viewModel.setScenario(GranularityScenario.SPORT) },
                    label = { Text(stringResource(CoreR.string.wear_arb_scenario_sport)) },
                )
                FilterChip(
                    selected = scenario == GranularityScenario.AMBIENT,
                    onClick = { viewModel.setScenario(GranularityScenario.AMBIENT) },
                    label = { Text(stringResource(CoreR.string.wear_arb_scenario_ambient)) },
                )
            }
            Text(
                text = stringResource(
                    if (scenario == GranularityScenario.SPORT) {
                        CoreR.string.wear_arb_scenario_sport_desc
                    } else {
                        CoreR.string.wear_arb_scenario_ambient_desc
                    },
                ),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp),
            )
            Text(
                text = stringResource(CoreR.string.wear_arb_scenario_note),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp),
            )

            // ---- 逐项指标（按指标全集分组；顺序 = MetricClass 声明顺序 = PRD 表格顺序） ----
            for ((group, metrics) in MetricClass.entries.groupBy { it.group }) {
                WearSectionTitle(stringResource(group.titleRes()))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    Column {
                        metrics.forEachIndexed { index, metric ->
                            if (index > 0) WearDivider()
                            WearArbitrationMetricBlock(
                                metric = metric,
                                rule = config.ruleOf(metric),
                                granularity = config.granularityOf(metric),
                                overridden = config.isOverridden(metric),
                                sourceLabel = sources[metric]?.let {
                                    wearSourceLabel(it.sourceId, it.sourceName)
                                },
                                // ⚠⚠ 审查整改：D-151 —— 睡眠的**阶段优先级**可由用户排
                                //   （⚠ 其余指标的四个旋钮对睡眠**不适用** ⇒ 睡眠走**专属编辑器**）
                                sleepStagePriority = sleepStagePriority,
                                onMoveSleepStageUp = { index -> viewModel.moveSleepStageUp(index) },
                                onPick = { field -> choice = WearArbitrationChoice(metric, field) },
                                onReset = { viewModel.resetMetric(metric) },
                            )
                        }
                    }
                }
            }

            // ---- 全部恢复缺省（破坏性 ⇒ 二次确认） ----
            OutlinedButton(
                onClick = { confirmResetAll = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 16.dp)
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(CoreR.string.wear_arb_reset_all))
            }
        }
    }

    // ---- 单选对话框（与设置页根页同一形态：标题 + 单选列表 + 取消） ----
    choice?.let { target ->
        WearArbitrationChoiceDialog(
            target = target,
            rule = config.ruleOf(target.metric),
            granularity = config.granularityOf(target.metric),
            onPick = { picked ->
                when (picked) {
                    is WearArbitrationChoice.Strategy -> viewModel.setStrategy(target.metric, picked.strategy)
                    is WearArbitrationChoice.Preference ->
                        viewModel.setSourcePreference(target.metric, picked.preference)
                    is WearArbitrationChoice.Debounce ->
                        viewModel.setSwitchDebounce(target.metric, picked.debounceMs)
                    is WearArbitrationChoice.GranularityPick ->
                        viewModel.setGranularity(target.metric, picked.granularity)
                }
                choice = null
            },
            onDismiss = { choice = null },
        )
    }

    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text(stringResource(CoreR.string.wear_arb_reset_all)) },
            text = { Text(stringResource(CoreR.string.wear_arb_reset_all_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmResetAll = false
                        viewModel.resetAll()
                    },
                ) {
                    Text(stringResource(CoreR.string.common_action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }
}

/**
 * 一项指标的**配置块**。
 *
 * - 标题行：图标 + 指标名 + 「已改」标记 + 「恢复缺省」（只有改过才有）；
 * - 「当前生效源」：**哪个源在报这个数**（`F-WEAR-39` ⑤ ⇒ 用户要能一眼看出这个数是谁给的）；
 * - 四个取值行：策略 / 优先级 / 掉线判定 / 输出颗粒度。
 *
 * ⚠ **设备属性族**（电量 / 设备信息 / 睡眠）**不可编辑**（`F-WEAR-39` ④）
 *   ⇒ 取值照常显示（**不灰到看不出是什么**：取值仍是次要色，不是禁用色），
 *   只是没有箭头、点不动，并在下面写清楚**为什么**不能改。
 */
@Composable
private fun WearArbitrationMetricBlock(
    metric: MetricClass,
    rule: ArbitrationRule,
    granularity: Granularity,
    overridden: Boolean,
    sourceLabel: String?,
    onPick: (WearArbitrationField) -> Unit,
    onReset: () -> Unit,
    /**
     * ⚠ **睡眠阶段优先级**（⚠ 审查整改：**D-151**）—— ⚠ **只有睡眠用**。
     */
    sleepStagePriority: List<SleepStage>,
    /** 把睡眠阶段的某一档**上移一位**（⚠ 审查整改：D-151）。 */
    onMoveSleepStageUp: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val editable = metric.isEditable
    // ⚠⚠ **睡眠走「区间仲裁」**（不是数值仲裁）⇒ ⇒ 那四个旋钮对它**不适用**
    //   ⇒ ⇒ 睡眠**不锁**、但改成**专属的阶段优先级编辑器**（⚠ 裁定 2-3「要列且可编辑」）
    //   ⇒ ⇒ ⚠ **绝不**把四个旋钮开放给睡眠（⚠ 开放了也是**改了没用**的假旋钮）。
    val isSleep = metric == MetricClass.SLEEP
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        // ---- 标题行 ----
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = metric.metricIcon(),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(metric.labelRes()),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!editable && !isSleep) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            if (overridden) {
                WearModifiedBadge()
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = onReset,
                    modifier = Modifier.heightIn(min = 36.dp),
                ) {
                    Text(
                        text = stringResource(CoreR.string.wear_arb_reset_one),
                        fontSize = 12.sp,
                    )
                }
            }
        }

        // ---- 当前生效源 ----
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(CoreR.string.wear_arb_source_label),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = sourceLabel ?: stringResource(CoreR.string.wear_arb_source_none),
                fontSize = 12.sp,
                color = if (sourceLabel == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        // ---- 睡眠：**专属的阶段优先级编辑器**（⚠ 审查整改：D-151）----
        if (isSleep) {
            WearSleepStagePriorityEditor(
                order = sleepStagePriority,
                onMoveUp = onMoveSleepStageUp,
            )
        } else {
        // ---- 四个取值行 ----
        WearArbitrationValueRow(
            label = stringResource(CoreR.string.wear_arb_strategy_label),
            // ⚠ 睡眠行用**专属文案**（睡眠不进数值仲裁 ⇒ 不能显示「只用第一个来源」）
            value = stringResource(WearArbitrationFormat.strategyLabelRes(metric, rule.strategy)),
            editable = editable,
            onClick = { onPick(WearArbitrationField.STRATEGY) },
        )
        WearArbitrationValueRow(
            label = stringResource(CoreR.string.wear_arb_preference_label),
            value = stringResource(WearArbitrationFormat.preferenceLabelRes(rule.sourcePreference)),
            editable = editable,
            onClick = { onPick(WearArbitrationField.PREFERENCE) },
        )
        WearArbitrationValueRow(
            label = stringResource(CoreR.string.wear_arb_debounce_label),
            value = debounceText(rule.switchDebounceMs),
            editable = editable,
            onClick = { onPick(WearArbitrationField.DEBOUNCE) },
        )
        WearArbitrationValueRow(
            label = stringResource(CoreR.string.wear_arb_granularity_label),
            value = stringResource(WearArbitrationFormat.granularityLabelRes(granularity)),
            editable = editable,
            onClick = { onPick(WearArbitrationField.GRANULARITY) },
        )

        // ⚠ 选了融合策略就说清楚它**到底怎么合并**
        //   （「取中位数」不是平均；「取最大值」是为「某个源不报数 / 报 0」准备的；PRD G2）
        val strategyNoteRes = WearArbitrationFormat.strategyNoteRes(rule.strategy)
        if (editable && strategyNoteRes != null) {
            Text(
                text = stringResource(strategyNoteRes),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        // ⚠ 设备属性族：**为什么**不能改（`F-WEAR-39` ④）
        //   ⚠ **睡眠单独一条**（设备属性族那条说「不合并」⇒ 与上一行「按时间段合并」自相矛盾）
        //   ⚠ 电量 / 设备信息**继续用**设备属性族那条（对它们是准确的 ⇒ 一个字都不改）
        //   ⚠⚠ **睡眠不走这条**（⚠ 它有**专属编辑器** ⇒ 不是「不能改」⇒ 一字都不该出现在它身上）
        if (!editable) {
            Text(
                text = stringResource(WearArbitrationFormat.readOnlyNoteRes(metric)),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        }
    }
}

/**
 * 取值行：标签（左）+ 取值（右）+ 箭头（可改时）。
 *
 * ⚠ **可改**的取值用 `primary`（与设置页根页的 `SelectRow` 同一信号：**这个值能点**）；
 *   **只读**的取值用 `onSurfaceVariant`（**不是**禁用色 —— 灰到看不出是什么就等于没显示）。
 */
@Composable
private fun WearArbitrationValueRow(
    label: String,
    value: String,
    editable: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .then(if (editable) Modifier.clickable(onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            fontSize = 14.sp,
            color = if (editable) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
        if (editable) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 「已改」标记（用户改过这一项 ⇒ 缺省不再是缺省）。 */
@Composable
private fun WearModifiedBadge(modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier,
    ) {
        Text(
            text = stringResource(CoreR.string.wear_arb_modified),
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** 掉线判定时长的显示文本（档位 ⇒ 预设文案；不是档位 ⇒ 自定义秒数）。 */
@Composable
private fun debounceText(debounceMs: Long): String {
    WearArbitrationFormat.debouncePresetRes(debounceMs)?.let { return stringResource(it) }
    val seconds = WearArbitrationFormat.debounceCustomSeconds(debounceMs)
        ?: return stringResource(CoreR.string.wear_arb_debounce_never)
    return stringResource(CoreR.string.wear_arb_debounce_custom, seconds)
}

/** 可改的字段（决定对话框里列哪一组选项）。 */
private enum class WearArbitrationField {
    STRATEGY,
    PREFERENCE,
    DEBOUNCE,
    GRANULARITY,
}

/** 一次选择请求（指标 × 字段）。 */
private data class WearArbitrationChoice(
    val metric: MetricClass,
    val field: WearArbitrationField,
) {
    /** 选中的策略。 */
    data class Strategy(val strategy: ArbitrationStrategy) : WearArbitrationValue

    /** 选中的来源优先级。 */
    data class Preference(val preference: SourcePreference) : WearArbitrationValue

    /** 选中的掉线判定时长（毫秒）。 */
    data class Debounce(val debounceMs: Long) : WearArbitrationValue

    /** 选中的输出颗粒度。 */
    data class GranularityPick(val granularity: Granularity) : WearArbitrationValue
}

/** 对话框里被选中的那一个值。 */
private sealed interface WearArbitrationValue

/**
 * 单选对话框（**与设置页根页同一形态**：标题 + 单选列表 + 取消）。
 *
 * ⚠ 标题带指标名（`心率 · 策略`）—— 对话框盖住整屏，不写清楚在改哪一项会改错。
 */
@Composable
private fun WearArbitrationChoiceDialog(
    target: WearArbitrationChoice,
    rule: ArbitrationRule,
    granularity: Granularity,
    onPick: (WearArbitrationValue) -> Unit,
    onDismiss: () -> Unit,
) {
    val metricName = stringResource(target.metric.labelRes())
    val fieldLabel = when (target.field) {
        WearArbitrationField.STRATEGY -> stringResource(CoreR.string.wear_arb_strategy_label)
        WearArbitrationField.PREFERENCE -> stringResource(CoreR.string.wear_arb_preference_label)
        WearArbitrationField.DEBOUNCE -> stringResource(CoreR.string.wear_arb_debounce_label)
        WearArbitrationField.GRANULARITY -> stringResource(CoreR.string.wear_arb_granularity_label)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(stringResource(CoreR.string.wear_arb_choice_title, metricName, fieldLabel)) },
        text = {
            Column {
                when (target.field) {
                    WearArbitrationField.STRATEGY -> ArbitrationStrategy.entries.forEach { strategy ->
                        WearArbitrationOption(
                            label = stringResource(WearArbitrationFormat.strategyLabelRes(strategy)),
                            selected = strategy == rule.strategy,
                            onClick = { onPick(WearArbitrationChoice.Strategy(strategy)) },
                        )
                    }
                    WearArbitrationField.PREFERENCE -> SourcePreference.entries.forEach { preference ->
                        WearArbitrationOption(
                            label = stringResource(WearArbitrationFormat.preferenceLabelRes(preference)),
                            selected = preference == rule.sourcePreference,
                            onClick = { onPick(WearArbitrationChoice.Preference(preference)) },
                        )
                    }
                    WearArbitrationField.DEBOUNCE -> WearArbitrationFormat.DEBOUNCE_OPTIONS.forEach { ms ->
                        WearArbitrationOption(
                            label = debounceText(ms),
                            selected = ms == rule.switchDebounceMs,
                            onClick = { onPick(WearArbitrationChoice.Debounce(ms)) },
                        )
                    }
                    WearArbitrationField.GRANULARITY -> Granularity.entries.forEach { item ->
                        WearArbitrationOption(
                            label = stringResource(WearArbitrationFormat.granularityLabelRes(item)),
                            selected = item == granularity,
                            onClick = { onPick(WearArbitrationChoice.GranularityPick(item)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(CoreR.string.common_action_cancel))
            }
        },
    )
}

/** 对话框里的一行选项（单选钮 + 文案）。 */
@Composable
private fun WearArbitrationOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(text = label, fontSize = 14.sp)
    }
}

/**
 * **睡眠阶段优先级编辑器**（⚠ 审查整改：**D-151**）。
 *
 * ## ⭐ 为什么睡眠要**专属**编辑器（而不是开放那四个旋钮）
 *
 * ⚠⚠ 睡眠走的是**区间仲裁**（`domain.mergeSleepNights` ⇒ 多源重叠时**按阶段优先级择优**），
 * **不是**数值仲裁（策略 / 优先级 / 滞回 / 融合）⇒ ⇒ 那四个旋钮对睡眠**一个都不适用**
 * ⇒ ⇒ 开放它们 = 给用户四个「**改了也没用**」的假旋钮（⚠ 比锁着更糟 ⇒ 界面在骗人）。
 * ⇒ ⇒ 睡眠**唯一**真能改的旋钮是**阶段优先级的顺序** ⇒ ⇒ 这里就排它。
 *
 * ## 交互：**点「上移」把某一档提到前面**
 *
 * ⚠ 顺序**下标越小 = 优先级越高**（= 重叠时**先被选中**的那个）。
 * ⚠ **已经是第一档 ⇒ 不给「上移」**（⚠ 没有「再上一位」这个位置）。
 * ⚠ 「睡眠中（深浅未分）」**不参与排序**（⚠ 兜底档 ⇒ 恒最弱 ⇒ 恒在最后）。
 */
@Composable
private fun WearSleepStagePriorityEditor(
    order: List<SleepStage>,
    onMoveUp: (Int) -> Unit,
) {
    val editable = order.filter { it in EDITABLE_SLEEP_STAGES }
    Column(modifier = Modifier.padding(top = 4.dp)) {
        Text(
            text = stringResource(CoreR.string.wear_arb_sleep_priority_title),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        editable.forEachIndexed { index, stage ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(sleepStageLabelRes(stage)),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (index > 0) {
                    TextButton(
                        onClick = { onMoveUp(index) },
                        modifier = Modifier.heightIn(min = 36.dp),
                    ) {
                        Text(
                            text = stringResource(CoreR.string.wear_arb_sleep_priority_move_up),
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(CoreR.string.wear_arb_sleep_priority_note),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
