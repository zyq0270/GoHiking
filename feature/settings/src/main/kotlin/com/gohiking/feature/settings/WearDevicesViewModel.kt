package com.gohiking.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.repository.BoundHealthDevice
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.data.repository.WearDeviceDetail
import com.gohiking.core.data.repository.WearDeviceDetailRepository
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.HealthDriverRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 健康设备页 / 设备详情页共用的一份设备状态（WEARABLE §9.2 / §9.4）。
 *
 * 状态**只有这一份**：三屏看的是同一个连接会话（BLE 单连接，§7.3）。
 *
 * ⚠ 审查修复：STD-7-03 / SPC-7-12 —— 本 ViewModel **不再依赖厂商私有实现**
 *   （此前直接 import `com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfoHub`）
 *   ⇒ 改为依赖**厂商中立**的 [WearDeviceDetailRepository]（实现留在 `:core:data`）。
 *
 * ⭐ **第二条发现来源**（PRD `F-WEAR-66` / DEV-DESIGN `D-142`）：[startScan] 发起
 *   **用户主动要求的 BLE 扫描**（⚠ **只由用户手势触发**），扫到的结果由 [scanState] 摆出来，
 *   用户点某一行 ⇒ [connectScanned] 走**既有的连接入口**接上去。
 */
class WearDevicesViewModel(
    private val health: HealthRepository,
    val settings: SettingsRepository,
    /**
     * **设备详情**（型号 / 固件版本 / 序列号 / 已验证的能力）—— **厂商中立**的契约。
     *
     * ⚠ **可空** = 拿不到（老版本 App / Hilt 没装好）⇒ 界面按「未读取到」显示，**不崩**。
     */
    private val deviceDetailRepository: WearDeviceDetailRepository? = null,
    /**
     * **厂商驱动注册表**（「扫描附近设备」这条发现来源 + 作废连接失败负缓存）。
     *
     * ⚠ **可空** = Hilt 没装好 ⇒ 扫描入口降级（按钮不可用）⇒ **不崩**。
     * ⚠ **不是**厂商私有实现（`:core:wearable` 的编排层，**厂商中立**）——
     *   与本入口里的 [com.gohiking.core.wearable.driver.bt.BluetoothLinkTracker] 同一层。
     */
    private val driverRegistry: HealthDriverRegistry? = null,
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
     * **这台（已登记的）设备的详情**（型号 / 固件 / 标识 / 已验证与声称的能力）。
     *
     * ⚠ **厂商中立**（审查修复：STD-7-03 / SPC-7-12）：内容只来自**驱动实际报告出来的**东西
     *   ⇒ 换厂商 / 没连上时，型号 / 固件 / 标识就是 **null** ⇒ 界面显示「未读取到」
     *   ⇒ **绝不编一个型号出来**。
     *
     * ⚠ **可空实现** ⇒ 拿不到时是一份**空状态**。
     */
    val deviceDetail: StateFlow<WearDeviceDetail> = deviceDetailRepository?.detail
        ?: MutableStateFlow(WearDeviceDetail())

    /**
     * **这台设备「可用指标」**（见 [resolveAvailableCapabilities]）。
     *
     * ⚠ 三个来源取并集：契约层发布的 + 驱动会话验证过的 + 这次真收到过样本的。
     */
    val availableCapabilities: StateFlow<List<HealthCapability>> =
        combine(boundDevice, knownDevices, history, deviceDetail) { bound, known, samples, detail ->
            val declared = bound?.capabilities.orEmpty() +
                bound?.let { known[it.deviceId]?.capabilities }.orEmpty()
            resolveAvailableCapabilities(
                declared = declared,
                verified = detail.verifiedCapabilities,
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
        deviceDetail
            .map { it.claimedCapabilities }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** 解绑完成（一次性事件，不重放）。 */
    private val _unbindDone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val unbindDone: SharedFlow<Unit> = _unbindDone.asSharedFlow()

    // ——————————————————————— 「扫描附近设备」（PRD F-WEAR-66 / D-142） ———————————————————————

    /**
     * **扫描状态**（第二条发现来源 = **用户主动发起的 BLE 扫描**）。
     *
     * ⚠ **绝不自动扫**：只有用户点了「扫描附近设备」按钮才进 [WearScanState.Scanning]
     *   （不进首启引导页、不在进入页面时扫、不在列表渲染时扫）。
     */
    private val _scanState = MutableStateFlow<WearScanState>(WearScanState.Idle)
    val scanState: StateFlow<WearScanState> = _scanState.asStateFlow()

    /**
     * **从扫描结果连上了**（一次性事件，不重放）—— 界面据此回设备详情页。
     *
     * ⚠ 与解绑事件同一形状：**事件**（不是状态）⇒ 页面重建不会重复触发跳转。
     */
    private val _scannedConnected = MutableSharedFlow<HealthDevice>(extraBufferCapacity = 1)
    val scannedConnected: SharedFlow<HealthDevice> = _scannedConnected.asSharedFlow()

    /**
     * **发起一轮扫描**（⚠ **只由用户手势触发** —— 绝不自动扫）。
     *
     * ## ⚠ 三条纪律
     *
     * 1. **扫描与连接互斥**：连接进行中 ⇒ **不发起扫描**（见 [connectionBusy]）；
     * 2. **每次结果整体替换上一次**（注册表已清缓存 ⇒ 这边也**不 merge** 旧结果）；
     * 3. **不自动选中任何一台**（结果摆在那儿，由用户自己点）。
     *
     * @see HealthDriverRegistry.discoverScanned
     */
    fun startScan() {
        val registry = driverRegistry
        if (registry == null) {
            // ⚠ Hilt 没装好 ⇒ 扫描这条路走不通 ⇒ 如实说失败（不崩）
            _scanState.value = WearScanState.Failed(DeviceReason.UNKNOWN)
            return
        }
        // ⚠ 同一时刻只跑一轮扫描
        if (_scanState.value == WearScanState.Scanning) return
        // ⚠ **连接进行中 ⇒ 不发起扫描**（BLE 扫描与 GATT 连接互相拖累）
        if (connectionBusy(connection.value.state)) return
        _scanState.value = WearScanState.Scanning
        viewModelScope.launch {
            val endpoints = try {
                // ⚠ 用**默认 12 秒**（注册表给定的时限 ⇒ 不自己传更长的）
                registry.discoverScanned()
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceConnectionException) {
                Timber.w(e, "扫描附近设备失败（reason=%s）", e.reason)
                _scanState.value = WearScanState.Failed(e.reason)
                return@launch
            } catch (e: Exception) {
                Timber.w(e, "扫描附近设备失败")
                _scanState.value = WearScanState.Failed(DeviceReason.UNKNOWN)
                return@launch
            }
            // ⚠ **整体替换**上一次的显示（不累积重复行）
            val devices = endpoints.map { endpoint -> toScannedNearbyDevice(endpoint) }
            _scanState.value = if (devices.isEmpty()) {
                WearScanState.Empty
            } else {
                WearScanState.Results(devices)
            }
        }
    }

    /**
     * 「附近设备」权限被拒（⚠ **降级不阻断** ⇒ 已配对设备照常用）。
     *
     * ⚠ 只在**用户点了按钮**、系统弹窗被拒之后才走到这里 ⇒
     *   **进页面时绝不索取**（PRD §10 的索取原则）。
     */
    fun onScanPermissionDenied() {
        _scanState.value = WearScanState.PermissionMissing
    }

    /**
     * **从扫描结果发起连接**（⚠ **复用既有的连接入口**：[HealthRepository.connectAndBind]）。
     *
     * ## ⚠ 为什么要先作废失败负缓存
     *
     * 注册表对**连接失败**留了 60 秒负缓存（防手抖连点造成探测风暴）⇒ 若不作废，
     * 用户「关了占用这只戒指的官方 App」之后**依然连不上** ⇒ ⇒ **用户主动发起的那一次**
     * **必须**先 [HealthDriverRegistry.invalidateFailure]。
     *
     * @param device 扫到的那台（⚠ **地址只用来连接**，界面绝不显示）。
     * @param modelName 这台设备的**固定型号名**（⚠ 由界面层给 ⇒ 厂商细节不泄进编排层）。
     */
    fun connectScanned(device: ScannedNearbyDevice, modelName: String) {
        // ⚠ 扫描进行中 ⇒ **不接受连接请求**（互斥）
        if (_scanState.value == WearScanState.Scanning) return
        // ⚠ 连接进行中 ⇒ 不再发起第二次连接
        if (connectionBusy(connection.value.state)) return
        val registry = driverRegistry ?: return
        viewModelScope.launch {
            // ⚠⚠ **必须先作废失败负缓存**（60 s）——
            //   否则用户「把占用方的 App 关了也连不上」。
            registry.invalidateFailure(device.address)
            val target = HealthDevice(
                // ⚠ 与注册表同一口径派生（同一台设备在两处是同一个 id）
                deviceId = scannedDeviceId(device.address),
                // ⚠ **尚未认领** ⇒ vendorId 为 null ⇒ 注册表走**探测认领**
                vendorId = null,
                modelName = modelName,
                identity = DeviceIdentity(
                    address = device.address,
                    serial = null,
                    vendorCode = null,
                    productCode = null,
                ),
                firmwareVersion = null,
                capabilities = emptySet(),
                connection = DeviceConnectionState.IDLE,
            )
            when (val result = health.connectAndBind(target)) {
                is HealthResult.Success -> {
                    rememberDevice(target)
                    _scannedConnected.tryEmit(target)
                }
                is HealthResult.Failure -> {
                    // ⚠ 失败原因走**全局连接状态**（界面按 `wear_reason_*` 显示短句 + 行动句）
                    Timber.w("扫描结果连接失败（reason=%s）", result.reason)
                }
            }
        }
    }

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
     *   共享同一个会话（BLE 单连接，WEARABLE §7.3），断掉会让记录期采集中断。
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
