package com.gohiking.core.wearable.arbitration

/**
 * 一个候选源在**当前这一刻**的取值（仲裁引擎的输入单元）。
 *
 * @property source 候选源身份。
 * @property value 该源当前的读数；**null = 该源没报这个量**（≠ 值是 0）。
 * @property measuredAtMs 设备侧时间；无设备时钟时为 null。
 * @property receivedAtMs 手机侧接收时间（**新鲜度 / 掉线判定一律用它**，不受设备时钟偏差影响）。
 */
data class SourceCandidate(
    val source: DataSourceRef,
    val value: Double?,
    val measuredAtMs: Long? = null,
    val receivedAtMs: Long,
)
