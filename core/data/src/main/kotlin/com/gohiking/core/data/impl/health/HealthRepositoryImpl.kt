package com.gohiking.core.data.impl.health

import com.gohiking.core.data.repository.BoundHealthDevice
import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthResult
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.database.GhDatabase
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.HealthPoint
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.HealthSummary
import com.gohiking.core.wearable.domain.MetricSummary
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.HealthDriverRegistry
import com.gohiking.core.wearable.session.FreshnessPolicy
import com.gohiking.core.wearable.session.MeasurementArmingPolicy
import com.gohiking.core.wearable.session.ReconnectPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 健康设备接入的实现（DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）。
 *
 * **它是连接的唯一主人**：记录页要实时值、健康设备页要状态、配对页要驱动 ——
 * 三处若各自去 connect，会互相把对方的会话踢掉（BLE 单连接）。
 * feature 只订阅状态、发起命令（见 [HealthRepository]）。
 *
 * ⚠ **不直接持有某一个厂商驱动**，而是持有**厂商驱动注册表** [HealthDriverRegistry]：
 * **发现**走注册表聚合，**连接**按设备的 `vendorId` 路由到对应驱动 ——
 * 新增第二个品牌时本类不用改（DEV §9.3 D-88）。
 *
 * ⚠ **文案不在这里**：状态与原因一律用枚举透传，UI 按 `wear_reason_*` 键本地化（DEV §1.6）。
 */
@Singleton
class HealthRepositoryImpl @Inject constructor(
    private val registry: HealthDriverRegistry,
    private val settings: SettingsRepository,
    private val db: GhDatabase,
) : HealthRepository {

    /** 进程级作用域：会话与新鲜度巡检都挂在它下面（@Singleton，随进程结束）。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _connection = MutableStateFlow(HealthConnection(DeviceConnectionState.IDLE))
    override val connection: StateFlow<HealthConnection> = _connection.asStateFlow()

    private val _snapshot = MutableStateFlow(HealthSnapshot())
    override val snapshot: StateFlow<HealthSnapshot> = _snapshot.asStateFlow()

    private val _boundDevice = MutableStateFlow<BoundHealthDevice?>(null)
    override val boundDevice: StateFlow<BoundHealthDevice?> = _boundDevice.asStateFlow()

    /** 原始样本流（落库用；[snapshot] 是给界面看的聚合值）。 */
    private val _samples = MutableSharedFlow<HealthSample>(extraBufferCapacity = 64)
    override val samples: Flow<HealthSample> = _samples.asSharedFlow()

    /** 当前会话；null = 未连接。 */
    private var session: DeviceSession? = null
    private var collectJob: Job? = null
    private var freshnessJob: Job? = null
    private var linkLostJob: Job? = null
    private var maintenanceJob: Job? = null
    private var reconnectJob: Job? = null

    /** 最近一次成功连接用的设备（含握手复核出的身份）—— 断链后据此重建连接。 */
    private var connectedDevice: HealthDevice? = null

    /**
     * 会话代次：每次「发起新连接 / 主动断开」都自增。
     *
     * 断链回调与重连协程都带着**发起时的代次**；用户换设备 / 主动断开后代次变了 ⇒
     * 迟到的回调一律作废（否则旧协程会把刚被主动断开的连接又拉起来）。
     */
    private var sessionEpoch: Int = 0

    /** 各能力最后一次收到的**真实样本**（新鲜度判定用，不对外暴露）。 */
    private var lastHeartRate: HealthSample? = null
    private var lastSpo2: HealthSample? = null
    private var lastBattery: HealthSample? = null

    init {
        // 读登记（**不自动连接**：连接由用户显式操作或「开始记录」触发）
        scope.launch {
            settings.settings.collectLatest { s ->
                _boundDevice.value = if (s.wearDeviceId.isEmpty()) {
                    null
                } else {
                    BoundHealthDevice(
                        deviceId = s.wearDeviceId,
                        vendorId = s.wearDeviceVendor,
                        displayName = s.wearDeviceName,
                    )
                }
            }
        }
    }

    override suspend fun discover(): DeviceDiscoveryResult = withContext(Dispatchers.IO) {
        registry.discover()
    }

    /**
     * 重连已登记的设备（App 冷启动 / 记录开始时用）。
     *
     * 登记里有设备 MAC（`wearDeviceIdentity`），驱动据此直接连（`getRemoteDevice(address)`），
     * 不必重新扫描 —— 型号与能力在连接阶段由驱动重新读取与复核。
     */
    override suspend fun connectBound(): HealthResult = withContext(Dispatchers.IO) {
        val current = settings.settings.first()
        if (current.wearDeviceId.isEmpty()) {
            return@withContext HealthResult.Failure(DeviceReason.NOT_PAIRED)
        }
        // 已经连着**同一台**设备 ⇒ 直接复用：BLE 单连接，断掉重连只会白丢一段数据
        // （记录开始时 RecordingSession 也会调这里，不能把正在用的会话踢掉）
        if (_connection.value.state == DeviceConnectionState.READY &&
            session != null &&
            connectedDevice?.deviceId == current.wearDeviceId
        ) {
            return@withContext HealthResult.Success
        }
        val device = HealthDevice(
            deviceId = current.wearDeviceId,
            vendorId = current.wearDeviceVendor,
            modelName = current.wearDeviceName,
            identity = decodeIdentity(current.wearDeviceIdentity),
            firmwareVersion = null,
            capabilities = emptySet(), // 连接阶段由驱动复核
            connection = DeviceConnectionState.IDLE,
        )
        connectAndBind(device)
    }

    override suspend fun connectAndBind(device: HealthDevice): HealthResult = withContext(Dispatchers.IO) {
        // 先断开旧会话（v1 只绑定一台 ⇒ 换设备即替换）
        disconnectQuietly()
        val epoch = beginEpoch()
        _connection.value = HealthConnection(
            state = DeviceConnectionState.CONNECTING,
            deviceName = device.modelName,
        )
        // 按厂商路由到对应驱动（多厂商注册表）：没有该厂商的驱动 ⇒ 不支持
        // ⚠ `vendorId` 现在**可空**（null = 尚未认领）：T2 引入「探测认领」流程前，
        //   已登记 / 已发现的设备都带 vendorId ⇒ 这里**显式判空**并给出可解释的原因
        //   （T2 之后这里会变成「认领失败 ⇒ NO_SUPPORTED_DRIVER」）。
        val vendorId = device.vendorId
        if (vendorId == null) {
            Timber.w("设备尚未认领（vendorId=null），按无驱动处理")
            _connection.value = HealthConnection(
                state = DeviceConnectionState.UNAVAILABLE,
                reason = DeviceReason.NO_SUPPORTED_DRIVER,
                deviceName = device.modelName,
            )
            return@withContext HealthResult.Failure(DeviceReason.NO_SUPPORTED_DRIVER)
        }
        val driver = registry.driverFor(vendorId)
        if (driver == null) {
            Timber.w("没有该厂商的驱动（vendorId=%s），按不支持处理", vendorId)
            _connection.value = HealthConnection(
                state = DeviceConnectionState.UNAVAILABLE,
                reason = DeviceReason.UNSUPPORTED,
                deviceName = device.modelName,
            )
            return@withContext HealthResult.Failure(DeviceReason.UNSUPPORTED)
        }
        try {
            val opened = driver.connect(device)
            bindSession(opened, epoch)
            // 登记（身份标识本地留存、不导出 —— SettingsBackupMapper 是显式白名单）
            // ⚠ 用握手后的设备：MAC 以设备自述为准，固件 / 能力也已复核
            // ⚠ 厂商取**会话认领的** vendorId（`DeviceSession.vendorId`，恒非空）
            //   而不是 `opened.device.vendorId`（**可空** = 尚未认领）
            settings.setWearDevice(
                id = opened.device.deviceId,
                vendor = opened.vendorId,
                name = opened.device.modelName,
                identity = encodeIdentity(opened.device.identity),
            )
            _boundDevice.value = BoundHealthDevice(
                deviceId = opened.device.deviceId,
                vendorId = opened.vendorId,
                displayName = opened.device.modelName,
            )
            HealthResult.Success
        } catch (e: DeviceConnectionException) {
            Timber.w(e, "健康设备连接失败 reason=%s", e.reason)
            _connection.value = HealthConnection(
                state = DeviceConnectionState.UNAVAILABLE,
                reason = e.reason,
                deviceName = device.modelName,
            )
            HealthResult.Failure(e.reason)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.e(t, "健康设备连接异常")
            _connection.value = HealthConnection(
                state = DeviceConnectionState.UNAVAILABLE,
                reason = DeviceReason.UNKNOWN,
                deviceName = device.modelName,
            )
            HealthResult.Failure(DeviceReason.UNKNOWN)
        }
    }

    override suspend fun disconnect(): HealthResult = withContext(Dispatchers.IO) {
        disconnectQuietly()
        _connection.value = HealthConnection(DeviceConnectionState.IDLE)
        HealthResult.Success
    }

    override suspend fun unbind(): HealthResult = withContext(Dispatchers.IO) {
        disconnectQuietly()
        settings.clearWearDevice()
        _boundDevice.value = null
        _connection.value = HealthConnection(DeviceConnectionState.IDLE)
        // ⚠ 已写入行程的健康样本**不受影响**（数据属于行程，不属于设备，F-WEAR-19）
        HealthResult.Success
    }

    override suspend fun healthSummary(tripId: String): HealthSummary? = withContext(Dispatchers.IO) {
        val samples = db.healthSampleDao().byTripId(tripId)
        if (samples.isEmpty()) return@withContext null

        val byCapability = samples.groupBy { HealthCapability.fromWire(it.capability) }

        fun summaryOf(capability: HealthCapability): MetricSummary? {
            val values = byCapability[capability]?.map { it.value } ?: return null
            if (values.isEmpty()) return null
            return MetricSummary(
                average = values.average(),
                max = values.max(),
                min = values.min(),
                count = values.size,
            )
        }

        HealthSummary(
            // 来源设备名从**登记**解析（设备已解绑 ⇒ null，样本与统计照常返回；D-82）
            deviceName = _boundDevice.value?.displayName,
            heartRate = summaryOf(HealthCapability.HEART_RATE),
            spo2 = summaryOf(HealthCapability.SPO2),
            series = samples
                .filter { HealthCapability.fromWire(it.capability) == HealthCapability.HEART_RATE }
                .map { HealthPoint(tripId, HealthCapability.HEART_RATE, it.timestamp, it.value) },
        )
    }

    // —— 内部 ——

    /** 开一个新代次（发起连接时用）。 */
    private fun beginEpoch(): Int {
        sessionEpoch++
        return sessionEpoch
    }

    /**
     * 把一次成功建立的连接接上：置 READY → 订阅样本 → 巡检新鲜度 → 听断链 → 开测量 + 维护。
     */
    private fun bindSession(opened: DeviceSession, epoch: Int) {
        session = opened
        connectedDevice = opened.device
        _connection.value = HealthConnection(
            state = DeviceConnectionState.READY,
            deviceName = opened.device.modelName,
        )
        startCollecting(opened, epoch)
    }

    /** 订阅设备样本流，刷新实时快照。 */
    private fun startCollecting(opened: DeviceSession, epoch: Int) {
        collectJob?.cancel()
        collectJob = scope.launch {
            opened.samples().collect { sample ->
                // 原始样本先外发（落库侧按 10 秒降采样），再更新界面快照
                _samples.emit(sample)
                onSample(sample)
            }
        }
        startFreshnessWatch()
        watchLinkLost(opened, epoch)
        startMaintenance(opened, epoch)
        // 开测量（suspend + 串行写 BLE）⇒ 不阻塞建立连接；失败只记日志，不影响 READY
        scope.launch { armMeasurements(opened) }
    }

    /**
     * **开测量 / 续开测量 / 顺带刷电量**。
     *
     * ⚠ 这是「拿到真机能不能看到数」的关键一步：能力位图只说明**声称支持**，
     * 心率 `0x14`（窗口 180 s）与血氧 `0x3E` 不主动开 ⇒ 设备**一条数据都不推**。
     */
    private suspend fun armMeasurements(opened: DeviceSession) {
        val capabilities = opened.device.capabilities
        MeasurementArmingPolicy.targets(capabilities).forEach { capability ->
            val started = runCatching { opened.startMeasurement(capability) }.getOrDefault(false)
            if (started) {
                Timber.i("已开启 %s 测量", capability)
            } else {
                Timber.w("开启 %s 测量失败（能力位图 = %s）", capability, capabilities)
            }
        }
        if (MeasurementArmingPolicy.shouldRefreshBattery(capabilities)) {
            runCatching { opened.startMeasurement(HealthCapability.BATTERY) }
        }
    }

    /**
     * 窗口续开 + 电量刷新（每 [DeviceSession.measurementRenewalMs] 一次）。
     *
     * 没有窗口概念的驱动（标准 BLE 服务自己推）⇒ 不启动维护协程。
     */
    private fun startMaintenance(opened: DeviceSession, epoch: Int) {
        maintenanceJob?.cancel()
        maintenanceJob = null
        val renewalMs = opened.measurementRenewalMs ?: return
        maintenanceJob = scope.launch {
            while (isActive) {
                delay(renewalMs)
                if (epoch != sessionEpoch) return@launch
                armMeasurements(opened)
            }
        }
    }

    /** 听断链信号 ⇒ 交给 [onLinkLost]（重连策略在那边）。 */
    private fun watchLinkLost(opened: DeviceSession, epoch: Int) {
        linkLostJob?.cancel()
        linkLostJob = scope.launch {
            opened.linkLost.collect { onLinkLost(opened, epoch) }
        }
    }

    /**
     * 断链处理：**指标立刻置「—」**（不显示冻结值，F-WEAR-11）→ UI 置「重连中」→ 退避重连。
     *
     * 重连成功会重新走一遍驱动的握手（时间同步 + 能力复核，§6.1 / §6.2），
     * 然后重新订阅样本、重新开测量。
     */
    private fun onLinkLost(opened: DeviceSession, epoch: Int) {
        // 代次不符 / 不是当前会话 ⇒ 迟到的旧回调，忽略
        if (epoch != sessionEpoch || session !== opened) return
        val device = connectedDevice ?: return
        Timber.w("健康设备断链（epoch=%d），开始退避重连", epoch)
        stopSession()
        _connection.value = HealthConnection(
            state = DeviceConnectionState.RECONNECTING,
            deviceName = device.modelName,
        )
        reconnectJob?.cancel()
        reconnectJob = scope.launch { reconnect(device, epoch) }
    }

    /**
     * 退避重连（[ReconnectPolicy]）：成功即恢复采集，耗尽则置 `UNAVAILABLE`。
     *
     * @param epoch 发起重连时的代次；期间用户换设备 / 主动断开 ⇒ 立刻放弃。
     */
    private suspend fun reconnect(device: HealthDevice, epoch: Int) {
        var attempt = 0
        while (ReconnectPolicy.shouldRetry(attempt)) {
            if (epoch != sessionEpoch) return
            delay(ReconnectPolicy.backoffMs(attempt))
            if (epoch != sessionEpoch) return
            // 按厂商路由到对应驱动（多厂商注册表）
            // ⚠ `vendorId` 现在**可空**（null = 尚未认领）⇒ 这里显式收口：
            //   没有厂商就没有驱动可找 ⇒ 与「厂商驱动不在注册表里」同等处理。
            //   （T2 引入认领流程后，这里会变成「认领失败 ⇒ NO_SUPPORTED_DRIVER」。）
            val vendorId = connectedDevice?.vendorId ?: device.vendorId
            val driver = vendorId?.let { registry.driverFor(it) }
            if (driver == null) {
                // 厂商驱动不在注册表里 ⇒ 无从重连 ⇒ 与「重连耗尽」同等处理
                Timber.w("健康设备重连找不到厂商驱动（vendorId=%s），置为不可用", vendorId)
                markUnavailable(device)
                return
            }
            try {
                val opened = driver.connect(device)
                if (epoch != sessionEpoch) {
                    // 连接期间用户换设备 / 主动断开了 ⇒ 这个新会话没人要
                    runCatching { opened.close() }
                    return
                }
                Timber.i("健康设备重连成功（第 %d 次尝试）", attempt + 1)
                bindSession(opened, epoch)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                attempt++
                Timber.w(t, "健康设备重连失败（第 %d/%d 次）", attempt, ReconnectPolicy.MAX_ATTEMPTS)
            }
        }
        if (epoch != sessionEpoch) return
        // 能走到这里说明「刚才是连上过的」⇒ 不可能是「绑在别的手机上」：
        // 最贴近事实的原因是设备不再工作（离开范围 / 没电 / 关机，§6.3）
        Timber.w("健康设备重连耗尽（%d 次），置为不可用", ReconnectPolicy.MAX_ATTEMPTS)
        markUnavailable(device)
    }

    /** 置为不可用（[DeviceReason.DEVICE_NOT_POWERED]）：**重连耗尽 / 驱动缺失共用**这一条失败路径。 */
    private fun markUnavailable(device: HealthDevice) {
        _connection.value = HealthConnection(
            state = DeviceConnectionState.UNAVAILABLE,
            reason = DeviceReason.DEVICE_NOT_POWERED,
            deviceName = device.modelName,
        )
    }

    private fun onSample(sample: HealthSample) {
        val value = sample.value
        // 未上报（null）⇒ **不更新**，UI 继续显示「—」（绝不显示 0 冒充，PRD F-WEAR-11）
        if (value == null) return
        when (sample.capability) {
            HealthCapability.HEART_RATE -> {
                lastHeartRate = sample
                _snapshot.value = _snapshot.value.copy(heartRateBpm = value)
            }
            HealthCapability.SPO2 -> {
                lastSpo2 = sample
                _snapshot.value = _snapshot.value.copy(spo2Percent = value)
            }
            HealthCapability.BATTERY -> {
                lastBattery = sample
                _snapshot.value = _snapshot.value.copy(batteryPercent = value.toInt())
            }
            else -> Unit // DEVICE_INFO / UNKNOWN 不是数值指标
        }
    }

    /**
     * 新鲜度巡检：值过期就**置空**（UI 显示「—」）。
     *
     * ⚠ 设备停发时不能让最后一个值**冻结**在界面上（PRD F-WEAR-11 明令禁止冻结值）。
     * ⚠ 电量是**慢变量**：同样走新鲜度，但窗口放宽到 [BATTERY_MAX_AGE_MS]（5 分钟），
     * 配合 [startMaintenance] 的周期刷新，不会每 30 秒闪一次「—」。
     */
    private fun startFreshnessWatch() {
        freshnessJob?.cancel()
        freshnessJob = scope.launch {
            while (isActive) {
                delay(FRESHNESS_CHECK_INTERVAL_MS)
                val now = System.currentTimeMillis()
                val current = _snapshot.value
                val next = current.copy(
                    heartRateBpm = current.heartRateBpm
                        .takeIf { FreshnessPolicy.isFresh(lastHeartRate, now, FRESHNESS_MAX_AGE_MS) },
                    spo2Percent = current.spo2Percent
                        .takeIf { FreshnessPolicy.isFresh(lastSpo2, now, FRESHNESS_MAX_AGE_MS) },
                    batteryPercent = current.batteryPercent
                        .takeIf { FreshnessPolicy.isFresh(lastBattery, now, BATTERY_MAX_AGE_MS) },
                )
                if (next != current) _snapshot.value = next
            }
        }
    }

    /**
     * 停采集 / 巡检 / 维护并关闭会话，清空快照。
     *
     * ⚠ **保留 [connectedDevice]**：断链重连还要靠它重建连接。
     */
    private fun stopSession() {
        collectJob?.cancel()
        collectJob = null
        freshnessJob?.cancel()
        freshnessJob = null
        maintenanceJob?.cancel()
        maintenanceJob = null
        session?.let { runCatching { it.close() } }
        session = null
        lastHeartRate = null
        lastSpo2 = null
        lastBattery = null
        _snapshot.value = HealthSnapshot()
    }

    /** 主动断开：停一切、作废旧代次（迟到的回调与重连协程全部失效）。 */
    private fun disconnectQuietly() {
        sessionEpoch++
        linkLostJob?.cancel()
        linkLostJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        stopSession()
        connectedDevice = null
    }

    /** 身份标识编码成单串存登记（**本地留存、不导出**）。 */
    private fun encodeIdentity(identity: DeviceIdentity?): String {
        if (identity == null) return ""
        return listOf(
            identity.address.orEmpty(),
            identity.serial.orEmpty(),
            identity.vendorCode.orEmpty(),
            identity.productCode.orEmpty(),
        ).joinToString("|")
    }

    /** [encodeIdentity] 的逆操作（重连时用它还原地址）。 */
    private fun decodeIdentity(encoded: String): DeviceIdentity? {
        if (encoded.isBlank()) return null
        val parts = encoded.split("|")
        fun part(i: Int): String? = parts.getOrNull(i)?.takeIf { it.isNotEmpty() }
        val address = part(0)
        val serial = part(1)
        val vendorCode = part(2)
        val productCode = part(3)
        if (address == null && serial == null && vendorCode == null && productCode == null) return null
        return DeviceIdentity(
            address = address,
            serial = serial,
            vendorCode = vendorCode,
            productCode = productCode,
        )
    }

    private companion object {
        /** 新鲜度上限：超过这个时间没收到新样本 ⇒ 值置空。 */
        const val FRESHNESS_MAX_AGE_MS = 30_000L
        const val FRESHNESS_CHECK_INTERVAL_MS = 5_000L

        /**
         * 电量单独一只钟：电量是慢变量，30 秒就闪「—」纯属噪音；
         * 5 分钟窗口配合窗口续开时的顺带刷新（150 s 一次）⇒ 一直在有效期内。
         */
        const val BATTERY_MAX_AGE_MS = 5 * 60_000L
    }
}
