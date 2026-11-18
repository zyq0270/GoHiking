package com.gohiking.core.wearable.driver.bt

import com.gohiking.core.wearable.domain.BondedDeviceKind

/**
 * 「系统设备类型 → [BondedDeviceKind]」与「设备 → [BondedDeviceMeta]」的**纯映射**
 * （零 Android 依赖 ⇒ 可 JVM 单测）。
 *
 * ⚠ **为什么单独抽出来**：`BluetoothDevice` 在 JVM 上**不可构造** ⇒ 映射逻辑若留在
 * Android 侧就没法单测；这里只吃**原始值**（地址 / 名字 / 设备类型 int），
 * Android 侧负责把 `BluetoothDevice` 摊平成这三个值。
 */
object BondedDeviceMapper {

    /** `BluetoothDevice.TYPE_UNKNOWN`（= 0）。 */
    const val TYPE_UNKNOWN: Int = 0

    /** `BluetoothDevice.TYPE_CLASSIC`（= 1）。 */
    const val TYPE_CLASSIC: Int = 1

    /** `BluetoothDevice.TYPE_LE`（= 2）。 */
    const val TYPE_LE: Int = 2

    /** `BluetoothDevice.TYPE_DUAL`（= 3）。 */
    const val TYPE_DUAL: Int = 3

    /**
     * 系统设备类型 → [BondedDeviceKind]。
     *
     * ⚠ **未知值一律落 [BondedDeviceKind.UNKNOWN]**（不做「猜成 LE_ONLY」）——
     * 猜错的后果是「这台设备根本不会被试」。
     */
    fun kindOf(deviceType: Int): BondedDeviceKind = when (deviceType) {
        TYPE_LE -> BondedDeviceKind.LE_ONLY
        TYPE_CLASSIC -> BondedDeviceKind.CLASSIC_ONLY
        TYPE_DUAL -> BondedDeviceKind.DUAL
        else -> BondedDeviceKind.UNKNOWN
    }

    /** 一台设备 → [BondedDeviceMeta]。 */
    fun toMeta(address: String, name: String?, deviceType: Int): BondedDeviceMeta =
        BondedDeviceMeta(
            address = address,
            name = name?.takeIf { it.isNotBlank() },
            kind = kindOf(deviceType),
        )
}
