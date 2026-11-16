package com.gohiking.core.wearable.domain

/**
 * 健康数据能力（docs/WEARABLE-HEALTH-DEVICE.md §3.1）。
 *
 * **只表达健康数据**：表盘 / 通知 / 门禁卡 / 隐藏开关这类「手表功能」**不映射进来**
 * （§3.1：能力位图里这类位直接不映射）。
 *
 * 枚举即协议（仓库约定）：持久化与导出用 [wire]，解析用 [fromWire]，未知值降级为 [UNKNOWN]（不崩）。
 *
 * ⚠ v1 **不含** `STEPS` / `DISTANCE` / `CALORIES`：这三项已有权威来源
 * （`TripStats` / `TripEntity`），再引第二个来源会打破 D-37「一个指标、一个公式、一个口径」。
 */
enum class HealthCapability {
    /** 心率（单位由 UI 层映射，core 不写死 "bpm"）。 */
    HEART_RATE,

    /** 血氧（SpO₂；单位由 UI 层映射）。 */
    SPO2,

    /** 电量（单位由 UI 层映射）。 */
    BATTERY,

    /** 设备信息（型号 / 固件版本；不是数值指标，只作快照）。 */
    DEVICE_INFO,

    /** 未知 / 未来能力：按 UNKNOWN 降级，不崩。 */
    UNKNOWN,
    ;

    /** wire 值（不翻译；i18n 冻结决策 8）。 */
    fun wire(): String = name

    companion object {
        /** 未知 wire 值降级为 [UNKNOWN]，不抛异常。 */
        fun fromWire(raw: String?): HealthCapability =
            entries.firstOrNull { it.name == raw } ?: UNKNOWN
    }
}
