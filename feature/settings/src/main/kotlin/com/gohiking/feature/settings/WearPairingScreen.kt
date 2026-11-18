package com.gohiking.feature.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gohiking.core.designsystem.component.wear.WearDeviceIcon
import com.gohiking.core.designsystem.component.wear.wearReasonFixText
import com.gohiking.core.designsystem.component.wear.wearReasonText
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.bt.DeviceLinkGroup
import com.gohiking.core.wearable.driver.bt.DeviceLinkVerdict
import com.gohiking.core.wearable.driver.bt.VendorUnbindGuides

/**
 * P-24 添加设备 / **连接**流程（WEARABLE §9.3）。
 *
 * 四个子态：权限 → 列举 → **连接** → 失败；**失败必须给出可读原因**（按 `DeviceReason` 映射短句 + 行动句）。
 *
 * ⚠ 权限**按需申请**：进本页才要（清单里已声明；不在首启索取，PRD §10）。
 *
 * ⚠ **术语**：界面上一律说「**连接**」不说「配对」——
 * 系统蓝牙层面早已配对并连通，本页做的是**应用层会话**（2026-11-18 所有者裁定）。
 *
 * ⚠ **首次连接的前置条件**（PRD §6.11.5 / F-WEAR-31 / F-WEAR-32）：
 * 设备若已被厂商官方 App 绑定，本 App 的首配请求会被**手表静默丢弃** ⇒
 * - 页顶挂一条**「首次连接须知」**（默认收起，讲清楚为什么要解绑、怎么解绑、数据互不影响）；
 * - 首次连接**没连上**时，失败面板里多一张**解绑指引卡**（去官方 App 解绑 + 重试）。
 */
@Composable
fun WearPairingScreen(
    viewModel: WearPairingViewModel,
    onConnected: (HealthDevice) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val deviceLinks by viewModel.deviceLinks.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // 「首次连接须知」默认**收起**（不打扰）；点标题才展开。
    var noticeExpanded by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.all { it }) viewModel.scan() else viewModel.backToPermission()
    }

    LaunchedEffect(phase) {
        if (phase == WearPairingViewModel.Phase.Done) {
            viewModel.connectedDevice.value?.let { onConnected(it) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState()),
    ) {
        WearTopBar(
            title = stringResource(CoreR.string.wear_device_pair_title),
            onBack = onBack,
        )
        // ⚠ 失败态**不挂须知条** —— 那里已经有解绑指引卡（内容重叠）。
        if (phase !is WearPairingViewModel.Phase.Failed &&
            phase !is WearPairingViewModel.Phase.Done
        ) {
            WearFirstConnectNotice(
                expanded = noticeExpanded,
                onToggle = { noticeExpanded = !noticeExpanded },
            )
        }
        when (val p = phase) {
            is WearPairingViewModel.Phase.Permission -> PermissionState(
                onAllow = {
                    if (hasBlePermission(context)) {
                        viewModel.scan()
                    } else {
                        permissionLauncher.launch(requiredBlePermissions())
                    }
                },
            )
            is WearPairingViewModel.Phase.Listing -> ListingState()
            is WearPairingViewModel.Phase.Found -> FoundState(
                devices = p.devices,
                deviceLinks = deviceLinks,
                onPick = { viewModel.connect(it) },
            )
            is WearPairingViewModel.Phase.Connecting -> ConnectingState(p.device)
            is WearPairingViewModel.Phase.Failed -> FailedState(
                reason = p.reason,
                device = p.device,
                failedAtMs = p.failedAtMs,
                onRetry = { p.device?.let { viewModel.retryConnect(it) } },
                onBackToList = { viewModel.retry() },
            )
            is WearPairingViewModel.Phase.Empty -> EmptyState(
                reason = p.reason,
                onRetry = { viewModel.retry() },
                onBack = onBack,
            )
            is WearPairingViewModel.Phase.Done -> Box(Modifier.fillMaxSize())
        }
    }
}

/** A 权限态。 */
@Composable
private fun PermissionState(onAllow: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Filled.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_permission_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_permission_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_permission_location_hint),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onAllow,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(CoreR.string.wear_pair_permission_allow))
        }
    }
}

/** B 列举系统蓝牙设备中。 */
@Composable
private fun ListingState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(32.dp),
            strokeWidth = 3.dp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_scanning_title),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_scanning_hint),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 扫到了设备：**三个组** —— 已连接 / 未确认 平铺在上方，离线的收进折叠分组（默认收起）。
 *
 * | 组 | 依据 | 形态 |
 * |---|---|---|
 * | 1「已连接的设备」 | **有实时证据**说连上了（ACL 连接广播 / GATT 已连接） | 平铺 |
 * | 2「连接状态未确认」 | **没有任何实时证据**（公开 API 查不到） | 平铺 + 每行标「未确认」+ 组下一行说明 |
 * | 3「离线设备（N）」 | **有实时证据**说断开了（ACL 断开广播） | 折叠、**默认收起** |
 *
 * ⚠ **组 2 里不许出现「离线 / 已断开 / 未连接」这类断言性字眼** ——
 * 经典蓝牙（华为手表的 RFCOMM）**没有公开的 profile 常量** ⇒
 * 它的链路状态**公开 API 查不到**；冷启动错过 ACL 广播时同样查不到。
 * 说它「离线」是**假陈述**（真机：系统蓝牙设置里明明是「已连接」）⇒
 * 这一组只标「未确认」，并说明**以系统蓝牙设置为准**。
 */
@Composable
private fun FoundState(
    devices: List<HealthDevice>,
    deviceLinks: Map<String, DeviceLinkVerdict>,
    onPick: (HealthDevice) -> Unit,
) {
    // ⚠ 归类表里没有这台设备 ⇒ 按「没有实时证据」处理（**绝不**默认判成「离线」）。
    fun groupOf(device: HealthDevice): DeviceLinkGroup =
        deviceLinks[device.deviceId]?.group ?: DeviceLinkGroup.UNCONFIRMED

    val connected = devices.filter { groupOf(it) == DeviceLinkGroup.CONNECTED }
    val unconfirmed = devices.filter { groupOf(it) == DeviceLinkGroup.UNCONFIRMED }
    val offline = devices.filter { groupOf(it) == DeviceLinkGroup.OFFLINE }
    // ⚠ **默认收起**（离线设备不该在第一屏抢注意力）；用户点标题才展开。
    var offlineExpanded by rememberSaveable { mutableStateOf(false) }
    // 设备列表换了（新的一次列举）⇒ 收起回到默认态。
    LaunchedEffect(devices) { offlineExpanded = false }

    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(CoreR.string.wear_pair_found_count, devices.size),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
        )

        if (connected.isNotEmpty()) {
            WearGroupHeader(text = stringResource(CoreR.string.wear_device_connected_group))
            WearDeviceRows(devices = connected, onPick = onPick)
        }

        if (unconfirmed.isNotEmpty()) {
            if (connected.isNotEmpty()) Spacer(Modifier.height(10.dp))
            WearGroupHeader(text = stringResource(CoreR.string.wear_device_unconfirmed_group))
            // ⚠ 组 2 的说明行：**始终可见**（这一组是平铺的，不能藏起来）。
            Text(
                text = stringResource(CoreR.string.wear_device_unconfirmed_hint),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
            )
            WearDeviceRows(
                devices = unconfirmed,
                onPick = onPick,
                badgeText = stringResource(CoreR.string.wear_device_unconfirmed_badge),
                // 弱证据只做**辅助提示**（不参与分组）：本 App 此前连过这台设备。
                prevLinkedDeviceId = deviceLinks.entries
                    .firstOrNull { it.value.appConnectedBefore }
                    ?.key,
            )
        }

        if (offline.isNotEmpty()) {
            if (connected.isNotEmpty() || unconfirmed.isNotEmpty()) Spacer(Modifier.height(10.dp))
            WearGroupHeader(
                text = stringResource(CoreR.string.wear_device_offline_group, offline.size),
                expanded = offlineExpanded,
                onToggle = { offlineExpanded = !offlineExpanded },
            )
            if (offlineExpanded) {
                Text(
                    text = stringResource(CoreR.string.wear_device_offline_hint),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
                )
                WearDeviceRows(devices = offline, onPick = onPick)
            }
        }
    }
}

/**
 * 设备行组（一张卡里的若干行）。
 *
 * @param badgeText 行内徽标文字（**null = 不带徽标**；组 2 用它标「未确认」）。
 * @param prevLinkedDeviceId 「本 App 此前连过」的那台设备 id（**弱证据的辅助提示**，
 *   **不参与分组**）；该行下面多一行小字说明。
 */
@Composable
private fun WearDeviceRows(
    devices: List<HealthDevice>,
    onPick: (HealthDevice) -> Unit,
    badgeText: String? = null,
    prevLinkedDeviceId: String? = null,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            devices.forEachIndexed { index, device ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = WearDeviceIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = device.modelName,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (badgeText != null) {
                                Spacer(Modifier.width(8.dp))
                                WearStatusBadge(text = badgeText)
                            }
                        }
                        // ⚠ **未认领 ⇒ 不显示 vendorId**（D-92：`vendorId` 是认领的**结果**）。
                        //   认领之前显示**设备类型**（BLE / 双模 / 经典蓝牙 / 未知）——
                        //   ⚠ **语言中立的技术代号**（不为此新增文案键）。
                        device.vendorId?.let { vendorId ->
                            Text(
                                text = vendorId,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } ?: Text(
                            text = device.bondKindLabel(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // ⚠ 弱证据（历史事实）的**辅助提示** —— 只说「本 App 此前连过」，
                        //   **不说**「所以它现在连着」。
                        if (prevLinkedDeviceId != null && device.deviceId == prevLinkedDeviceId) {
                            Text(
                                text = stringResource(CoreR.string.wear_device_unconfirmed_prev_linked),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    TextButton(
                        onClick = { onPick(device) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(CoreR.string.wear_pair_btn))
                    }
                }
            }
        }
    }
}

/**
 * 行内状态小徽标（组 2 的「未确认」标注）。
 *
 * ⚠ **中性色**（secondaryContainer）—— 「未确认」既不是好也不是坏，
 * 不能用 errorContainer（那在设计系统里代表「坏」，见 `WearStatusPill`）。
 */
@Composable
private fun WearStatusBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * 分组标题。
 *
 * @param expanded 折叠组是否展开；**null = 不可折叠的普通标题**（已连接组）。
 * @param onToggle 折叠组的切换回调（可折叠时才非空）。
 */
@Composable
private fun WearGroupHeader(
    text: String,
    expanded: Boolean? = null,
    onToggle: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
            .padding(start = 2.dp, end = 2.dp, top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (onToggle != null) {
            IconButton(onClick = onToggle) {
                Icon(
                    imageVector = if (expanded == true) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded == true) {
                            CoreR.string.wear_device_offline_collapse
                        } else {
                            CoreR.string.wear_device_offline_expand
                        },
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** C 连接中。 */
@Composable
private fun ConnectingState(device: HealthDevice) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(32.dp),
            strokeWidth = 3.dp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_pairing),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = device.modelName,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_pairing_hint),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * D 连接失败：原因短句 + 行动句 + **解绑指引卡** + 回列表。
 *
 * ⚠ **为什么失败面板里要有一张解绑卡**（PRD §6.11.5 / F-WEAR-31）：
 * 手表被厂商官方 App 占用时，本 App 的首配请求会被**静默丢弃**（一个字节都不回）⇒
 * 用户只看到「连接失败」，完全无从判断原因。
 * ⇒ 这里**必须**给出可操作的下一步（去官方 App 解绑 → 回来重试），
 * 而不是让用户对着「连接失败」发呆。
 *
 * ⚠ **不断言原因**：我们**无法区分**「被官方 App 占用」与「设备没响应 / 没开机」
 * （两种都是「一个字节都不回」）⇒ 卡片标题只说「先做一步」，不说「一定是官方 App 占用了」。
 */
@Composable
private fun FailedState(
    reason: DeviceReason,
    device: HealthDevice?,
    failedAtMs: Long,
    onRetry: () -> Unit,
    onBackToList: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_failed_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = wearReasonText(reason),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = wearReasonFixText(reason),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // ⚠ **全局阻塞**（没权限 / 蓝牙关着 / 没配对）不给解绑卡 —— 那不是设备侧的问题。
        if (shouldShowUnbindGuide(reason)) {
            Spacer(Modifier.height(20.dp))
            WearUnbindGuideCard(
                deviceName = device?.modelName.orEmpty(),
                guide = VendorUnbindGuides.guideFor(device?.vendorId, device?.modelName),
                onRetry = onRetry,
            )
        }

        Spacer(Modifier.height(18.dp))
        OutlinedButton(
            onClick = onBackToList,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(CoreR.string.wear_pair_back_to_list))
        }
    }
}

/** 扫不到设备。 */
@Composable
private fun EmptyState(
    reason: DeviceReason?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier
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
            text = stringResource(CoreR.string.wear_pair_empty_title),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(CoreR.string.wear_pair_empty_desc),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (reason != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = wearReasonFixText(reason),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(CoreR.string.common_action_cancel))
            }
            Button(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(CoreR.string.wear_pair_again))
            }
        }
    }
}

/**
 * 设备类型的副标题（**语言中立的技术代号**）。
 *
 * ⚠ **不新增文案键** —— 本批次 `checkStringKeys` 有硬门禁（键数必须 695）⇒
 * 这里用**技术代号**（BLE / 双模 / 经典蓝牙）而不是中文文案。
 * 将来要做成正式文案时再加 `wear_device_kind_*` 键。
 */
private fun HealthDevice.bondKindLabel(): String = when (bondKind) {
    com.gohiking.core.wearable.domain.BondedDeviceKind.LE_ONLY -> "BLE"
    com.gohiking.core.wearable.domain.BondedDeviceKind.DUAL -> "BLE + BR/EDR"
    com.gohiking.core.wearable.domain.BondedDeviceKind.CLASSIC_ONLY -> "BR/EDR"
    com.gohiking.core.wearable.domain.BondedDeviceKind.UNKNOWN, null -> "?"
}

/**
 * 需要申请的蓝牙权限。
 *
 * ⚠ **不再扫描 BLE**（D-92：发现 = 只读系统 bond 列表）⇒ **不需要 `BLUETOOTH_SCAN`**。
 * - Android 12+（API 31+）：只要 `BLUETOOTH_CONNECT`（读 bond 列表 + 建 GATT 连接都要它）；
 * - Android ≤ 11：`BLUETOOTH` 是**普通权限**（安装即授予，运行时不用申请）⇒ **不需要任何权限**。
 */
private fun requiredBlePermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
} else {
    emptyArray()
}

/** 蓝牙权限是否已经给了（用框架自带的 checkSelfPermission，免去 androidx.core 依赖）。 */
private fun hasBlePermission(context: Context): Boolean = requiredBlePermissions().all {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}
