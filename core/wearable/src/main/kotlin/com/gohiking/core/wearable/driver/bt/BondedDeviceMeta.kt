package com.gohiking.core.wearable.driver.bt

import com.gohiking.core.wearable.domain.DeviceReason

/**
 * 系统蓝牙**设备类型**（**保守取值**）。
 *
 * ⚠ 部分 OEM 对 DUAL 设备返回 [UNKNOWN] ⇒ **UNKNOWN 时两组传输层（GATT / RFCOMM）都保留**
 * —— 宁可多试一条路，也不要因为类型判错就漏掉一台设备。
 */
enum class BondedDeviceKind {
    /** 仅低功耗蓝牙（`BluetoothDevice.TYPE_LE`）。 */
    LE_ONLY,

    /** 双模（`BluetoothDevice.TYPE_DUAL`）：BR/EDR + LE 都有。 */
    DUAL,

    /** 仅经典蓝牙（BR/EDR，`BluetoothDevice.TYPE_CLASSIC`）。 */
    CLASSIC_ONLY,

    /** 系统没说清（`BluetoothDevice.TYPE_UNKNOWN`；部分 OEM 对 DUAL 也报这个）。 */
    UNKNOWN,
}

/**
 * 一台**已配对设备**的**只读元数据**（纯数据 ⇒ 可 JVM 单测，零 Android 依赖）。
 *
 * ⚠ **不含服务目录** —— 列举阶段**不连接**（连接会触发真实的 GATT 建链，1~8 s/台）。
 * 要看设备暴露了哪些服务，得单独走探测（`BleGattCatalogProbe`，T2 接）。
 *
 * @property address 蓝牙地址（**bond 列表里的地址** ⇒ 稳定，不像广播地址那样随机化）。
 * @property name 设备名（可能为空 —— 有些设备不暴露名字）。
 * @property kind 系统设备类型（见 [BondedDeviceKind]）。
 */
data class BondedDeviceMeta(
    val address: String,
    val name: String?,
    val kind: BondedDeviceKind,
)

/**
 * 一次已配对设备列举的结果（**纯数据** ⇒ 可 JVM 单测）。
 *
 * @property devices 已配对设备（**含纯 BR/EDR 设备** —— 不过滤，将来 RFCOMM 驱动需要它们）。
 * @property failure 失败原因（`null` = 成功且列表非空）。
 */
data class BondedListing(
    val devices: List<BondedDeviceMeta>,
    val failure: DeviceReason?,
)
