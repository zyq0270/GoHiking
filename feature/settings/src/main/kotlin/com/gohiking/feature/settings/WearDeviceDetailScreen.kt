package com.gohiking.feature.settings

import androidx.compose.foundation.background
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gohiking.core.designsystem.component.wear.WearCapabilityEmpty
import com.gohiking.core.designsystem.component.wear.WearCapabilityHeader
import com.gohiking.core.designsystem.component.wear.WearCapabilityRow
import com.gohiking.core.designsystem.component.wear.WearDeviceIcon
import com.gohiking.core.designsystem.component.wear.WearStatusLine
import com.gohiking.core.designsystem.component.wear.WearStatusPill
import com.gohiking.core.designsystem.component.wear.unitText
import com.gohiking.core.designsystem.component.wear.wearReasonFixText
import com.gohiking.core.designsystem.component.wear.wearStatusText
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability

/**
 * P-23 设备详情（WEARABLE §9.4）：设备信息 + 能力明细 + 解绑。
 *
 * - **能力明细只列已映射的健康能力**（表盘 / 通知 / 门禁卡永远不列）；
 * - 当前值不可信 ⇒ 「—」（§9.0.4）；
 * - 解绑是破坏性操作 ⇒ 二次确认。
 */
@Composable
fun WearDeviceDetailScreen(
    viewModel: WearDevicesViewModel,
    onBack: () -> Unit,
    onTurnOnCollect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val bound by viewModel.boundDevice.collectAsStateWithLifecycle()
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val settings by viewModel.settingsState.collectAsStateWithLifecycle()
    val known by viewModel.knownDevices.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    // ⚠ **设备详情**（型号 / 固件版本 / 设备标识）—— **厂商中立**（审查修复：STD-7-03 / SPC-7-12）
    //   ⚠ **null = 没读到** ⇒ 界面显示「未读取到」（**绝不**显示一个猜出来的型号）。
    val detail by viewModel.deviceDetail.collectAsStateWithLifecycle()
    // ⚠ 「可用指标」：契约层发布的 ∪ 驱动验证过的 ∪ 这次真收到过样本的
    val capabilities by viewModel.availableCapabilities.collectAsStateWithLifecycle()
    // ⚠ 设备**声称支持**的指标（官方位图 / 厂商档案）⇒ 只用来判断要不要提示点亮屏幕
    val claimed by viewModel.claimedCapabilities.collectAsStateWithLifecycle()
    var showUnbindConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.unbindDone.collect { onBack() }
    }

    // 详情页要显示实时值 ⇒ 没有会话时按需连一次（离屏**不断连**：记录期共享同一连接）
    LaunchedEffect(bound?.deviceId) {
        viewModel.connectIfNeeded()
    }

    val deviceId = bound?.deviceId
    val device = deviceId?.let { known[it] }
    val name = bound?.displayName ?: connection.deviceName.orEmpty()
    // ⚠ 可信号由领域层给（唯一出处），UI 不再自己比较枚举
    val trusted = connection.state.dataTrustworthy
    // 单位在 UI 层由枚举映射（core 不写死 "bpm" / "%"）
    val hrUnit = HealthCapability.HEART_RATE.unitText()
    val spo2Unit = HealthCapability.SPO2.unitText()
    val battUnit = HealthCapability.BATTERY.unitText()
    // ⚠ **型号 / 固件版本 / 设备标识**：优先用**驱动实际报告出来的**真实值；
    //   没有 ⇒ **如实显示「未读取到」**（**绝不**显示一个猜出来的型号）。
    //   ⚠ 型号还有一路兜底 = 系统蓝牙里的**设备自述名**（`HealthDevice.modelName`）——
    //     那也是设备自报的名字，不是我们编的。
    val unread = stringResource(CoreR.string.wear_device_value_unread)
    val modelName = detail.modelName ?: device?.modelName
    val firmwareVersion = detail.firmwareVersion
    val identifier = detail.identifier

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState()),
    ) {
        WearTopBar(
            title = stringResource(CoreR.string.wear_device_detail_title),
            onBack = onBack,
        )
        if (!settings.wearCollectEnabled) {
            WearNoticeBar(onTurnOnCollect = onTurnOnCollect)
        }
        // ---- 头部卡：名称 + 状态胶囊 + 状态行（与记录页同一句） ----
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .background(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(12.dp),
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
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    WearStatusPill(state = connection.state)
                }
                Spacer(Modifier.height(8.dp))
                WearStatusLine(state = connection.state, reason = connection.reason)
                if (connection.state == DeviceConnectionState.UNAVAILABLE) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = wearReasonFixText(connection.reason),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        // ---- 「连上了却一条数据都没有」⇒ 让他去点亮屏幕（PRD F-WEAR-48 真机实证） ----
        // ⚠ 表息屏 ⇒ 业务命令一律不回包（但握手仍然通）⇒ 连接状态是「已连接」，
        //   界面上却全是「—」⇒ 用户会以为 App 坏了 ⇒ **明确告诉用户下一步做什么**。
        if (wakeUpHintNeeded(connection, snapshot, history, capabilities, claimed)) {
            WearWakeUpNotice()
        }
        // ---- 设备信息 ----
        WearSectionTitle(stringResource(CoreR.string.wear_device_info_section))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Column {
                WearInfoRow(
                    label = stringResource(CoreR.string.wear_device_model),
                    value = modelName ?: unread,
                )
                WearDivider()
                WearInfoRow(
                    label = stringResource(CoreR.string.wear_device_firmware),
                    value = firmwareVersion ?: unread,
                )
                WearDivider()
                WearInfoRow(
                    label = stringResource(CoreR.string.wear_device_connection),
                    value = wearStatusText(connection.state, connection.reason),
                )
                WearDivider()
                WearInfoRow(
                    label = stringResource(CoreR.string.wear_device_identifier),
                    value = identifier ?: unread,
                    desc = stringResource(CoreR.string.wear_device_identifier_desc),
                )
            }
        }
        // ---- 可用指标（只列已映射的健康能力） ----
        WearSectionTitle(stringResource(CoreR.string.wear_capability_section))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Column {
                WearCapabilityHeader(
                    count = capabilities.size.takeIf { capabilities.isNotEmpty() },
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 4.dp),
                )
                if (capabilities.isEmpty()) {
                    // ⚠ **「没读到」不等于「这台设备没有指标」**（PRD 红线：不编造）
                    //   ⇒ 没读到一律显示「**还不知道**」+ 下一步该做什么
                    //   ⇒ **绝不**显示「这台设备没有可用的健康指标」（那是**谎报**）。
                    WearCapabilityEmpty(
                        titleRes = CoreR.string.wear_capability_unknown_title,
                        descRes = if (trusted) {
                            CoreR.string.wear_capability_unread_desc
                        } else {
                            CoreR.string.wear_capability_unknown_desc
                        },
                    )
                } else {
                    capabilities.forEachIndexed { index, cap ->
                        if (index > 0) WearDivider()
                        val value = when (cap) {
                            HealthCapability.HEART_RATE -> if (trusted) {
                                snapshot.heartRateBpm?.let { "${it.toInt()} $hrUnit" }
                            } else {
                                null
                            }
                            HealthCapability.SPO2 -> if (trusted) {
                                snapshot.spo2Percent?.let { "${it.toInt()} $spo2Unit" }
                            } else {
                                null
                            }
                            HealthCapability.BATTERY -> if (trusted) {
                                snapshot.batteryPercent?.let { "$it $battUnit" }
                            } else {
                                null
                            }
                            else -> null
                        }
                        WearCapabilityRow(
                            capability = cap,
                            value = value,
                            deliveryText = stringResource(
                                if (cap == HealthCapability.BATTERY) {
                                    CoreR.string.wear_capability_delivery_snapshot
                                } else {
                                    CoreR.string.wear_capability_delivery_stream
                                },
                            ),
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                    }
                    Text(
                        text = stringResource(CoreR.string.wear_capability_unlisted_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
                    )
                }
            }
        }
        // ---- 解绑（破坏性操作 ⇒ 二次确认） ----
        OutlinedButton(
            onClick = { showUnbindConfirm = true },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 16.dp)
                .heightIn(min = 48.dp),
        ) {
            Text(
                text = stringResource(CoreR.string.wear_device_unbind),
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showUnbindConfirm) {
        AlertDialog(
            onDismissRequest = { showUnbindConfirm = false },
            title = { Text(stringResource(CoreR.string.wear_device_unbind_confirm_title)) },
            text = { Text(stringResource(CoreR.string.wear_device_unbind_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUnbindConfirm = false
                        viewModel.unbind()
                    },
                ) {
                    Text(
                        text = stringResource(CoreR.string.wear_device_unbind),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindConfirm = false }) {
                    Text(stringResource(CoreR.string.common_action_cancel))
                }
            },
        )
    }
}

/** 设备信息行：标题 + 值（值缺省显示「—」）。 */
@Composable
private fun WearInfoRow(
    label: String,
    value: String? = null,
    desc: String? = null,
) {
    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (value != null) {
                Text(
                    text = value,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (desc != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = desc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 「请点亮手表屏幕」提示条（PRD `F-WEAR-48` 真机实证）。
 *
 * ⚠ **表息屏 ⇒ 业务命令一律不回包**（但 RFCOMM + 握手仍然通）⇒
 *   连接状态明明是「已连接」，界面上却全是「—」。
 *   ⇒ 用户看到的是「App 坏了」⇒ **界面必须说清楚下一步该做什么**：点亮屏幕。
 */
@Composable
private fun WearWakeUpNotice(modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = WearDeviceIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = stringResource(CoreR.string.wear_wakeup_notice_title),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(CoreR.string.wear_wakeup_notice),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}
