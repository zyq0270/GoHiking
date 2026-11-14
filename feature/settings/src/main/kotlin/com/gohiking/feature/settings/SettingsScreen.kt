package com.gohiking.feature.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import com.gohiking.core.common.diag.GhDiagnostics
import com.gohiking.core.designsystem.theme.GhColors
import com.gohiking.core.resources.R as CoreR

/** 数据组操作入口（M3-D2：SAF 导出/备份/导入由 app 壳层实现，设置页只放按钮） */
data class IoActions(
    val onExportAll: () -> Unit,
    val onBackup: () -> Unit,
    val onImport: () -> Unit,
)

/**
 * 设置页（P-14，DEV §5.2）：6 分组 + 分组内 Switch/Select/Number 三种行。
 * 选择项用对话框单选（避免下拉菜单在 TV/手机上的焦点问题）；数字项用 ± 步进（v1 简化，DEV §5.2）。
 * 导出/导入入口由 M3-D feature:io 接入后追加到「数据」分组。
 *
 * v0.7.0：新增诊断日志分组与换机备份引导；[onExportDiagnostics] / [onBackupNow] 由 app 壳层接线
 * （诊断日志 SAF 导出 / 立即触发全量 ZIP 备份），均带默认值，老调用点无需改动。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    settingsRepository: com.gohiking.core.datastore.SettingsRepository,
    hasBarometer: Boolean,
    onLanguageChanged: (String) -> Unit,
    ioActions: IoActions? = null,
    onExportDiagnostics: () -> Unit = {},
    onBackupNow: () -> Unit = {},
    extraBottomPadding: Dp = 0.dp, // Tab 模式：底部 tabbar 高度
    modifier: Modifier = Modifier,
) {
    val viewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { SettingsViewModel(settingsRepository, hasBarometer) }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    // N-12：语言切换由 Composable 侧消费一次性事件，ViewModel 不再持有 Activity 回调
    LaunchedEffect(viewModel) {
        viewModel.languageChanged.collect { onLanguageChanged(it) }
    }
    var selectTarget by remember { mutableStateOf<SettingItemUi.Select?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    // F-SET-07：语音播报试听面板（动作行触发；面板自行持有 TTS 引擎）
    var showVoiceTest by remember { mutableStateOf(false) }
    // v0.7.0：诊断日志体积。进入页面读一次，长按清除后重读刷新（GhDiagnostics 只访问应用私有目录）。
    val context = LocalContext.current
    var diagBytes by remember { mutableStateOf(GhDiagnostics.totalBytes(context)) }

    // N-11：targetSdk 35 强制 edge-to-edge；Tab 模式下无返回按钮（P-14 原型 appbar）
    Column(modifier = modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(CoreR.string.set_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
        }

        if (state.barometerHint) {
            Text(
                text = stringResource(CoreR.string.set_barometer_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        LazyColumn(
            modifier = Modifier.padding(top = 8.dp),
            contentPadding = PaddingValues(bottom = 16.dp + extraBottomPadding),
        ) {
            // P-14 原型：分组 = sec-title + 白卡（rowline + hairline）
            state.groups.forEach { group ->
                item(key = "group_${group.titleRes}") {
                    Text(
                        text = stringResource(group.titleRes),
                        fontSize = 13.sp,
                        color = GhColors.TextSecondary,
                        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = GhColors.Surface,
                    ) {
                        Column {
                            group.items.forEachIndexed { i, item ->
                                when (item) {
                                    is SettingItemUi.Switch -> {
                                        SwitchRow(item) { viewModel.toggle(item.key, it) }
                                        // v0.7.0 F-IO-04：GPX 开关旁补说明，让用户知道 GPX 会丢哪些数据。
                                        // 只加展示行，**不改开关的读写逻辑**（toggle/DataStore 原样保留）。
                                        if (item.key == "io_gpx") {
                                            Text(
                                                text = stringResource(CoreR.string.hist_gpx_note),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = GhColors.TextSecondary,
                                                modifier = Modifier.padding(bottom = 8.dp),
                                            )
                                        }
                                    }
                                    is SettingItemUi.Select -> SelectRow(item) { selectTarget = item }
                                    is SettingItemUi.Number -> NumberRow(item) { delta ->
                                        viewModel.numberChanged(
                                            item.key,
                                            (item.value + delta).coerceIn(item.min, item.max),
                                        )
                                    }
                                    // F-SET-07：动作行不落盘，点击直接开试听面板
                                    is SettingItemUi.Action -> ActionRow(item) {
                                        if (item.key == "voice_test") showVoiceTest = true
                                    }
                                }
                                if (i < group.items.size - 1) HorizontalDivider(color = GhColors.Line2, thickness = 1.dp)
                            }
                        }
                    }
                }
            }

            // 数据操作（M3-D2：SAF 导出/备份/导入，行式入口）
            ioActions?.let { actions ->
                item(key = "io_actions") {
                    Text(
                        text = stringResource(CoreR.string.set_group_data),
                        fontSize = 13.sp,
                        color = GhColors.TextSecondary,
                        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                    )
                    Surface(shape = RoundedCornerShape(12.dp), color = GhColors.Surface) {
                        Column {
                            SettingsActionRow(stringResource(CoreR.string.io_export_all), actions.onExportAll)
                            HorizontalDivider(color = GhColors.Line2, thickness = 1.dp)
                            SettingsActionRow(stringResource(CoreR.string.io_backup), actions.onBackup)
                            HorizontalDivider(color = GhColors.Line2, thickness = 1.dp)
                            SettingsActionRow(stringResource(CoreR.string.io_import), actions.onImport)
                        }
                    }
                }
            }

            // v0.7.0 诊断日志分组：显示当前日志体积（0 显示 set_diag_empty）；点击导出、长按清除并刷新。
            // 导出成功提示 set_diag_exported 由 app 层在 onExportDiagnostics 回调里显示（本回调无返回值）。
            item(key = "diag_group") {
                Text(
                    text = stringResource(CoreR.string.set_diag_group),
                    fontSize = 13.sp,
                    color = GhColors.TextSecondary,
                    modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                )
                Surface(shape = RoundedCornerShape(12.dp), color = GhColors.Surface) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = onExportDiagnostics,
                                onLongClick = {
                                    GhDiagnostics.clear(context)
                                    diagBytes = GhDiagnostics.totalBytes(context)
                                },
                            )
                            .padding(horizontal = 13.dp, vertical = 12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(CoreR.string.set_diag_title),
                                fontSize = 15.sp,
                                color = GhColors.TextPrimary,
                            )
                            Text(
                                text = stringResource(CoreR.string.set_diag_export),
                                fontSize = 12.sp,
                                color = GhColors.TextSecondary,
                            )
                        }
                        Text(
                            text = if (diagBytes <= 0L) {
                                stringResource(CoreR.string.set_diag_empty)
                            } else {
                                SettingsFormat.diagSizeText(diagBytes)
                            },
                            fontSize = 13.sp,
                            color = GhColors.TextTertiary,
                        )
                    }
                }
            }

            // v0.7.0 换机备份引导（数据保全）：纯提示 + 立即备份按钮，不改 allowBackup=false 的产品定位。
            item(key = "data_backup_guide") {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = GhColors.Surface,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 13.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(CoreR.string.set_data_backup_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = GhColors.TextSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onBackupNow) {
                            Text(
                                text = stringResource(CoreR.string.set_data_backup_now),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            // 「关于」入口已迁到「我的」页（P-21，2026-11-11 真机反馈）——本组只留「恢复默认」。
            item(key = "about_reset") {
                Text(
                    text = stringResource(CoreR.string.set_group_other),
                    fontSize = 13.sp,
                    color = GhColors.TextSecondary,
                    modifier = Modifier.padding(top = 18.dp, bottom = 6.dp),
                )
                Surface(shape = RoundedCornerShape(12.dp), color = GhColors.Surface) {
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showResetConfirm = true }
                                .padding(horizontal = 13.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = stringResource(CoreR.string.set_reset_default),
                                fontSize = 15.sp,
                                color = GhColors.TextSecondary,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    // Select 行 → 单选对话框（F-SET-02 即时写入）
    selectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { selectTarget = null },
            title = { Text(stringResource(target.titleRes)) },
            text = {
                Column {
                    target.options.forEach { option ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.select(target.key, option.value)
                                    selectTarget = null
                                },
                        ) {
                            RadioButton(
                                selected = option.value == target.selected,
                                onClick = {
                                    viewModel.select(target.key, option.value)
                                    selectTarget = null
                                },
                            )
                            Text(stringResource(option.labelRes))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectTarget = null }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    // F-SET-07 恢复默认确认
    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(CoreR.string.set_reset_default)) },
            text = { Text(stringResource(CoreR.string.set_reset_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.resetToDefault()
                    showResetConfirm = false
                }) { Text(stringResource(CoreR.string.common_action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }

    // F-SET-07：语音播报试听面板
    if (showVoiceTest) {
        VoiceTestDialog(onDismiss = { showVoiceTest = false })
    }
}

@Composable
private fun SwitchRow(item: SettingItemUi.Switch, onChecked: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Text(stringResource(item.titleRes), modifier = Modifier.weight(1f))
        Switch(checked = item.checked, onCheckedChange = onChecked)
    }
}

@Composable
private fun SelectRow(item: SettingItemUi.Select, onClick: () -> Unit) {
    val selectedLabel = item.options
        .firstOrNull { it.value == item.selected }
        ?.let { stringResource(it.labelRes) }
        ?: item.selected
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
    ) {
        Text(stringResource(item.titleRes), modifier = Modifier.weight(1f))
        Text(
            text = selectedLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun NumberRow(item: SettingItemUi.Number, onDelta: (Int) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
    ) {
        Text(stringResource(item.titleRes), modifier = Modifier.weight(1f))
        TextButton(onClick = { onDelta(-item.step) }, enabled = item.value > item.min) {
            Text("−")
        }
        Text(
            text = "${item.value} ${stringResource(item.suffixRes)}",
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = { onDelta(item.step) }, enabled = item.value < item.max) {
            Text("+")
        }
    }
}

/** P-14 数据组行动行（点击行 + 右箭头，原型 .btn 行式入口）。 */
@Composable
private fun SettingsActionRow(label: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Text(text = label, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = GhColors.TextTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * F-SET-07：动作行（点击即执行，不落盘）。
 *
 * 与 [SettingsActionRow] 的区别：后者是**分组外**的独立按钮行（数据组），
 * 本行在设置项分组**内**，与其他设置项同列。
 */
@Composable
private fun ActionRow(item: SettingItemUi.Action, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
    ) {
        Text(stringResource(item.titleRes), modifier = Modifier.weight(1f))
        Icon(
            Icons.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = GhColors.TextTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}
