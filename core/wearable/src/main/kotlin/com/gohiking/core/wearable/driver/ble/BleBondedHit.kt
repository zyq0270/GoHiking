package com.gohiking.core.wearable.driver.ble

/**
 * 一个**已配对**的 BLE 设备（**纯数据** ⇒ 可 JVM 单测，零 Android 依赖）。
 *
 * @property address BLE 地址（**系统 bond 列表里的地址** ⇒ 比广播地址稳定；
 *   Android 10+ 广播地址随机化，但已配对设备仍用 bond 地址）。
 * @property name 设备名（可能为空 —— 有些设备不暴露名字）。
 * @property catalog 连上后枚举到的**全部 GATT 服务 / 特征**（未连上 ⇒ 空目录）。
 *
 * ⚠ **catalog 是「设备到底暴露了什么」的证据** —— 标准 BLE 手表通常**不可发现**
 * （不广播），只能从 bond 列表拿到；连上后枚举出的服务清单是判断「走哪条传输层」
 * （GATT 还是 RFCOMM）的唯一依据。
 */
data class BleBondedHit(
    val address: String,
    val name: String?,
    val catalog: BleGattServiceCatalog,
)
