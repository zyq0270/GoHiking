package com.gohiking.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import com.gohiking.core.wearable.driver.bt.BluetoothLinkTracker
import com.gohiking.core.wearable.driver.bt.DeviceLinkResolver
import com.gohiking.core.wearable.driver.bt.DeviceLinkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * **连接流程**的状态机（WEARABLE §9.3）。
 *
 * 四个子态：权限 → **列举系统蓝牙里的设备** → 连接 → 失败；
 * 没有设备是列举态的一个终态（Empty）。
 * 失败**必须带原因**（[DeviceReason]）—— UI 按 `wear_reason_*` 映射短句 + 行动句，
 * 不允许只说「连接失败」（DEV §1.6：原因由 core 给，文案在 UI 映射）。
 *
 * ⚠ **不再扫描 BLE**（D-92）⇒ 原「Scanning」态改为「Listing」（列举系统已配对设备）。
 *
 * ⚠ **术语**：界面上一律说「**连接**」不说「配对」——
 * 系统蓝牙层面早已配对并连通，我们做的是**应用层会话**（2026-11-18 所有者裁定）。
 */
class WearPairingViewModel(
    private val health: HealthRepository,
    private val settings: SettingsRepository,
    private val linkTracker: BluetoothLinkTracker,
) : ViewModel() {

    /** 连接流程的子态。 */
    sealed interface Phase {
        /** 需要蓝牙权限（还没开始列举）。 */
        data object Permission : Phase

        /** 正在列举系统里的蓝牙设备。 */
        data object Listing : Phase

        /** 列到了设备（可点其中一台开始连接）。 */
        data class Found(val devices: List<HealthDevice>) : Phase

        /** 正在连接（探测认领中）。 */
        data class Connecting(val device: HealthDevice) : Phase

        /** 连接失败（带原因）。 */
        data class Failed(val reason: DeviceReason) : Phase

        /** 没有可连接的设备（[reason] 可空 = 不知道原因）。 */
        data class Empty(val reason: DeviceReason?) : Phase

        /** 连接成功 ⇒ 回设备列表。 */
        data object Done : Phase
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Permission)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** 列举结果（供 UI 显示"找到 N 台设备"）。 */
    private val _foundCount = MutableStateFlow(0)
    val foundCount: StateFlow<Int> = _foundCount.asStateFlow()

    /** 连接成功时拿到的完整设备信息（详情页要型号 / 固件 / 能力）。 */
    private val _connectedDevice = MutableStateFlow<HealthDevice?>(null)
    val connectedDevice: StateFlow<HealthDevice?> = _connectedDevice.asStateFlow()

    /** 列举到的候选设备（**尚未认领** ⇒ `vendorId` 为 null）。 */
    private val _found = MutableStateFlow<List<HealthDevice>>(emptyList())

    /**
     * **已连上**的候选设备 id 集合（界面据此把设备分成「已连接（平铺在上方）」与「离线（折叠）」）。
     *
     * ## 三条证据（合并口径见 [DeviceLinkResolver]）
     *
     * ① **ACL 连接 / 断开广播**（实时，覆盖 BR/EDR 与 LE）——
     *    由 [BluetoothLinkTracker] 维护；
     * ② **GATT 状态**（实时，只覆盖 LE）—— 同上；
     * ③ **本 App 此前成功连接过这台设备** —— 复用**已有的绑定登记**
     *    （`:core:datastore` 的 `wearDeviceId`；设备 id 由蓝牙地址派生 ⇒ 认领前后一致）。
     *
     * ⚠ **已知局限**（公开 API 的硬限制，不是 bug）：
     * **经典蓝牙（SPP / RFCOMM，华为手表走的路）没有公开的 profile 常量** ⇒
     * 它的当前链路状态**公开 API 查不到**；冷启动时若错过 ACL 广播，
     * 只能靠 ③ 推定 ⇒ 设备可能落在「离线」折叠组（展开仍可见）。
     */
    val linkedDeviceIds: StateFlow<Set<String>> = combine(
        _found,
        linkTracker.linkStates,
        settings.settings,
    ) { devices, realTime, appSettings ->
        devices.filter { device ->
            val address = device.identity?.address
            val state = address?.let { realTime[it] } ?: DeviceLinkState.UNKNOWN
            DeviceLinkResolver.isLinked(
                realTime = state,
                appConnectedBefore = device.deviceId == appSettings.wearDeviceId,
            )
        }.mapTo(mutableSetOf()) { it.deviceId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /**
     * 重新进入本页时复位（回到「权限」起点）。
     *
     * ⚠ 不复位的话：上次连接成功后子态停在 [Phase.Done] ⇒ 再进本页会立刻被
     * 「已连接 ⇒ 回设备列表」的副作用弹出去 ⇒ **根本看不到设备列表**。
     */
    fun reset() {
        _phase.value = Phase.Permission
        _found.value = emptyList()
        _foundCount.value = 0
        _connectedDevice.value = null
    }

    /** 开始列举系统里的蓝牙设备。 */
    fun scan() {
        _phase.value = Phase.Listing
        _foundCount.value = 0
        // ⚠ 列举时顺手刷新一次链路状态（ACL 广播是**事件驱动**的，
        //   两次列举之间如果链路变了、又没有广播，就只能靠这次轮询纠正）。
        linkTracker.refresh()
        viewModelScope.launch {
            val result = runCatching { health.discover() }
                .getOrElse { DeviceDiscoveryResult(emptyList(), DeviceReason.UNKNOWN) }
            val failure = result.failure
            when {
                failure != null && result.devices.isEmpty() -> _phase.value = Phase.Empty(failure)
                result.devices.isEmpty() -> _phase.value = Phase.Empty(null)
                else -> {
                    _foundCount.value = result.devices.size
                    _found.value = result.devices
                    _phase.value = Phase.Found(result.devices)
                }
            }
        }
    }

    /** 选一台设备开始连接。 */
    fun connect(device: HealthDevice) {
        _phase.value = Phase.Connecting(device)
        viewModelScope.launch {
            when (val result = health.connectAndBind(device)) {
                is HealthResult.Success -> {
                    _connectedDevice.value = device
                    _phase.value = Phase.Done
                }
                is HealthResult.Failure -> _phase.value = Phase.Failed(result.reason)
            }
        }
    }

    /** 重试（失败 → 重新扫描）。 */
    fun retry() {
        scan()
    }

    /** 回到权限态（用户返回 / 权限被拒）。 */
    fun backToPermission() {
        _phase.value = Phase.Permission
    }

    private companion object {
        /** 订阅停止多久后取消上游（省电；重新订阅时会重新读一次）。 */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
