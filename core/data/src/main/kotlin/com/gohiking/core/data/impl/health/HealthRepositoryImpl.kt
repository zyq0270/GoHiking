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
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.session.FreshnessPolicy
import javax.inject.Inject
import javax.inject.Singleton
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
 * ⚠ **文案不在这里**：状态与原因一律用枚举透传，UI 按 `wear_reason_*` 键本地化（DEV §1.6）。
 */
@Singleton
class HealthRepositoryImpl @Inject constructor(
    private val driver: HealthDriver,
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
        driver.discover()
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
        _connection.value = HealthConnection(
            state = DeviceConnectionState.CONNECTING,
            deviceName = device.modelName,
        )
        try {
            val opened = driver.connect(device)
            session = opened
            _connection.value = HealthConnection(
                state = DeviceConnectionState.READY,
                deviceName = device.modelName,
            )
            // 登记（身份标识本地留存、不导出 —— SettingsBackupMapper 是显式白名单）
            settings.setWearDevice(
                id = device.deviceId,
                vendor = device.vendorId,
                name = device.modelName,
                identity = encodeIdentity(device.identity),
            )
            _boundDevice.value = BoundHealthDevice(
                deviceId = device.deviceId,
                vendorId = device.vendorId,
                displayName = device.modelName,
            )
            startCollecting(opened)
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

    /** 订阅设备样本流，刷新实时快照。 */
    private fun startCollecting(opened: DeviceSession) {
        collectJob?.cancel()
        collectJob = scope.launch {
            opened.samples().collect { sample ->
                // 原始样本先外发（落库侧按 10 秒降采样），再更新界面快照
                _samples.emit(sample)
                onSample(sample)
            }
        }
        startFreshnessWatch()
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
                        .takeIf { FreshnessPolicy.isFresh(lastBattery, now, FRESHNESS_MAX_AGE_MS) },
                )
                if (next != current) _snapshot.value = next
            }
        }
    }

    private suspend fun disconnectQuietly() {
        collectJob?.cancel()
        collectJob = null
        freshnessJob?.cancel()
        freshnessJob = null
        session?.let { runCatching { it.close() } }
        session = null
        lastHeartRate = null
        lastSpo2 = null
        lastBattery = null
        _snapshot.value = HealthSnapshot()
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
    }
}
