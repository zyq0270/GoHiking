package com.gohiking.core.wearable.driver.standard

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceConnectionException
import com.gohiking.core.wearable.driver.DeviceDiscoveryResult
import com.gohiking.core.wearable.driver.DeviceSession
import com.gohiking.core.wearable.driver.HealthDriver
import com.gohiking.core.wearable.driver.ble.AdvertisedServiceMatcher
import com.gohiking.core.wearable.driver.ble.AndroidBleGattClient
import com.gohiking.core.wearable.driver.ble.BleBondedDeviceScanner
import com.gohiking.core.wearable.driver.ble.BleBondedHit
import com.gohiking.core.wearable.driver.ble.BleCharacteristicSpec
import com.gohiking.core.wearable.driver.ble.BleDeviceMatcher
import com.gohiking.core.wearable.driver.ble.BleGattClient
import com.gohiking.core.wearable.driver.ble.BleScanner
import com.gohiking.core.wearable.driver.ble.NameFragmentMatcher
import com.gohiking.core.wearable.driver.ble.StandardBleUuids
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject

/**
 * **标准 BLE 心率服务（HRS）驱动** —— 第一个**标准 BLE 服务**驱动。
 *
 * 标准服务 `0x180D` / 心率测量特征值 `0x2A37`（Bluetooth SIG 分配号 ⇒ 厂商无关）。
 *
 * ## 与 JRing 私有协议驱动的三点不同
 *
 * 1. **发现有两个来源**：扫描（能广播的设备）+ **已配对设备枚举**（标准 BLE 手表通常
 *    **不可发现** ⇒ 扫不到，只能从 bond 列表拿）。
 * 2. **没有设备时钟** ⇒ 不做时间同步，样本的 `measuredAtMs` 恒为 null（D-77 ③）。
 * 3. **没有测量窗口** ⇒ `measurementRenewalMs = null`，不启续开协程（D-87 ②）。
 *
 * ⚠ **本类通过 `di/BluetoothModule` 的 `@Binds @IntoSet` 进入厂商驱动注册表**
 * ⇒ 新增驱动只加一条 `@Binds`，编排层（`:core:data`）一行不用改（D-88）。
 *
 * @property context 应用上下文（BLE 入口；Hilt 注入）。
 * @property scanner 扫描器（默认真机扫描）。
 * @property bondedScanner 已配对设备枚举器（标准设备常常只能靠它）。
 */
class StandardHrsDriver(
    private val context: Context,
    private val scanner: BleScanner,
    private val bondedScanner: BleBondedDeviceScanner,
) : HealthDriver {

    /**
     * Hilt 注入入口（生产路径）。
     *
     * ⚠ 与 `JringHealthDriver` 同款拆法：主构造器**不带默认值**（Kotlin 的默认值是编译期
     * 展开，Dagger 仍要求全部绑定 ⇒ 带默认值会 `MissingBinding`）。
     */
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context = context,
        scanner = BleScanner(context),
        bondedScanner = BleBondedDeviceScanner(context),
    )

    override val vendorId: String = StandardHrsDiscovery.VENDOR_ID

    /**
     * 发现：**扫描 + 已配对枚举**两源合并（按地址去重）。
     *
     * **不抛异常**（§5 / §6.3）：权限缺失 ⇒ `PERMISSION_MISSING`；蓝牙关 ⇒ `ADAPTER_OFF`；
     * 都没找到 ⇒ `NOT_DISCOVERABLE`。
     */
    override suspend fun discover(): DeviceDiscoveryResult {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return DeviceDiscoveryResult(emptyList(), DeviceReason.UNSUPPORTED)
        when (val adapterState = adapterState(adapter)) {
            AdapterState.OFF -> return DeviceDiscoveryResult(emptyList(), DeviceReason.ADAPTER_OFF)
            AdapterState.NO_PERMISSION -> {
                return DeviceDiscoveryResult(emptyList(), DeviceReason.PERMISSION_MISSING)
            }
            AdapterState.READY -> Unit
        }

        // ① 扫描 与 ② 已配对枚举 **并发**（v1.39 / D-90 订正）：
        //    串行时本驱动自身要等「扫描 8 s + 枚举 ~10 s」⇒ 并发后 = max(8, 10) ≈ 10 s。
        //    ⚠ 并发的已知取舍：扫描与 GATT 连接会互相争抢射频（有意接受 —— 总耗时远好于串行）。
        val (scanResult, bondedOutcome) = coroutineScope {
            val scanDeferred = async { scanner.scan(SCAN_MATCHER, SCAN_TIMEOUT_MS) }
            val bondedDeferred = async {
                try {
                    BondedOutcome(hits = bondedScanner.enumerate(adapter), failure = null)
                } catch (e: SecurityException) {
                    Timber.w(e, "已配对设备枚举被拒：权限可能已被撤销")
                    BondedOutcome(hits = emptyList(), failure = DeviceReason.PERMISSION_MISSING)
                }
            }
            scanDeferred.await() to bondedDeferred.await()
        }

        // ③ 合并去重（扫描在前 ⇒ 先到先得）
        val devices = StandardHrsDiscovery.merge(
            scanResult.hits,
            bondedOutcome.hits,
            vendorId,
        )
        if (devices.isNotEmpty()) {
            return DeviceDiscoveryResult(devices = devices, failure = null)
        }

        // ④ 都没找到 ⇒ 取优先级最高的失败原因（都没给原因 ⇒ NOT_DISCOVERABLE）
        return DeviceDiscoveryResult(
            devices = emptyList(),
            failure = StandardHrsDiscovery.failureReason(
                scanResult.failure,
                bondedOutcome.failure,
            ),
        )
    }

    /** 已配对枚举的结果（**失败原因也要带出来**：权限缺失不能退化成「扫不到」）。 */
    private data class BondedOutcome(
        val hits: List<BleBondedHit>,
        val failure: DeviceReason?,
    )

    /**
     * 连接并建立会话。
     *
     * 流程：连接 → 服务发现 → 找 `0x180D` / `0x2A37` → 订阅（写 CCCD）→ **等首帧**。
     *
     * ⚠ **连接成功 ≠ 有数据**（与 JRing 握手口径一致，D-87 ①：不开测量则一条数据都不推）
     * ⇒ 等不到首帧就当连接失败（否则界面永远「—」而所有门禁都是绿的 —— 沉默失败）。
     *
     * @throws DeviceConnectionException 连接失败（带 [DeviceReason]，文案由 UI 层映射）。
     */
    override suspend fun connect(device: HealthDevice): DeviceSession {
        val address = device.identity?.address
            ?: throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "设备没有地址")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "没有蓝牙适配器")
        when (adapterState(adapter)) {
            AdapterState.OFF -> throw DeviceConnectionException(DeviceReason.ADAPTER_OFF, "蓝牙未开启")
            AdapterState.NO_PERMISSION -> {
                throw DeviceConnectionException(DeviceReason.PERMISSION_MISSING, "蓝牙权限缺失")
            }
            AdapterState.READY -> Unit
        }

        val bluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw DeviceConnectionException(DeviceReason.NOT_PAIRED, "蓝牙地址非法")
        }

        val client = AndroidBleGattClient(context, bluetoothDevice)
        if (!client.connect()) {
            client.close()
            // 与 JRing 同款口径：连不上 ⇒ 多半是绑在别的手机上（§6.3「给出可解释的原因」）
            throw DeviceConnectionException(
                DeviceReason.NOT_BOUND_TO_THIS_PHONE,
                "GATT 连接失败",
            )
        }

        val catalog = client.catalog
        val hasService = catalog?.service(StandardBleUuids.HEART_RATE_SERVICE) != null
        val hasMeasurement = catalog?.find(MEASUREMENT_SPEC) != null
        if (!hasService || !hasMeasurement) {
            client.close()
            throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "设备没有标准心率服务")
        }

        val firstFrame = awaitFirstFrame(client)
        if (firstFrame == null) {
            client.close()
            throw DeviceConnectionException(DeviceReason.UNSUPPORTED, "已连接但没有收到心率数据")
        }

        val connected = device.copy(
            // 能力复核：本驱动只支持心率（**不谎报电量** —— HRS 没有电量）
            capabilities = setOf(HealthCapability.HEART_RATE),
            connection = DeviceConnectionState.READY,
        )
        return HrsSession(
            device = connected,
            client = client,
            spec = MEASUREMENT_SPEC,
            firstFrame = firstFrame,
        )
    }

    /**
     * 订阅并**等首帧**。
     *
     * ⚠ **必须先挂上收集者再订阅**：通知流是 `replay = 0` 的热流 ⇒ 订阅与收集之间
     * 漏掉的那一帧就永远拿不到 ⇒ 收集者先起（`UNDISPATCHED`），再写 CCCD。
     *
     * @return 首帧字节；订阅失败 / 超时 ⇒ null。
     */
    private suspend fun awaitFirstFrame(client: BleGattClient): ByteArray? = coroutineScope {
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            client.notifications(MEASUREMENT_SPEC).first()
        }
        try {
            if (!client.subscribe(MEASUREMENT_SPEC)) {
                null
            } else {
                withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) { pending.await() }
            }
        } finally {
            pending.cancel()
        }
    }

    /** 适配器状态（权限被撤销时 `isEnabled` 也会抛 `SecurityException`）。 */
    @SuppressLint("MissingPermission")
    private fun adapterState(adapter: BluetoothAdapter): AdapterState = try {
        if (adapter.isEnabled) AdapterState.READY else AdapterState.OFF
    } catch (e: SecurityException) {
        AdapterState.NO_PERMISSION
    }

    private enum class AdapterState {
        /** 蓝牙已开启。 */
        READY,

        /** 蓝牙未开启。 */
        OFF,

        /** 运行时权限缺失。 */
        NO_PERMISSION,
    }

    private companion object {

        /**
         * 扫描指纹：**广播里带 HRS 服务**，或**名字里带「heart rate」**。
         *
         * ⚠ 很多标准 HRS 设备**不在广播里带服务 UUID** ⇒ 只认服务 UUID 会漏掉一大半；
         * 名字才是这类设备的线索。已配对枚举是更可靠的那条路（标准设备常常不可发现）。
         */
        val SCAN_MATCHER: BleDeviceMatcher = BleDeviceMatcher.anyOf(
            AdvertisedServiceMatcher(StandardBleUuids.HEART_RATE_SERVICE),
            NameFragmentMatcher("heart rate"),
            NameFragmentMatcher("heartrate"),
        )

        /** 心率测量特征值（notify + 写 CCCD）。 */
        val MEASUREMENT_SPEC: BleCharacteristicSpec = BleCharacteristicSpec(
            uuid = StandardBleUuids.HEART_RATE_MEASUREMENT,
            notifiable = true,
            requiresCccd = true,
        )

        /** 扫描时长（毫秒）。 */
        const val SCAN_TIMEOUT_MS: Long = 8_000L

        /** 等首帧的超时（毫秒）—— HRS 设备通常 1 Hz 推帧。 */
        const val FIRST_FRAME_TIMEOUT_MS: Long = 10_000L
    }
}
