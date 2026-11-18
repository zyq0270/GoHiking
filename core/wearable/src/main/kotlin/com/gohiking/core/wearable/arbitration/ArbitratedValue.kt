package com.gohiking.core.wearable.arbitration

/**
 * 仲裁输出（§3.2）—— **对外唯一出口**，**必带来源**。
 *
 * @property metric 数据类。
 * @property value ⭐ **可空**：null = 无可用值（**绝不 0 冒充**，G4 / PRD 红线）。
 * @property source **来源必带**；value 为 null 时也保留「最后一次成功的源」。
 * @property measuredAtMs 设备侧时间；无设备时钟时为 null。
 * @property receivedAtMs 手机侧接收时间（= 仲裁产出的时刻）。
 */
data class ArbitratedValue(
    val metric: MetricClass,
    val value: Double?,
    val source: DataSourceRef?,
    val measuredAtMs: Long?,
    val receivedAtMs: Long,
)
