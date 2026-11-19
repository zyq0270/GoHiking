package com.gohiking.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.repository.BoundHealthDevice
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 健康设备页 / 设备详情页共用的一份设备状态（WEARABLE §9.2 / §9.4）。
 *
 * 状态**只有这一份**：三屏看的是同一个连接会话（BLE 单连接，§7.3）。
 */
class WearDevicesViewModel(
    private val health: HealthRepository,
    val settings: SettingsRepository,
) : ViewModel() {

    val connection: StateFlow<HealthConnection> = health.connection
    val snapshot: StateFlow<HealthSnapshot> = health.snapshot
    val boundDevice: StateFlow<BoundHealthDevice?> = health.boundDevice

    /**
     * **最近一条健康样本**的接收时刻（epoch 毫秒）；null = 还没收到过。
     *
     * ⚠ 设备详情页「常态采集」卡片用它显示「最近采集时间」——
     * **常态采集是设置项**（PRD `F-WEAR-35`）⇒ 它该在**设置里**（设备详情页），
     * **不是**在健康数据页（那边只管看数据）。
     */
    private val _lastSampleAtMs = MutableStateFlow<Long?>(null)
    val lastSampleAtMs: StateFlow<Long?> = _lastSampleAtMs.asStateFlow()

    init {
        viewModelScope.launch {
            health.samples.collect { _lastSampleAtMs.value = it.receivedAtMs }
        }
    }

    /**
     * 设置（隐私组的两个开关）。
     *
     * ⚠ `SettingsRepository.settings` 是 **Flow**（不是 StateFlow）⇒ 这里转成 StateFlow，
     * 页面侧才能用无参的 `collectAsStateWithLifecycle()`。
     */
    val settingsState: StateFlow<AppSettings> = settings.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    /**
     * 本次会话里见过的**设备详情**（型号 / 固件 / 能力）。
     *
     * ⚠ 绑定登记（`BoundHealthDevice`）**只有 id / 厂商 / 显示名** —— 型号与能力
     * 只有连上设备时才知道（契约限制，HealthRepository.boundDevice 的注释写明）。
     * 所以这里缓存"本次连接时见过的"那一份；重启后拿不到 ⇒ 界面显示「—」/「还不知道」。
     */
    private val _knownDevices = MutableStateFlow<Map<String, HealthDevice>>(emptyMap())
    val knownDevices: StateFlow<Map<String, HealthDevice>> = _knownDevices.asStateFlow()

    /** 解绑完成（一次性事件，不重放）。 */
    private val _unbindDone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val unbindDone: SharedFlow<Unit> = _unbindDone.asSharedFlow()

    /** 记下连接成功时拿到的完整设备信息（详情页的型号 / 固件 / 能力来源）。 */
    fun rememberDevice(device: HealthDevice) {
        _knownDevices.update { it + (device.deviceId to device) }
    }

    /** 是否已发起过一次自动连接（防重复触发）。 */
    private var autoConnecting: Boolean = false

    /**
     * 进入设备详情页时**按需连一次**（P-23 要显示实时心率 / 血氧 / 电量，F-WEAR-04）。
     *
     * ⚠ **离屏不断连**：离开详情页不调用 `disconnect()` —— 记录进行中时记录页与详情页
     * 共享同一个会话（BLE 单连接，WEARABLE §7.3），断掉会让记录期采集中断。
     * ⚠ 「采集健康数据」关闭时**不连**（F-WEAR-12：关掉就不连设备）。
     */
    fun connectIfNeeded() {
        if (!settingsState.value.wearCollectEnabled) return
        if (boundDevice.value == null) return
        val state = connection.value.state
        // 正在连 / 已连 / 重连中 ⇒ 不插手；只有「空闲」或「上次失败」才由页面兜一次
        if (state != DeviceConnectionState.IDLE && state != DeviceConnectionState.UNAVAILABLE) return
        if (autoConnecting) return
        autoConnecting = true
        viewModelScope.launch {
            try {
                runCatching { health.connectBound() }
            } finally {
                autoConnecting = false
            }
        }
    }

    /** 解绑（破坏性操作，二次确认在 UI 层）。 */
    fun unbind() {
        viewModelScope.launch {
            val result = runCatching { health.unbind() }.getOrNull()
            if (result is HealthResult.Success) {
                _unbindDone.tryEmit(Unit)
            }
        }
    }
}
