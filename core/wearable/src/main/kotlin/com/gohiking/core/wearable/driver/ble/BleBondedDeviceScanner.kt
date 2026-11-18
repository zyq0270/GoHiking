package com.gohiking.core.wearable.driver.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import timber.log.Timber

/**
 * **已配对设备枚举**（Android）—— SPI 要求的「发现两种来源」之一（`HealthDriver.kt`）。
 *
 * ## 为什么要有这个
 *
 * **标准 BLE 手表通常不可发现**（不广播 ⇒ 扫描扫不到），只能从系统 bond 列表拿；
 * 华为手表已 BR/EDR 配对，同理。这件事**对每个驱动都有用** ⇒ 做成通用层能力，
 * 不在每个驱动里各写一遍。
 *
 * ## 行为
 *
 * 1. 取 `adapter.bondedDevices`；
 * 2. **逐个**：用 [AndroidBleGattClient] 连接 ⇒ 成功则取 `catalog` ⇒ **立即 close()**；
 * 3. 连接失败 / 不支持 LE 的设备**跳过**（**不抛异常**）。
 *
 * ⚠ **必须逐个连完就断**：BLE 是**单连接**资源，连着不放会把 JRing / 其它设备挤掉。
 * ⚠ **只试 LE / DUAL 设备**：`bondedDevice.type` 为 `DEVICE_TYPE_LE` 或 `DEVICE_TYPE_DUAL`
 * 才尝试 —— 纯 BR/EDR 设备（耳机 / 音响 / 车机）连了也白连。
 *
 * ## 日志（**关键取证**）
 *
 * 每个枚举到的设备都会打一行 `wearable.gatt.catalog` 日志（含设备暴露的**全部**服务与特征）——
 * 这是判断「某品牌走 GATT 还是 RFCOMM」的唯一依据。真机取法：
 * `adb logcat -d | Select-String "wearable.gatt.catalog"`。
 */
class BleBondedDeviceScanner(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * 枚举已配对设备（逐个连完就断）。
     *
     * @param adapter 蓝牙适配器。
     * @return 成功连上并枚举到目录的设备（**连接失败的设备不在结果里**）。
     *
     * @throws SecurityException **整体级别的权限缺失**（读 `bondedDevices` 需要
     *   `BLUETOOTH_CONNECT`）⇒ 由调用方翻译成 `DeviceReason.PERMISSION_MISSING`。
     *   ⚠ **单台设备**的连接失败**不抛异常**（跳过即可）。
     */
    @SuppressLint("MissingPermission")
    suspend fun enumerate(adapter: BluetoothAdapter): List<BleBondedHit> {
        val bonded = adapter.bondedDevices
        val hits = mutableListOf<BleBondedHit>()
        for (device in bonded) {
            val name = readName(device)
            if (!device.supportsLe()) {
                // 纯 BR/EDR 设备（耳机 / 音响 / 车机）⇒ 没有 GATT 目录，只留一行日志
                logCatalog(device.address, name, null)
                continue
            }
            val catalog = probeCatalog(device)
            logCatalog(device.address, name, catalog)
            if (catalog != null) {
                hits += BleBondedHit(address = device.address, name = name, catalog = catalog)
            }
        }
        return hits
    }

    /**
     * 连一次、拿目录、**立刻断开**。
     *
     * @return 服务目录；连不上 ⇒ null。
     */
    private suspend fun probeCatalog(device: BluetoothDevice): BleGattServiceCatalog? {
        val client = AndroidBleGattClient(appContext, device)
        var catalog: BleGattServiceCatalog? = null
        try {
            if (client.connect()) {
                catalog = client.catalog
            }
        } catch (e: SecurityException) {
            Timber.w(e, "已配对设备连接被拒")
        } finally {
            // ⚠ BLE 单连接 ⇒ 连完必须立刻断，否则把别的设备挤掉
            client.close()
        }
        return catalog
    }

    /** 设备名（读名字需要 `BLUETOOTH_CONNECT` ⇒ 兜住 `SecurityException`）。 */
    @SuppressLint("MissingPermission")
    private fun readName(device: BluetoothDevice): String? = try {
        device.name
    } catch (e: SecurityException) {
        null
    }

    /** 只试 **LE / DUAL** 设备（纯 BR/EDR 连了也白连）。 */
    @SuppressLint("MissingPermission")
    private fun BluetoothDevice.supportsLe(): Boolean =
        type == BluetoothDevice.DEVICE_TYPE_LE || type == BluetoothDevice.DEVICE_TYPE_DUAL

    /**
     * 打一行 `wearable.gatt.catalog` 日志（**关键字固定** ⇒ 可直接 grep）。
     *
     * 格式：
     * ```
     * wearable.gatt.catalog device=24:81:C7:5E:80:2D name=HUAWEI WATCH GT 3 Pro-02D service=0000180d-...,... chars=00002a37-...(notify),...
     * ```
     */
    private fun logCatalog(
        address: String,
        name: String?,
        catalog: BleGattServiceCatalog?,
    ) {
        val services = catalog?.services?.joinToString(",") { it.normalizedUuid }.orEmpty()
        val chars = catalog?.characteristics?.joinToString(",") { renderCharacteristic(it) }.orEmpty()
        Timber.i("wearable.gatt.catalog device=$address name=${name.orEmpty()} service=$services chars=$chars")
    }

    /** `uuid(标志位)` —— 标志位：read / write / notify（notify 含 indicate）。 */
    private fun renderCharacteristic(characteristic: BleGattCharacteristic): String {
        val flags = buildList {
            if (characteristic.readable) add("read")
            if (characteristic.writable) add("write")
            if (characteristic.notifiable) add("notify")
        }
        return "${characteristic.normalizedUuid}(${flags.joinToString(",")})"
    }
}
