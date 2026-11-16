package com.gohiking.core.wearable.domain

/**
 * 一项指标的汇总（docs/WEARABLE-HEALTH-DEVICE.md §3.3；记录详情页消费）。
 *
 * 由查询时聚合得出，**不落 `TripEntity`**（§8.1：只加表不加列 ⇒ 迁移只 = CREATE TABLE）。
 */
data class MetricSummary(
    val average: Double,
    val max: Double,
    val min: Double,
    val count: Int,
)

/**
 * 某次行程的健康数据汇总（记录详情页「健康数据」区块的数据源，§3.3 / §9.5）。
 *
 * @property deviceName 数据来源设备（可空：设备已解绑 / 改名）。
 * @property heartRate 无该能力时为 **null**（不是「—」）。
 * @property spo2 无该能力时为 **null**（不是「—」）。
 * @property series 画曲线用；可为空（样本太少则不画曲线）。
 */
data class HealthSummary(
    val deviceName: String?,
    val heartRate: MetricSummary?,
    val spo2: MetricSummary?,
    val series: List<HealthPoint>,
)
