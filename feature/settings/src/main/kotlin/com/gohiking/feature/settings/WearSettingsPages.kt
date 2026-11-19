package com.gohiking.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.gohiking.core.wearable.domain.HealthDevice

/**
 * 设置页内部的子页（健康设备三屏）。
 *
 * ⚠ **feature 内部导航**：`app/` 是别人的写域（接线层不能改），所以「设置 → 健康设备 →
 * 设备详情 → 添加设备」这条链在 `feature:settings` 内部自洽（局部 `when` 切页 + `BackHandler`）。
 * 交互契约与 WEARABLE §9.2~§9.4 一致。
 */
internal enum class SettingsPage {
    /** 设置根页。 */
    ROOT,

    /** P-22 健康设备列表。 */
    DEVICES,

    /** P-23 设备详情。 */
    DETAIL,

    /** P-24 添加设备（连接流程）。 */
    CONNECTING,

    /** 数据仲裁（PRD `F-WEAR-39`）：从健康设备列表进入。 */
    ARBITRATION,
    ;

    /** 返回键的目标页。 */
    fun parent(): SettingsPage = when (this) {
        ROOT -> ROOT
        DEVICES -> ROOT
        DETAIL -> DEVICES
        CONNECTING -> DEVICES
        ARBITRATION -> DEVICES
    }
}

/** 子页宿主：按页分发。 */
@Composable
internal fun WearSettingsSubPage(
    page: SettingsPage,
    devicesViewModel: WearDevicesViewModel?,
    pairingViewModel: WearPairingViewModel?,
    arbitrationViewModel: WearArbitrationViewModel?,
    onBack: () -> Unit,
    onOpenDevice: () -> Unit,
    onAddDevice: () -> Unit,
    onConnected: (HealthDevice) -> Unit,
    onTurnOnCollect: () -> Unit,
    onOpenArbitration: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (page) {
        SettingsPage.ROOT -> Unit
        SettingsPage.DEVICES -> devicesViewModel?.let { vm ->
            WearDeviceListScreen(
                viewModel = vm,
                onOpenDevice = { onOpenDevice() },
                onAddDevice = onAddDevice,
                onTurnOnCollect = onTurnOnCollect,
                onOpenArbitration = onOpenArbitration,
                onBack = onBack,
                modifier = modifier,
            )
        }
        SettingsPage.DETAIL -> devicesViewModel?.let { vm ->
            WearDeviceDetailScreen(
                viewModel = vm,
                onBack = onBack,
                onTurnOnCollect = onTurnOnCollect,
                modifier = modifier,
            )
        }
        SettingsPage.CONNECTING -> pairingViewModel?.let { vm ->
            WearPairingScreen(
                viewModel = vm,
                onConnected = onConnected,
                onBack = onBack,
                modifier = modifier,
            )
        }
        SettingsPage.ARBITRATION -> arbitrationViewModel?.let { vm ->
            WearArbitrationScreen(
                viewModel = vm,
                onBack = onBack,
                modifier = modifier,
            )
        }
    }
}
