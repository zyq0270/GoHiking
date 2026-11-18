package com.gohiking.core.wearable.domain

/**
 * 一台健康设备（docs/WEARABLE-HEALTH-DEVICE.md §3.4）。
 *
 * @property deviceId ⭐ **本地生成的稳定 UUID**：不用 MAC（Android 10+ 会随机化地址，
 *   且 MAC 属设备标识不得导出，PRD §9.5）。
 * @property vendorId 驱动标识（"jring" / "standard-hrs"…）。
 *   ⚠ **可空 = 尚未认领**（null）：`vendorId` 是「**探测认领**」的**结果**，不是连接的**输入**
 *   —— 只有连上并完成服务发现之后才知道该由哪个驱动接手。
 *   null **只出现在「从已配对列表里选、还没认领」的候选设备上**；
 *   已建立会话的设备**恒有 vendorId**（见 `DeviceSession.vendorId`）。
 * @property modelName 设备自述型号（如 "Smart_Ring_01_18"）。
 * @property identity 设备身份信息（MAC / 序列号）：**仅本地留存，永不导出**。
 * @property firmwareVersion 固件版本；未知时为 null。
 * @property capabilities 该设备**已映射的健康能力**（表盘 / 通知 / 门禁卡类位不映射，§3.1）。
 * @property connection 当前连接状态。
 * @property bondKind 设备的**系统传输类型**（已配对设备才有 ⇒ 其它来源为 null）——
 *   配对页用它显示「这台设备支持哪种传输」，**未认领时**显示的就是它（不是 vendorId）。
 */
data class HealthDevice(
    val deviceId: String,
    val vendorId: String?,
    val modelName: String,
    val identity: DeviceIdentity?,
    val firmwareVersion: Int?,
    val capabilities: Set<HealthCapability>,
    val connection: DeviceConnectionState,
    val bondKind: BondedDeviceKind? = null,
)

/**
 * 设备身份信息（§3.4）。
 *
 * ⚠ **仅本地留存，永不导出 / 不上传**（PRD §9.5 隐私披露条款）。
 * 各字段都可空：不同厂商能提供的身份信息不一样。
 */
data class DeviceIdentity(
    /** 设备自述 MAC（可能随机）。 */
    val address: String?,
    /** 序列号（部分厂商没有）。 */
    val serial: String?,
    /** 厂商码（JRing `0x0C` 回包 b9..b10）。 */
    val vendorCode: String?,
    /** 产品码（JRing `0x0C` 回包 b11..b12）。 */
    val productCode: String?,
)
