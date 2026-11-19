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
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfo
import com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfoHub
import com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfoState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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
    /**
     * **华为设备信息台**（型号 / 固件版本 / 序列号 / 已验证的能力）。
     *
     * ⚠ **可空** = 拿不到（老版本 App / Hilt 没装好）⇒ 界面按「未读取到」显示，**不崩**。
     */
    private val deviceInfoHub: HuaweiDeviceInfoHub? = null,
) : ViewModel() {

    val connection: StateFlow<HealthConnection> = health.connection
    val snapshot: StateFlow<HealthSnapshot> = health.snapshot
    val boundDevice: StateFlow<BoundHealthDevice?> = health.boundDevice

    /**
     * 本次会话里收到的样本（按能力分组）。
     *
     * ⚠ 用途：**判断「连上了却一条数据都没有」**（PRD `F-WEAR-48` 真机实证：
     *   表息屏 ⇒ 业务命令一律不回包 ⇒ 连上是连上了，数据一条都没有）⇒
     *   界面要**明确告诉用户去点亮屏幕**，而不是让用户以为 App 坏了。
     */
    val history: StateFlow<Map<HealthCapability, List<HealthSample>>> = health.history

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

    /**
     * **设备信息台上的内容**（华为：`0x0107` 解析出来的型号 / 固件 / 序列号 + 已验证的能力）。
     *
     * ⚠ **可空实现** ⇒ 拿不到时是一份**空状态**（界面按「未读取到」显示）。
     */
    val deviceInfoState: StateFlow<HuaweiDeviceInfoState> =
        deviceInfoHub?.state ?: MutableStateFlow(HuaweiDeviceInfoState())

    /**
     * **这台（已登记的）设备的 `0x0107` 信息**。
     *
     * ⚠ **设备 id 对得上才用** ⇒ 换设备 / 解绑后不会显示上一台设备的信息。
     * ⚠ **null = 没读到**（表息屏 / 没连上）⇒ 界面显示「未读取到」，**绝不编一个型号出来**。
     */
    val deviceInfo: StateFlow<HuaweiDeviceInfo?> = combine(boundDevice, deviceInfoState) { bound, info ->
        if (bound != null && info.deviceId == bound.deviceId) info.info else null
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * **这台设备「可用指标」**（见 [resolveAvailableCapabilities]）。
     *
     * ⚠ 三个来源取并集：契约层发布的 + 驱动会话验证过的 + 这次真收到过样本的。
     */
    val availableCapabilities: StateFlow<List<HealthCapability>> =
        combine(boundDevice, knownDevices, history, deviceInfoState) { bound, known, samples, info ->
            val mine = if (bound != null && info.deviceId == bound.deviceId) info else null
            resolveAvailableCapabilities(
                declared = bound?.capabilities.orEmpty() +
                    bound?.let { known[it.deviceId]?.capabilities }.orEmpty(),
                verified = mine?.verifiedCapabilities.orEmpty(),
                observed = samples.keys,
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * 这台设备**声称支持**的指标（官方能力位图 / 厂商档案）。
     *
     * ⚠ **只用于判断「要不要提示点亮屏幕」** ⇒ **不进**「可用指标」列表
     *   （那里面只放**验证过**的 ⇒ 绝不谎报能力，PRD 红线）。
     */
    val claimedCapabilities: StateFlow<Set<HealthCapability>> =
        combine(boundDevice, deviceInfoState) { bound, info ->
            if (bound != null && info.deviceId == bound.deviceId) info.claimedCapabilities else emptySet()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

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
