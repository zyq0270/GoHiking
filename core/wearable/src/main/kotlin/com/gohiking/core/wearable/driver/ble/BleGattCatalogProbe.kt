package com.gohiking.core.wearable.driver.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import timber.log.Timber

/**
 * **GATT 服务目录探测**（连一次、取目录、**立刻断开**）。
 *
 * ## ⚠⚠ 硬约束：**绝不能挂在列表渲染 / `discover()` 路径上**
 *
 * 每次 [probe] 都会触发**一次真实的 GATT 连接**（1~8 s，取决于设备与超时）。
 * 列举 N 台设备 ⇒ N × (1~8 s) ⇒ **绝不能**放在列表渲染或「发现」的主路径上
 * （这正是旧 `BleBondedDeviceScanner` 150 s 的由来）。
 *
 * 正确用法：**用户选中某一台设备后**探测一次（探测认领），拿到目录再决定能不能连。
 *
 * ## 复用既有实现
 *
 * 直接复用 [AndroidBleGattClient]（它已暴露 [BleGattClient.catalog]）⇒ **不重复写一遍 GATT 逻辑**
 * （连接 / 服务发现 / 断开 / 三处 API 分支都在那边）。
 *
 * ⚠ **本批次只提供能力，不接任何调用方**（调用方在 T2 的「探测认领」流程里）。
 */
class BleGattCatalogProbe(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * 探测一台设备暴露的 GATT 服务目录。
     *
     * @param address 蓝牙地址。
     * @param timeoutMs 连接超时上限（默认 [ConnectTimeouts.GATT_CONNECT_MS]）。
     * @return 服务目录；**连不上 / 超时 / 权限缺失 ⇒ null**（**不抛异常**）。
     */
    @SuppressLint("MissingPermission")
    suspend fun probe(
        address: String,
        timeoutMs: Long = ConnectTimeouts.GATT_CONNECT_MS,
    ): BleGattServiceCatalog? {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return null
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            Timber.w("蓝牙地址非法：%s", address)
            return null
        }

        val client = AndroidBleGattClient(appContext, device)
        return try {
            // ⚠ 超时在**传输层内部**实现（`BleGattClient.connect(timeoutMs)`）⇒ 这里不再包一层
            if (!client.connect(timeoutMs)) null else client.catalog
        } catch (e: SecurityException) {
            Timber.w(e, "GATT 目录探测被拒：权限可能已被撤销")
            null
        } finally {
            // ⚠ BLE 单连接 ⇒ 探完必须立刻断，否则把别的设备挤掉
            client.close()
        }
    }
}
