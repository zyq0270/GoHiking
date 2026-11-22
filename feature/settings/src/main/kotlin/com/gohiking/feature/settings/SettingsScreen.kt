package com.gohiking.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gohiking.core.common.diag.GhDiagnostics
import com.gohiking.core.resources.R as CoreR

/** 数据组操作入口（M3-D2：SAF 导出/备份/导入由 app 壳层实现，设置页只放按钮） */
data class IoActions(
    val onExportAll: () -> Unit,
    val onBackup: () -> Unit,
    val onImport: () -> Unit,
)

/**
 * 设置页（P-14，DEV §5.2）：按类别分块，**每块一个带描边的卡片**（v0.7.1）。
 *
 * 分块顺序：通用 / 提醒 / 记录 / 单位 / 地图 / 数据（含导出·备份·导入）/ 盲步 / 诊断 / 其他。
 * 分组数据来自 [SettingsUiState.groups]，壳层注入的行（导出/备份/导入、换机备份提示）由
 * [IoActions] 与 [onBackupNow] 提供，**并入「数据」块**而不是另起一个同名标题块
 * （此前「数据」标题在同一页出现两次，用户无法分清两块的关系）。
 *
 * 选择项用对话框单选（避免下拉菜单在 TV/手机上的焦点问题）；数字项用 ± 步进（v1 简化，DEV §5.2）。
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

    // F-SET-08：进入设置页必须停在**顶部**（v0.7.1 修复「打开就滑到底端」）。
    // 两个时机各钉一次，覆盖两条可能让首帧落在末尾的路径：
    //   1) LazyListState 带 Saver，复用同一组合槽位时会带回上一份滚动位置 → 组合首帧钉顶；
    //   2) groups 首帧为空（DataStore 未回）、随后整批到达，列表锚点在数据变更时漂移 → 数据就绪后再钉。
    // 只在「空 → 非空」这一次尺寸变化时触发，不会干扰用户后续滚动。
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) { listState.scrollToItem(0) }
    LaunchedEffect(state.groups.size) {
        if (state.groups.isNotEmpty()) listState.scrollToItem(0)
    }

    // ---- 健康设备子页（WEARABLE §9.2~§9.4）----
    // feature 内部导航：`app/` 是别人的写域 ⇒ 这条链在 feature:settings 里自洽（局部 when + BackHandler）。
    val wearFeature = rememberWearFeature()
    var page by rememberSaveable { mutableStateOf(SettingsPage.ROOT) }
    val wearDevicesViewModel: WearDevicesViewModel? = wearFeature?.let { f ->
        viewModel(
            key = "wear_devices",
            factory = viewModelFactory {
                initializer { WearDevicesViewModel(f.health, f.settings, f.deviceDetail, f.driverRegistry) }
            },
        )
    }
    val wearPairingViewModel: WearPairingViewModel? = wearFeature?.let { f ->
        viewModel(
            key = "wear_pairing",
            factory = viewModelFactory {
                initializer { WearPairingViewModel(f.health, f.settings, f.linkTracker) }
            },
        )
    }
    // 数据仲裁（F-WEAR-39）：独立的设置状态 ⇒ 独立的 ViewModel（与设备页不共用）
    val wearArbitrationViewModel: WearArbitrationViewModel? = wearFeature?.let { f ->
        viewModel(
            key = "wear_arbitration",
            factory = viewModelFactory {
                initializer { WearArbitrationViewModel(f.health, f.settings) }
            },
        )
    }
    BackHandler(enabled = page != SettingsPage.ROOT) { page = page.parent() }
    if (page != SettingsPage.ROOT) {
        WearSettingsSubPage(
            page = page,
            devicesViewModel = wearDevicesViewModel,
            pairingViewModel = wearPairingViewModel,
            arbitrationViewModel = wearArbitrationViewModel,
            onBack = { page = page.parent() },
            onOpenDevice = { page = SettingsPage.DETAIL },
            onAddDevice = {
                // ⚠ 重新进入「添加设备」⇒ 复位流程（否则上次连接成功的 Done 态会立刻把用户弹回列表，
                //   **根本看不到设备列表**）。见 WearPairingViewModel.reset()。
                wearPairingViewModel?.reset()
                page = SettingsPage.CONNECTING
            },
            onConnected = { device ->
                wearDevicesViewModel?.rememberDevice(device)
                page = SettingsPage.DEVICES
            },
            onTurnOnCollect = { page = SettingsPage.ROOT },
            onOpenArbitration = { page = SettingsPage.ARBITRATION },
            modifier = modifier,
        )
        return
    }

    // N-11：targetSdk 35 强制 edge-to-edge；Tab 模式下无返回按钮（P-14 原型 appbar）
    // ⚠ 根容器必须**显式铺主题底色**：不铺就会透出 Android 窗口底色
    // （窗口主题只在系统夜间模式下变深，App「手动强制深色」时窗口底色仍是浅色）→ 深色下整页发白。
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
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
            state = listState,
            // weight(1f)：显式吃满标题以下的剩余高度，避免 Column 内非 weight 子项的高度歧义。
            modifier = Modifier.weight(1f).padding(top = 8.dp),
            contentPadding = PaddingValues(bottom = 16.dp + extraBottomPadding),
        ) {
            state.groups.forEach { group ->
                item(key = "group_${group.key}") {
                    SettingsGroupCard(titleRes = group.titleRes) {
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
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(start = 13.dp, end = 13.dp, bottom = 10.dp),
                                        )
                                    }
                                }
                                is SettingItemUi.Select -> SelectRow(item) { selectTarget = item }
                                // ⚠⚠ **审查修复：SPC-7-02** —— 文本输入行（华为账号 ID）
                                is SettingItemUi.Text -> TextRow(item) { value ->
                                    viewModel.textChanged(item.key, value)
                                }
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
                                // 健康设备（WEARABLE §9.2）：入口行 ⇒ 跳本模块内的健康设备页
                                is SettingItemUi.Navigate -> NavigateRow(item) {
                                    if (item.key == "wear_devices") page = SettingsPage.DEVICES
                                }
                                // 纯说明块（隐私组的「设备标识」）
                                is SettingItemUi.Info -> InfoRow(item)
                            }
                            if (i < group.items.size - 1) GroupDivider()
                        }

                        // 「数据」块尾部：壳层注入的导出/备份/导入 + 换机备份提示。
                        // 与上面的坐标系/GPX/冲突策略同属「数据」，放同一张卡内，标题只出现一次。
                        if (group.key == SettingGroupUi.KEY_DATA) {
                            ioActions?.let { actions ->
                                GroupDivider()
                                SettingsActionRow(stringResource(CoreR.string.io_export_all), actions.onExportAll)
                                GroupDivider()
                                SettingsActionRow(stringResource(CoreR.string.io_backup), actions.onBackup)
                                GroupDivider()
                                SettingsActionRow(stringResource(CoreR.string.io_import), actions.onImport)
                            }
                            // v0.7.0 换机备份引导（数据保全）：纯提示 + 立即备份按钮，
                            // 不改 allowBackup=false 的产品定位。
                            GroupDivider()
                            BackupGuideRow(onBackupNow)
                        }
                    }
                }
            }

            // v0.7.0 诊断日志分组：显示当前日志体积（0 显示 set_diag_empty）；点击导出、长按清除并刷新。
            // 导出成功提示 set_diag_exported 由 app 层在 onExportDiagnostics 回调里显示（本回调无返回值）。
            item(key = "diag_group") {
                SettingsGroupCard(titleRes = CoreR.string.set_diag_group) {
                    DiagRow(
                        diagBytes = diagBytes,
                        onClick = onExportDiagnostics,
                        onLongClick = {
                            GhDiagnostics.clear(context)
                            diagBytes = GhDiagnostics.totalBytes(context)
                        },
                    )
                }
            }

            // 「关于」入口已迁到「我的」页（P-21，2026-11-11 真机反馈）——本组只留「恢复默认」。
            item(key = "about_reset") {
                SettingsGroupCard(titleRes = CoreR.string.set_group_other) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showResetConfirm = true }
                            .padding(horizontal = 13.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = stringResource(CoreR.string.set_reset_default),
                            fontSize = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    // Select 行 → 单选对话框（F-SET-02 即时写入）
    selectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { selectTarget = null },
            // 显式给容器色：M3 默认取 surfaceContainerHigh，此处写死为「跟随主题」的同一角色，
            // 避免将来 M3 改默认值时弹层底色与页面底色脱节。
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
            // 同上：容器色跟随主题（深色下为深色弹层）
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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

/**
 * 设置分块卡片（④）：组标题 + 白卡外框。
 *
 * 外框 = [BorderStroke] 1dp + `outlineVariant`；此前卡片只有 `color` 没有描边，
 * 浅色底上卡片边界几乎不可见，分组看起来是「一堆行」而不是「几块设置」。
 * 颜色一律取 `MaterialTheme.colorScheme`，深色模式下不再出现白卡 + 深色字的错配。
 */
@Composable
private fun SettingsGroupCard(
    titleRes: Int,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.padding(top = 18.dp)) {
        Text(
            text = stringResource(titleRes),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
        )
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
}

@Composable
private fun SwitchRow(item: SettingItemUi.Switch, onChecked: (Boolean) -> Unit) {
    // 从属开关（requires）：主开关关着 ⇒ 置灰不可点 + 提示（WEARABLE §9.6）
    val locked = item.requires != null && !item.requiresChecked
    // ⚠ `enabled = false` ⇒ **恒定**置灰（功能还没实现，如常态采集要前台服务）
    val disabled = !item.enabled
    val greyed = locked || disabled
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 6.dp),
        ) {
            Text(
                text = stringResource(item.titleRes),
                fontSize = 15.sp,
                color = if (greyed) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = item.checked,
                onCheckedChange = onChecked,
                enabled = !greyed,
            )
        }
        // 说明行：置灰时给"先开主开关"的提示；否则按开关状态切「说明 / 已关闭」
        val descRes = when {
            locked -> item.lockedHintRes
            !item.checked && item.descOffRes != null -> item.descOffRes
            else -> item.descRes
        }
        if (descRes != null) {
            Text(
                text = stringResource(descRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 13.dp, end = 13.dp, bottom = 10.dp),
            )
        }
    }
}

/**
 * 入口行（跳到本模块内的另一个子页，如「健康设备」）。
 *
 * 整行可点；右侧只放箭头（与 `SettingsActionRow` 同款）。
 */
@Composable
private fun NavigateRow(item: SettingItemUi.Navigate, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(item.titleRes),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (item.descRes != null) {
                Text(
                    text = stringResource(item.descRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 纯说明块（标题 + 说明，没有控件）。 */
@Composable
private fun InfoRow(item: SettingItemUi.Info) {
    Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(item.titleRes),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(item.descRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/**
 * **文本输入行**（审查修复：**SPC-7-02** —— 华为账号 ID 的录入）。
 *
 * ⚠ **每次改键都即时回写**（⚠ 失焦才写 ⇒ 用户改完直接退出页面就**丢了**）。
 * ⚠ **校验在写入前做**（ViewModel 侧 ⇒ ⇒ **非法值不写进库**）；
 *   ⚠ 错误提示由 ViewModel 侧回填（`errorRes`）⇒ ⇒ 界面只负责显示。
 */
@Composable
private fun TextRow(item: SettingItemUi.Text, onValueChange: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp)) {
        Text(
            text = stringResource(item.titleRes),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        OutlinedTextField(
            value = item.value,
            onValueChange = onValueChange,
            singleLine = true,
            isError = item.errorRes != null,
            supportingText = item.errorRes?.let { errorRes ->
                { Text(stringResource(errorRes), color = MaterialTheme.colorScheme.error) }
            },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        )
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
            .padding(horizontal = 13.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(item.titleRes),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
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
            // 右侧留给 ± 按钮，故只留 4dp 边距；否则 360dp 宽屏上标题会被挤成两行。
            .padding(start = 13.dp, top = 2.dp, end = 4.dp, bottom = 2.dp),
    ) {
        Text(
            text = stringResource(item.titleRes),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onDelta(-item.step) }, enabled = item.value > item.min) {
            Text("−")
        }
        Text(
            text = "${item.value} ${stringResource(item.suffixRes)}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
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
        Text(
            text = label,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * F-SET-07：动作行（点击即执行，不落盘）。
 *
 * 与 [SettingsActionRow] 的区别：后者是壳层注入的固定三条（导出全部/备份/导入），
 * 本行由 [SettingItemUi.Action] 驱动，在设置项分组内与其它设置项同列。
 */
@Composable
private fun ActionRow(item: SettingItemUi.Action, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 14.dp),
    ) {
        Text(
            text = stringResource(item.titleRes),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 换机备份提示行：说明 + 「立即备份」（v0.7.0，随「数据」块一起呈现）。 */
@Composable
private fun BackupGuideRow(onBackupNow: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 13.dp, top = 4.dp, end = 6.dp, bottom = 4.dp),
    ) {
        Text(
            text = stringResource(CoreR.string.set_data_backup_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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

/** 诊断日志行：点击导出、长按清除（v0.7.0 F-SET-08 诊断分组）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiagRow(
    diagBytes: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(CoreR.string.set_diag_title),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(CoreR.string.set_diag_export),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = if (diagBytes <= 0L) {
                stringResource(CoreR.string.set_diag_empty)
            } else {
                SettingsFormat.diagSizeText(diagBytes)
            },
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
