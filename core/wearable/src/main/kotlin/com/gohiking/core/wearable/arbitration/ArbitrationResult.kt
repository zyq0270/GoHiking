package com.gohiking.core.wearable.arbitration

/**
 * 仲裁结果（按族分形态）。
 *
 * - [Single] **共享量**：仲裁出**单一值**（但必带来源）。
 * - [PerDevice] **设备属性**：每台设备各出各的（按设备分组，**不合并、不回退**）。
 */
sealed interface ArbitrationResult {

    /** 展平后的全部输出（[PerDevice] 时按设备分组顺序展平）。 */
    val values: List<ArbitratedValue>

    /** 共享量：单一值输出。 */
    data class Single(val value: ArbitratedValue) : ArbitrationResult {
        override val values: List<ArbitratedValue> get() = listOf(value)
    }

    /** 设备属性族：按设备分组透传。 */
    data class PerDevice(val groups: List<DeviceValueGroup>) : ArbitrationResult {
        override val values: List<ArbitratedValue> get() = groups.flatMap { it.values }
    }
}

/**
 * 一台设备自己的那一份输出（PER_DEVICE 族）。
 *
 * @property deviceKey 设备分组键（优先用 `deviceId`；没有设备号时退回 `vendorId`）。
 * @property deviceName 设备自述名（非本地化，可为 null）。
 * @property values 该设备自己的输出（同一数据类下通常只有一条）。
 */
data class DeviceValueGroup(
    val deviceKey: String,
    val deviceName: String?,
    val values: List<ArbitratedValue>,
)

/**
 * 一次源切换事件（§3.2「切换事件」：源切换的时刻与前后源）。
 *
 * G1：切源瞬间的跳变是**诚实的**（不做平滑、不做平均）⇒ 改为**记录一次切换事件**（可追溯）。
 *
 * @property metric 发生切换的数据类。
 * @property fromSourceId 切换前的源；null = 首次选源。
 * @property toSourceId 切换后的源。
 * @property atMs 切换时刻（手机侧时间）。
 */
data class SourceSwitchEvent(
    val metric: MetricClass,
    val fromSourceId: DataSourceId?,
    val toSourceId: DataSourceId?,
    val atMs: Long,
)

/**
 * 一次仲裁的完整产出。
 *
 * @property result 仲裁结果（单一值 / 按设备分组）。
 * @property state **下一次**仲裁要用的状态（调用方负责持有）。
 * @property switchEvent 本次是否发生了源切换；发生了才有值（可追溯）。
 */
data class ArbitrationOutcome(
    val result: ArbitrationResult,
    val state: ArbitrationState,
    val switchEvent: SourceSwitchEvent? = null,
) {
    /** 展平后的输出。 */
    val values: List<ArbitratedValue> get() = result.values
}
