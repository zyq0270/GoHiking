package com.gohiking.core.wearable.driver.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import com.gohiking.core.wearable.domain.DeviceReason
import timber.log.Timber

/**
 * **已配对设备元数据层**（vendor 无关，**只读、不连接**）。
 *
 * ## 这一层解决什么
 *
 * 去掉 BLE 扫描这条发现来源后，「发现」= **只读系统 bond 列表的元数据**
 * （地址 + 名字 + 设备类型）—— **一次 GATT 连接都不发起**。
 *
 * ⚠ 实测依据：原 `BleBondedDeviceScanner` **逐台 GATT 连接**（每台 30 s 超时），
 * 5 台已配对 LE/DUAL 设备 = **150 s** ⇒ 配对页根本没法用。
 * ⇒ 元数据读取**不连接**（毫秒级），连接只发生在**探测认领**阶段。
 *
 * ## 为什么**不属于任何驱动**
 *
 * 「系统里配对过哪些设备」是**系统事实**，与厂商无关 ⇒ 放在 `driver/bt/`（vendor 无关层），
 * 而不是每个驱动各写一遍（各写一遍 = N 份重复 + N 份 30 s 超时）。
 *
 * ## 失败原因的判定顺序（**即语义**，别改顺序）
 *
 * | 条件 | [BondedListing.failure] |
 * | --- | --- |
 * | 读 `bondedDevices` 抛 `SecurityException`（缺 `BLUETOOTH_CONNECT`） | [DeviceReason.PERMISSION_MISSING]（**最高优先**） |
 * | `adapter.isEnabled == false` | [DeviceReason.ADAPTER_OFF]（**先判这条** —— 蓝牙关着列表没意义） |
 * | 一切正常但 bond 列表为空 | [DeviceReason.NOT_PAIRED] |
 * | 一切正常且列表非空 | `null` |
 *
 * ⚠ **「列表为空 ⇒ `NOT_PAIRED`」是刻意选的**：现有文案「设备还没有配对」/「先在设备的官方 App 里
 * 完成配对」**一字不用改**，比「扫不到设备」准确得多。
 */
class BondedDeviceLister(context: Context) : BondedDeviceSource {

    private val appContext: Context = context.applicationContext

    /**
     * 列出系统已配对设备（**只读元数据：不连接**）。
     *
     * @return 设备清单 + 失败原因（`null` = 成功且列表非空）。
     */
    @SuppressLint("MissingPermission")
    override suspend fun list(): BondedListing {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return BondedListing(emptyList(), DeviceReason.UNSUPPORTED)

        val bonded = try {
            adapter.bondedDevices
        } catch (e: SecurityException) {
            // ⚠ 缺 BLUETOOTH_CONNECT（Android 12+）⇒ 最高优先的原因
            Timber.w(e, "读取已配对设备列表被拒：权限可能已被撤销")
            return BondedListing(emptyList(), DeviceReason.PERMISSION_MISSING)
        }

        // ⚠ 先判「蓝牙关着」：关着的时候列表没意义（也不该报成「没配对」）
        val enabled = try {
            adapter.isEnabled
        } catch (e: SecurityException) {
            Timber.w(e, "读取蓝牙状态被拒：权限可能已被撤销")
            return BondedListing(emptyList(), DeviceReason.PERMISSION_MISSING)
        }
        if (!enabled) {
            return BondedListing(emptyList(), DeviceReason.ADAPTER_OFF)
        }

        val devices = bonded.map { device ->
            BondedDeviceMapper.toMeta(
                address = device.address,
                name = readName(device),
                deviceType = device.type,
            )
        }
        // ⚠ 列表为空 ⇒ 「没配对」（文案不用改，且比「扫不到」准确）
        return BondedListing(
            devices = devices,
            failure = if (devices.isEmpty()) DeviceReason.NOT_PAIRED else null,
        )
    }

    /**
     * 单台设备的元数据（**按地址查**）。
     *
     * @return 元数据；**查不到 = 没配对**（返回 null）。
     */
    @SuppressLint("MissingPermission")
    override suspend fun metaOf(address: String): BondedDeviceMeta? {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return null
        val bonded = try {
            adapter.bondedDevices
        } catch (e: SecurityException) {
            Timber.w(e, "读取已配对设备列表被拒：权限可能已被撤销")
            return null
        }
        val device = bonded.firstOrNull { it.address == address } ?: return null
        return BondedDeviceMapper.toMeta(
            address = device.address,
            name = readName(device),
            deviceType = device.type,
        )
    }

    /** 设备名（读名字需要 `BLUETOOTH_CONNECT` ⇒ 兜住 `SecurityException`）。 */
    @SuppressLint("MissingPermission")
    private fun readName(device: BluetoothDevice): String? = try {
        device.name
    } catch (e: SecurityException) {
        null
    }
}
