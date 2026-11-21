package com.gohiking.feature.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SignalCellularAlt1Bar
import androidx.compose.material.icons.filled.SignalCellularAlt2Bar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.designsystem.component.wear.WearDeviceIcon
import com.gohiking.core.designsystem.component.wear.WearStatusLine
import com.gohiking.core.designsystem.component.wear.reasonTextRes
import com.gohiking.core.designsystem.component.wear.wearReasonFixText
import com.gohiking.core.designsystem.component.wear.wearReasonText
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason

/**
 * P-22 健康设备（设备管理列表，WEARABLE §9.2）。
 *
 * - **未绑定设备 ⇒ 空状态**（说明 + 「添加设备」），不画空白页；
 * - 采集开关关闭 ⇒ 顶部提示条「健康数据采集已关闭」+「去开启」；
 * - 状态行与记录页**同一句同一图标**（复用 `WearStatusLine`）。
 * - ⭐ **第二条发现来源**（PRD `F-WEAR-66` / DEV-DESIGN `D-142`）：
 *   「**扫描附近设备**」按钮在「**已配对设备列表的下方**」⇒ 扫到的结果**单独一区**呈现
 *   （⚠ **不混入已配对列表**、⚠ **不显示广播名 / MAC 尾号**）。
 */
@Composable
fun WearDeviceListScreen(
    viewModel: WearDevicesViewModel,
    onOpenDevice: (String) -> Unit,
    onAddDevice: () -> Unit,
    onTurnOnCollect: () -> Unit,
    onOpenArbitration: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val bound by viewModel.boundDevice.collectAsStateWithLifecycle()
    val settings by viewModel.settingsState.collectAsStateWithLifecycle()
    val scanState by viewModel.scanState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // ⚠⚠ 权限**按需索取**：只有用户点了「扫描附近设备」才申请
    //   （⚠ **不进首启引导页**、⚠ **不自动扫**、⚠ **不在进入页面时扫**、⚠ **不在列表渲染时扫**）。
    val scanPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) {
            viewModel.startScan()
        } else {
            // ⚠ 拒绝 ⇒ **降级不阻断**（已配对设备照常用）⇒ 按钮置灰 + 说明为什么
            viewModel.onScanPermissionDenied()
        }
    }

    // ⚠ 扫描里连上了 ⇒ 回设备详情页（与「添加设备」连上后**同一条路**）
    LaunchedEffect(Unit) {
        viewModel.scannedConnected.collect { device -> onOpenDevice(device.deviceId) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        WearTopBar(
            title = stringResource(CoreR.string.wear_device_page_title),
            onBack = onBack,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
        ) {
            if (!settings.wearCollectEnabled) {
                WearNoticeBar(onTurnOnCollect = onTurnOnCollect)
            }
            if (bound == null) {
                WearDeviceEmptyState(onAddDevice = onAddDevice)
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    WearDeviceListRow(
                        name = bound?.displayName.orEmpty(),
                        state = connection.state,
                        reason = connection.reason,
                        onClick = { bound?.let { onOpenDevice(it.deviceId) } },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onAddDevice,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .heightIn(min = 48.dp),
                ) {
                    Text(stringResource(CoreR.string.wear_device_add))
                }
            }
            // ---- ⭐ 「扫描附近设备」（第二条发现来源；按钮在**已配对设备列表的下方**） ----
            // ⚠ 这一块**始终显示**（哪怕一台设备都没绑）⇒ 这类戒指**根本没法被系统蓝牙配对**
            //   ⇒ ⇒ 用户只能靠这条路发现它。
            WearScanBlock(
                state = scanState,
                connection = connection,
                onScan = {
                    if (hasScanPermission(context)) {
                        viewModel.startScan()
                    } else {
                        scanPermissionLauncher.launch(requiredScanPermissions())
                    }
                },
                onPick = { device, modelName -> viewModel.connectScanned(device, modelName) },
            )
            // ---- 数据仲裁入口（PRD F-WEAR-39：设置 → 健康设备 → 数据仲裁） ----
            // ⚠ **没连设备也照样能进**：这一页管的是「多个来源冲突时听谁的」，
            //   手机自己的气压计 / 计步器 / GPS 也是候选源 ⇒ 与有没有设备无关。
            Spacer(Modifier.height(20.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                WearArbitrationEntryRow(onClick = onOpenArbitration)
            }
        }
    }
}

/**
 * **「扫描附近设备」区块**（按钮 + 状态 + 结果分区）。
 *
 * ## 视觉与交互的取法（沿用本仓既有语言）
 *
 * - 按钮用**描边**（[OutlinedButton]）⇒ 与上面的「添加设备」（实心主按钮）**分主次**
 *   （⇒ 「添加设备」= 系统已配对那条路；「扫描附近设备」= 旁边那条路）；
 * - 结果**单独一区**（⚠ **不混入已配对列表**）⇒ 标题行写「附近设备」+「附近 N 台」；
 * - 每行**只有两行字**：**固定型号名** + **信号强度档位**
 *   （⚠ **绝不显示广播名**、⚠ **绝不显示 MAC**（含尾号））。
 *
 * @param state 扫描状态。
 * @param connection 当前连接状态（⚠ 扫描与连接**互斥** ⇒ 连接中按钮置灰；
 *   ⚠ 连接失败的原因也在这一区说清楚 —— 扫到的设备**还没绑定** ⇒ 没有别的行能显示它）。
 * @param onScan 用户点了「扫描附近设备」（⚠ 界面在这里**才**去要权限）。
 * @param onPick 用户点了某一行（⚠ **带上型号名** ⇒ 厂商细节不泄进编排层）。
 * @param modifier 修饰符。
 */
@Composable
internal fun WearScanBlock(
    state: WearScanState,
    connection: HealthConnection,
    onScan: () -> Unit,
    onPick: (ScannedNearbyDevice, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scanning = state is WearScanState.Scanning
    val enabled = scanActionEnabled(state, connection.state)

    OutlinedButton(
        onClick = onScan,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .heightIn(min = 48.dp),
    ) {
        if (scanning) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = stringResource(
                if (scanning) CoreR.string.wear_scan_running else CoreR.string.wear_scan_button,
            ),
        )
    }

    Spacer(Modifier.height(8.dp))

    when (val current = state) {
        // ⚠ **空闲** ⇒ 什么都不显示（按钮本身就是全部提示）
        WearScanState.Idle -> Unit

        WearScanState.Scanning -> Unit

        // ⚠ 权限被拒 ⇒ **降级不阻断**（已配对设备照常用）⇒ 只说清楚为什么扫不了
        WearScanState.PermissionMissing -> WearScanMessageCard(
            title = stringResource(CoreR.string.wear_scan_permission_missing),
            body = stringResource(CoreR.string.wear_scan_permission_rationale),
            emphasized = true,
        )

        WearScanState.Empty -> WearScanMessageCard(
            title = stringResource(CoreR.string.wear_scan_empty),
        )

        is WearScanState.Failed -> WearScanMessageCard(
            title = stringResource(
                CoreR.string.wear_scan_failed,
                stringResource(current.reason.reasonTextRes()),
            ),
            isError = true,
        )

        is WearScanState.Results -> WearScanResults(
            devices = current.devices,
            onPick = onPick,
        )
    }

    // ⚠⚠ **连接失败的原因**（从扫到的那台发起连接失败时）：
    //   扫到的设备**还没绑定** ⇒ 「已配对设备」那一行**没有东西可显示这个原因**
    //   ⇒ ⇒ 在这一区说清楚（短句 + 行动句，与配对失败面板同一套 `wear_reason_*` 文案）。
    if (connection.state == DeviceConnectionState.UNAVAILABLE && connection.reason != null) {
        Spacer(Modifier.height(8.dp))
        WearScanMessageCard(
            title = wearReasonText(connection.reason),
            body = wearReasonFixText(connection.reason),
            isError = true,
        )
    }
}

/**
 * **扫描结果的分区**（标题「附近设备」+「附近 N 台」+ 若干行）。
 *
 * ⚠ **不混入已配对列表**（PRD `F-WEAR-66` ②）⇒ 单独一张卡。
 *
 * @param devices 扫到的设备（⚠ 按信号强度降序；⚠ **不自动选中任何一台**）。
 * @param onPick 用户点了某一行。
 * @param modifier 修饰符。
 */
@Composable
private fun WearScanResults(
    devices: List<ScannedNearbyDevice>,
    onPick: (ScannedNearbyDevice, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(horizontal = 12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 2.dp, top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(CoreR.string.wear_scan_section_title),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(CoreR.string.wear_scan_count, devices.size),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                devices.forEachIndexed { index, device ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    WearScanResultRow(device = device, onPick = onPick)
                }
            }
        }
    }
}

/**
 * **扫到的一台设备**（一行）。
 *
 * ⚠⚠ **只显示两样东西**：**固定型号名** + **信号强度档位**。
 * ⚠⚠ **绝不显示广播名**（每次扫描都可能变 ⇒ 显示它等于骗用户）。
 * ⚠⚠ **绝不显示 MAC**（含尾号）⇒ 地址只在本机用来发起连接。
 *
 * @param device 扫到的那台。
 * @param onPick 用户点了这一行（⚠ 回调**带上型号名**）。
 * @param modifier 修饰符。
 */
@Composable
private fun WearScanResultRow(
    device: ScannedNearbyDevice,
    onPick: (ScannedNearbyDevice, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modelName = stringResource(scannedModelNameRes(device.vendorId))
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable { onPick(device, modelName) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = WearDeviceIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = modelName,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = device.signal.signalIcon(),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(device.signal.signalTextRes()),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * **扫描状态的一句话说明**（空结果 / 失败 / 权限缺失）。
 *
 * @param title 主句（⚠ 空结果与失败只有主句；权限缺失才有正文）。
 * @param body 正文（可空）。
 * @param isError 是不是失败（⇒ 主句用错误色）。
 * @param emphasized 要不要用提示卡那种底色（权限缺失 ⇒ 要显眼）。
 * @param modifier 修饰符。
 */
@Composable
private fun WearScanMessageCard(
    title: String,
    body: String? = null,
    isError: Boolean = false,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (emphasized) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        contentColor = if (emphasized) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = if (isError) FontWeight.Medium else FontWeight.Normal,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (body != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = body,
                    fontSize = 12.sp,
                    color = if (emphasized) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

/** 信号强度档位 → 图标（⚠ 装饰性 ⇒ 读屏不念；信息由旁边的文字承担）。 */
private fun WearSignalTier.signalIcon(): ImageVector = when (this) {
    WearSignalTier.STRONG -> Icons.Filled.SignalCellularAlt
    WearSignalTier.MEDIUM -> Icons.Filled.SignalCellularAlt2Bar
    WearSignalTier.WEAK -> Icons.Filled.SignalCellularAlt1Bar
}

/** 信号强度档位 → 文案资源（⚠ 只给**相对强弱**，不给精确 dBm）。 */
@StringRes
private fun WearSignalTier.signalTextRes(): Int = when (this) {
    WearSignalTier.STRONG -> CoreR.string.wear_scan_signal_strong
    WearSignalTier.MEDIUM -> CoreR.string.wear_scan_signal_medium
    WearSignalTier.WEAK -> CoreR.string.wear_scan_signal_weak
}

/**
 * 扫描 BLE 需要的**运行时权限**。
 *
 * - Android 12+（API 31+）：[Manifest.permission.BLUETOOTH_SCAN]
 *   （清单里已带 `neverForLocation` ⇒ **免定位**）；
 * - Android 11 及以下（API ≤ 30）：**没有** `BLUETOOTH_SCAN` 这个权限
 *   ⇒ 系统改用**定位权限**兜（清单里已有 `ACCESS_FINE_LOCATION`）。
 */
private fun requiredScanPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    arrayOf(Manifest.permission.BLUETOOTH_SCAN)
} else {
    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

/** 扫描权限是不是已经给了（用框架自带的 checkSelfPermission，免去 androidx.core 依赖）。 */
private fun hasScanPermission(context: Context): Boolean = requiredScanPermissions().all {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}

/**
 * 「数据仲裁」入口行（标题 + 一句说明 + 右箭头）。
 *
 * 形态与设置页根页的入口行一致（`NavigateRow`）：整行可点、右侧箭头。
 */
@Composable
internal fun WearArbitrationEntryRow(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(CoreR.string.wear_arb_entry_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(CoreR.string.wear_arb_entry_desc),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 设备列表行（§9.2）：图标 + 名称 + 状态行（与记录页同一句）。 */
@Composable
internal fun WearDeviceListRow(
    name: String,
    state: DeviceConnectionState,
    reason: DeviceReason?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = WearDeviceIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            WearStatusLine(state = state, reason = reason)
        }
    }
}

/** 空状态（还没有连接的设备）。 */
@Composable
internal fun WearDeviceEmptyState(onAddDevice: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = WearDeviceIcon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(CoreR.string.wear_device_list_empty_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(CoreR.string.wear_device_list_empty_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onAddDevice,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(CoreR.string.wear_device_add))
        }
    }
}

/** 采集关闭提示条（§9.2 / §9.6）。 */
@Composable
internal fun WearNoticeBar(onTurnOnCollect: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(CoreR.string.wear_privacy_off_notice),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = onTurnOnCollect,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(CoreR.string.wear_privacy_off_notice_action))
            }
        }
    }
}

/** 子页统一顶栏：返回 + 标题。 */
@Composable
internal fun WearTopBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(CoreR.string.common_action_back),
            )
        }
        Text(
            text = title,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/** 分组标题（设置页分组卡的标题行）。 */
@Composable
internal fun WearSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 2.dp, end = 2.dp, top = 18.dp, bottom = 6.dp),
    )
}

/** 分隔线。 */
@Composable
internal fun WearDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
}
