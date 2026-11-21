package com.gohiking.core.wearable.domain

/**
 * 一次 **BLE 扫描**发现的**端点**（纯数据 ⇒ 可 JVM 单测，零 Android 依赖）。
 *
 * ## 为什么需要它（背景）
 *
 * 真机实测：这类戒指 **无法被系统蓝牙配对** ⇒ 而设备列表**只读** `adapter.bondedDevices`
 * ⇒ ⇒ **永远看不到它** ⇒ ⇒ 必须有**第二条发现来源**：**BLE 扫描**（官方 App 走的正是这条路）。
 *
 * ## ⚠ 字段的纪律（**别把它们当身份**）
 *
 * - [name] 是**广播名** ⇒ **可能每次扫描都变**（同一台戒指实测出现过 `XMCTD_06FF` 与 `U-AC3E30`）
 *   ⇒ ⇒ **不得当作设备身份，也不得当作用户识别依据**；
 * - [rssi] 只做**相对强弱**比较 ⇒ **不落库、不导出精确 dBm**；
 * - [deviceToken] 是**可选的设备级令牌**（**当前未使用**）⇒ 预留给将来的
 *   「这台**是不是已登记的那台**」判定。
 *
 * @property vendorId 产出这条结果的**厂商驱动标识**（`HealthDriver.vendorId`；**不翻译**；
 *   ⚠ **由注册表盖上** ⇒ 驱动不必自己填）。
 * @property address 蓝牙地址（**大写冒号分隔**，如 `42:57:4C:01:06:3A`）。
 * @property name 广播名（**可能为空、也可能每次都变** ⇒ **不是身份**）。
 * @property rssi 信号强度（dBm；⚠ 越接近 0 越强；**只做相对比较**）。
 * @property deviceToken 设备级令牌（可空；**当前未使用**，留给将来的「是不是已登记的那台」判定）。
 */
data class ScannedEndpoint(
    val vendorId: String,
    val address: String,
    val name: String?,
    val rssi: Int,
    val deviceToken: String? = null,
)
