package com.gohiking.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 配对流程的状态机（WEARABLE §9.3）。
 *
 * 四个子态：权限 → **列举已配对设备** → 配对 → 失败；没有设备是列举态的一个终态（Empty）。
 * 失败**必须带原因**（[DeviceReason]）—— UI 按 `wear_reason_*` 映射短句 + 行动句，
 * 不允许只说「连接失败」（DEV §1.6：原因由 core 给，文案在 UI 映射）。
 *
 * ⚠ **不再扫描 BLE**（D-92）⇒ 原「Scanning」态改为「Listing」（列举系统已配对设备）。
 */
class WearPairingViewModel(
    private val health: HealthRepository,
) : ViewModel() {

    /** 配对流程的子态。 */
    sealed interface Phase {
        /** 需要蓝牙权限（还没开始列举）。 */
        data object Permission : Phase

        /** 正在列举系统已配对设备。 */
        data object Listing : Phase

        /** 列到了设备（可点其中一台开始配对）。 */
        data class Found(val devices: List<HealthDevice>) : Phase

        /** 正在配对（探测认领中）。 */
        data class Pairing(val device: HealthDevice) : Phase

        /** 配对失败（带原因）。 */
        data class Failed(val reason: DeviceReason) : Phase

        /** 没有已配对设备（[reason] 可空 = 不知道原因）。 */
        data class Empty(val reason: DeviceReason?) : Phase

        /** 配对成功 ⇒ 回设备列表。 */
        data object Done : Phase
    }

    private val _phase = MutableStateFlow<Phase>(Phase.Permission)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    /** 列举结果（供 UI 显示"找到 N 台设备"）。 */
    private val _foundCount = MutableStateFlow(0)
    val foundCount: StateFlow<Int> = _foundCount.asStateFlow()

    /** 配对成功时拿到的完整设备信息（详情页要型号 / 固件 / 能力）。 */
    private val _pairedDevice = MutableStateFlow<HealthDevice?>(null)
    val pairedDevice: StateFlow<HealthDevice?> = _pairedDevice.asStateFlow()

    /** 开始列举已配对设备。 */
    fun scan() {
        _phase.value = Phase.Listing
        _foundCount.value = 0
        viewModelScope.launch {
            val result = runCatching { health.discover() }
                .getOrElse { DeviceDiscoveryResult(emptyList(), DeviceReason.UNKNOWN) }
            val failure = result.failure
            when {
                failure != null && result.devices.isEmpty() -> _phase.value = Phase.Empty(failure)
                result.devices.isEmpty() -> _phase.value = Phase.Empty(null)
                else -> {
                    _foundCount.value = result.devices.size
                    _phase.value = Phase.Found(result.devices)
                }
            }
        }
    }

    /** 选一台设备开始配对。 */
    fun pair(device: HealthDevice) {
        _phase.value = Phase.Pairing(device)
        viewModelScope.launch {
            when (val result = health.connectAndBind(device)) {
                is HealthResult.Success -> {
                    _pairedDevice.value = device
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
}
