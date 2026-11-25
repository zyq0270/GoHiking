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
import com.gohiking.core.wearable.driver.bt.DeviceLinkVerdict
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

        /**
         * 连接失败（带原因 + **失败的那台设备** + 失败时刻）。
         *
         * @property reason 失败原因（UI 按 `wear_reason_*` 映射短句 + 行动句）。
         * @property device 刚才连的那台设备（**可空** = 拿不到）。
         *   ⇒ 界面要靠它给出**这台设备的**解绑指引（PRD §6.11.5 / F-WEAR-31）。
         * @property failedAtMs 失败时刻（毫秒）。
         *   ⇒ 界面据此给「刚失败过、稍等再试」的冷却提示（失败负缓存 60 s，见
         *   `HealthDriverRegistry.FAILURE_CACHE_MS`）。
         */
        data class Failed(
            val reason: DeviceReason,
            val device: HealthDevice?,
            val failedAtMs: Long,
        ) : Phase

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
     * 每台设备的**链路归类**（设备 id → 归类结论；界面据此渲染三个组）。
     *
     * ## 归类口径（[DeviceLinkResolver]，**三态**）
     *
     * | 实时证据 | 归组 | 界面 |
     * |---|---|---|
     * | ACL 连接广播 / GATT 已连接 | `CONNECTED` | 组 1「已连接的设备」（**平铺在上方**） |
     * | ACL 断开广播 | `DISCONNECTED` | 组 3「离线设备（N）」（**折叠、默认收起**） |
     * | **什么都没有** | `UNKNOWN` | 组 2「连接状态未确认」（**平铺**，标「未确认」） |
     *
     * ## ⚠「未确认」**绝不等于**「离线」
     *
     * **经典蓝牙（SPP / RFCOMM，华为手表走的路）没有公开的 profile 常量** ⇒
     * 它的链路状态**公开 API 查不到**；冷启动错过 ACL 广播时同样查不到。
     * 这种情况下说它「离线」是**假陈述**（真机反馈：系统蓝牙设置里明明是「已连接」，
     * 界面却写「离线」）⇒ 归到「未确认」组，**并说明以系统蓝牙设置为准**。
     *
     * ## 弱证据（③）**不参与分组**
     *
     * 「本 App 此前成功连接过这台设备」是**历史事实**，不是当前状态 ⇒
     * 拿它去判「已连接」同样是断言 ⇒ 只作为**辅助提示**原样带出
     * （界面上给这台设备加一行小字）。
     */
    val deviceLinks: StateFlow<Map<String, DeviceLinkVerdict>> = combine(
        _found,
        linkTracker.linkStates,
        settings.settings,
    ) { devices, realTime, appSettings ->
        devices.associate { device ->
            val address = device.identity?.address
            // ⚠ 查不到地址 / 查不到这条记录 ⇒ 一律按「没有实时证据」处理。
            val state = address?.let { realTime[it] } ?: DeviceLinkState.UNKNOWN
            device.deviceId to DeviceLinkResolver.classify(
                realTime = state,
                appConnectedBefore = device.deviceId == appSettings.wearDeviceId,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyMap())

    private var scanJob: kotlinx.coroutines.Job? = null
    private var connectJob: kotlinx.coroutines.Job? = null
    private var operationGeneration = 0L

    /**
     * 重新进入本页时复位（回到「权限」起点）。
     *
     * ⚠ 不复位的话：上次连接成功后子态停在 [Phase.Done] ⇒ 再进本页会立刻被
     * 「已连接 ⇒ 回设备列表」的副作用弹出去 ⇒ **根本看不到设备列表**。
     */
    fun reset() {
        operationGeneration++
        scanJob?.cancel()
        connectJob?.cancel()
        _phase.value = Phase.Permission
        _found.value = emptyList()
        _foundCount.value = 0
        _connectedDevice.value = null
    }

    /** 开始列举系统里的蓝牙设备。 */
    fun scan() {
        operationGeneration++
        val generation = operationGeneration
        scanJob?.cancel()
        connectJob?.cancel()
        _phase.value = Phase.Listing
        _foundCount.value = 0
        // ⚠ 列举时顺手刷新一次链路状态（ACL 广播是**事件驱动**的，
        //   两次列举之间如果链路变了、又没有广播，就只能靠这次轮询纠正）。
        linkTracker.refresh()
        scanJob = viewModelScope.launch {
            val result = try {
                health.discover()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                DeviceDiscoveryResult(emptyList(), DeviceReason.UNKNOWN)
            }
            if (generation != operationGeneration) return@launch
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
        startConnect(device)
    }

    /**
     * **重试连接同一台设备**（失败态指引卡上的「重试」按钮）。
     *
     * ⚠ **不自动重试** —— 反复连接对端没有意义（PRD §6.11.5 / F-WEAR-31）：
     * 只能由用户在卡上点。
     */
    fun retryConnect(device: HealthDevice) {
        startConnect(device, clearFailureCache = true)
    }

    /** 发起连接（连接 → 成功则回列表，失败则进失败态）。 */
    private fun startConnect(device: HealthDevice, clearFailureCache: Boolean = false) {
        operationGeneration++
        val generation = operationGeneration
        scanJob?.cancel()
        connectJob?.cancel()
        _phase.value = Phase.Connecting(device)
        connectJob = viewModelScope.launch {
            try {
                if (clearFailureCache) {
                    health.invalidateConnectCache(device)
                }
                val result = health.connectAndBind(device)
                if (generation != operationGeneration) return@launch
                when (result) {
                    is HealthResult.Success -> {
                        _connectedDevice.value = device
                        _phase.value = Phase.Done
                    }
                    is HealthResult.Failure -> _phase.value = Phase.Failed(
                        reason = result.reason,
                        device = device,
                        failedAtMs = System.currentTimeMillis(),
                    )
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Throwable) {
                if (generation != operationGeneration) return@launch
                _phase.value = Phase.Failed(
                    reason = DeviceReason.UNKNOWN,
                    device = device,
                    failedAtMs = System.currentTimeMillis(),
                )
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
