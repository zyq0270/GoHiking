package com.gohiking.core.wearable.driver.bt

/**
 * **已配对设备来源**（vendor 无关）。
 *
 * ⚠ **抽成接口的唯一理由：可测** —— `BondedDeviceLister` 依赖 `Context` 与 Android 的
 * `BluetoothAdapter`（**JVM 上不可构造**）⇒ 注册表（要按设备类型剪枝、按地址查元数据）
 * 若直接依赖具体类就没法写 JVM 单测 ⇒ 依赖**接口**，测试里用假实现。
 *
 * @see BondedDeviceLister 真机实现（读系统 bond 列表）
 */
interface BondedDeviceSource {

    /**
     * 列出系统已配对设备（**只读元数据：不连接**）。
     *
     * @return 设备清单 + 失败原因（`null` = 成功且列表非空）。
     */
    suspend fun list(): BondedListing

    /**
     * 单台设备的元数据（**按地址查**）。
     *
     * @return 元数据；**查不到 = 没配对**（返回 null）。
     */
    suspend fun metaOf(address: String): BondedDeviceMeta?
}
