package com.gohiking.core.wearable.driver.ble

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
 * BLE 扫描（`BluetoothLeScanner` 封装，**厂商无关**）。
 *
 * 只做「扫 → 按 [BleDeviceMatcher] 过滤 → 收集命中」这一段机械活；
 * **厂商指纹由调用方给的 matcher 决定**（各厂商驱动 / 标准服务驱动各带自己的 matcher）。
 *
 * ⚠ 扫描**不得阻塞 UI 线程**（§9.0.5）。
 */
class BleScanner(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * 扫描 [timeoutMs] 毫秒并收集**命中 [matcher] 指纹**的设备。
     *
     * 权限被撤销 ⇒ [DeviceReason.PERMISSION_MISSING]；蓝牙关闭 ⇒ [DeviceReason.ADAPTER_OFF]；
     * 没扫到 ⇒ [DeviceReason.NOT_DISCOVERABLE]。
     *
     * **不抛异常** —— 失败一律用 [DeviceReason] 表达（与 `HealthDriver.discover()` 同一口径）。
     */
    @SuppressLint("MissingPermission")
    suspend fun scan(matcher: BleDeviceMatcher, timeoutMs: Long): BleScanResult {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return BleScanResult(emptyList(), DeviceReason.UNSUPPORTED)
        if (!adapter.isEnabled) {
            return BleScanResult(emptyList(), DeviceReason.ADAPTER_OFF)
        }
        val scanner = adapter.bluetoothLeScanner
            ?: return BleScanResult(emptyList(), DeviceReason.UNSUPPORTED)

        val collected = LinkedHashMap<String, BleScanHit>()
        return try {
            withTimeoutOrNull(timeoutMs) {
                scanFlow(scanner, matcher).collect { hit -> collected[hit.address] = hit }
            }
            BleScanResult(
                hits = collected.values.toList(),
                failure = if (collected.isEmpty()) DeviceReason.NOT_DISCOVERABLE else null,
            )
        } catch (e: SecurityException) {
            Timber.w(e, "BLE 扫描被拒：权限可能已被撤销")
            BleScanResult(emptyList(), DeviceReason.PERMISSION_MISSING)
        }
    }

    @SuppressLint("MissingPermission")
    private fun scanFlow(scanner: BluetoothLeScanner, matcher: BleDeviceMatcher): Flow<BleScanHit> =
        callbackFlow {
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    toHit(result, matcher)?.let { hit -> trySend(hit) }
                }

                override fun onBatchScanResults(results: MutableList<ScanResult>) {
                    results.forEach { result -> toHit(result, matcher)?.let { hit -> trySend(hit) } }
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

    /** 命中 [matcher] 才转成 hit（广播里的服务 UUID / 厂商数据都带进 hit，供 matcher 判定）。 */
    @SuppressLint("MissingPermission")
    private fun toHit(result: ScanResult, matcher: BleDeviceMatcher): BleScanHit? {
        val address = result.device.address ?: return null
        val advertisedName = result.scanRecord?.deviceName ?: result.device.name
        val hit = BleScanHit(
            address = address,
            name = advertisedName,
            rssi = result.rssi,
            serviceUuids = result.scanRecord?.serviceUuids?.map { parcelUuid ->
                parcelUuid.uuid.toString()
            } ?: emptyList(),
            manufacturerData = readManufacturerData(result),
        )
        return if (matcher.matches(hit)) hit else null
    }

    /** 广播里的厂商私有数据（companyId → 字节）。 */
    @SuppressLint("MissingPermission")
    private fun readManufacturerData(result: ScanResult): Map<Int, ByteArray> {
        val sparse = result.scanRecord?.manufacturerSpecificData ?: return emptyMap()
        val map = LinkedHashMap<Int, ByteArray>()
        for (index in 0 until sparse.size()) {
            val companyId = sparse.keyAt(index)
            val payload = sparse.valueAt(index) ?: continue
            map[companyId] = payload
        }
        return map
    }
}
