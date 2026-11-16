package com.gohiking.core.wearable.driver.jring

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.gohiking.core.wearable.domain.DeviceReason
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * 一次扫描的结果。
 *
 * @property hits 命中 JRing 指纹的设备（按地址去重）。
 * @property failure 失败原因（null = 扫到了）。
 */
data class RingScanResult(
    val hits: List<RingScanHit>,
    val failure: DeviceReason?,
)

/**
 * 一次扫描命中的设备。
 *
 * @property address BLE 地址（Android 10+ 可能是随机地址 ⇒ 只用于本地生成稳定 UUID）。
 * @property name 广播名（可能为空）。
 * @property rssi 信号强度。
 */
data class RingScanHit(
    val address: String,
    val name: String?,
    val rssi: Int,
)

/**
 * BLE 扫描（JRing 指纹匹配）。
 *
 * 实测指纹（docs/BLE-RING-INTEGRATION.md §1.1）：
 * - 广播名含 `Smart_Ring`；
 * - 广播里带厂商服务 `0000fef5`；
 * - 厂商数据 companyId = `0x4A59`（'JY'）。
 *
 * ⚠ 扫描**不得阻塞 UI 线程**（§9.0.5）。
 */
class RingBleScanner(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * 扫描 [timeoutMs] 毫秒并收集**命中 JRing 指纹**的设备。
     *
     * 权限被撤销 ⇒ [DeviceReason.PERMISSION_MISSING]；蓝牙关闭 ⇒ [DeviceReason.ADAPTER_OFF]；
     * 没扫到 ⇒ [DeviceReason.NOT_DISCOVERABLE]。
     */
    @SuppressLint("MissingPermission")
    suspend fun scan(timeoutMs: Long): RingScanResult {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return RingScanResult(emptyList(), DeviceReason.UNSUPPORTED)
        if (!adapter.isEnabled) {
            return RingScanResult(emptyList(), DeviceReason.ADAPTER_OFF)
        }
        val scanner = adapter.bluetoothLeScanner
            ?: return RingScanResult(emptyList(), DeviceReason.UNSUPPORTED)

        val collected = LinkedHashMap<String, RingScanHit>()
        return try {
            withTimeoutOrNull(timeoutMs) {
                scanFlow(scanner).collect { hit -> collected[hit.address] = hit }
            }
            RingScanResult(
                hits = collected.values.toList(),
                failure = if (collected.isEmpty()) DeviceReason.NOT_DISCOVERABLE else null,
            )
        } catch (e: SecurityException) {
            Timber.w(e, "BLE 扫描被拒：权限可能已被撤销")
            RingScanResult(emptyList(), DeviceReason.PERMISSION_MISSING)
        }
    }

    @SuppressLint("MissingPermission")
    private fun scanFlow(scanner: BluetoothLeScanner): Flow<RingScanHit> = callbackFlow {
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                toHit(result)?.let { hit -> trySend(hit) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { result -> toHit(result)?.let { hit -> trySend(hit) } }
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, callback)
        awaitClose {
            try {
                scanner.stopScan(callback)
            } catch (e: SecurityException) {
                Timber.w(e, "停止扫描被拒")
            }
        }
    }

    /** 命中 JRing 指纹才转成 hit。 */
    @SuppressLint("MissingPermission")
    private fun toHit(result: ScanResult): RingScanHit? {
        val address = result.device.address ?: return null
        val advertisedName = result.scanRecord?.deviceName ?: result.device.name
        if (!matchesRing(RingScanHit(address, advertisedName, result.rssi), result.scanRecord)) {
            return null
        }
        return RingScanHit(address = address, name = advertisedName, rssi = result.rssi)
    }

    companion object {

        /** 厂商数据 companyId（'JY'）。 */
        const val COMPANY_ID_JY: Int = 0x4A59

        /** 广播名里出现的型号片段。 */
        const val NAME_FRAGMENT: String = "smart_ring"

        /** 广播名的另一种写法（带空格）。 */
        const val NAME_FRAGMENT_SPACED: String = "smart ring"

        /**
         * 判断一次扫描结果是不是 JRing 设备。
         *
         * 判据（任一命中即可）：广播名含 `Smart_Ring` / 广播带厂商服务 `0000fef5` /
         * 厂商数据 companyId = `0x4A59`。
         */
        @SuppressLint("MissingPermission")
        fun matchesRing(hit: RingScanHit, record: android.bluetooth.le.ScanRecord?): Boolean {
            val lowerName = hit.name?.lowercase()
            if (lowerName != null &&
                (lowerName.contains(NAME_FRAGMENT) || lowerName.contains(NAME_FRAGMENT_SPACED))
            ) {
                return true
            }
            if (record == null) return false
            val hasVendorService = record.serviceUuids?.any { parcelUuid ->
                parcelUuid.uuid == RingGattAttributes.MANUFACTURER_SERVICE_UUID
            } == true
            if (hasVendorService) return true
            return record.manufacturerSpecificData?.get(COMPANY_ID_JY) != null
        }
    }
}
