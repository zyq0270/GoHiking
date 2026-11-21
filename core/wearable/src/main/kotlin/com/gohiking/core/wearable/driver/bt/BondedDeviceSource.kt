package com.gohiking.core.wearable.driver.bt

/**
 * **已配对设备来源**（vendor 无关）。
 *
 * ⚠ **抽成接口的唯一理由：可测** —— `BondedDeviceLister` 依赖 `Context` 与 Android 的
 * `BluetoothAdapter`（**JVM 上不可构造**）⇒ 注册表（要按设备类型剪枝、按地址查元数据）
 * 若直接依赖具体类就没法写 JVM 单测 ⇒ 依赖**接口**，测试里用假实现。
 *
 * @see BondedDeviceLister 真机实现（读系统 bond 列表，**查不到时兜底查扫描缓存**）
 */
interface BondedDeviceSource {

    /**
     * 列出系统已配对设备（**只读元数据：不连接**）。
     *
     * ⚠ **只列 bond 设备** —— 扫描结果**不混进**这里（扫描结果由 UI **单独展示**）。
     *
     * @return 设备清单 + 失败原因（`null` = 成功且列表非空）。
     */
    suspend fun list(): BondedListing

    /**
     * 单台设备的元数据（**按地址查**）。
     *
     * ⚠ **元数据来源 = bond 列表 ∪ 扫描缓存**（真机实现）：扫到但**没被系统配对**的设备
     * **不在 bond 列表**里 ⇒ 若只查 bond 列表，它**必然**被判成「没配对」
     * ⇒ ⇒ **扫到了也一台都连不上**。
     *
     * @return 元数据；**查不到 = 没配对、也没扫到**（返回 null）。
     */
    suspend fun metaOf(address: String): BondedDeviceMeta?
}
