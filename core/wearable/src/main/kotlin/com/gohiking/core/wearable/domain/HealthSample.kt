package com.gohiking.core.wearable.domain

/**
 * 一条指标样本（docs/WEARABLE-HEALTH-DEVICE.md §3.3）。
 *
 * @property capability 能力。
 * @property value ⭐ **可空**：null = 设备未上报（≠ 值是 0）。教训 6：SDK 里写死 0 的字段
 *   实际是「设备没报」，两者必须可区分。
 * @property measuredAtMs 设备侧时间；**设备无时钟时为 null**（此时只能用 [receivedAtMs]）。
 * @property receivedAtMs 手机侧接收时间 —— 新鲜度判定一律用它（不受设备时钟偏差影响）。
 * @property origin 来源：设备实时 / 设备快照。
 */
data class HealthSample(
    val capability: HealthCapability,
    val value: Double?,
    val measuredAtMs: Long?,
    val receivedAtMs: Long,
    val origin: SampleOrigin,
)

/**
 * 样本来源（§3.3）：设备实时流 / 设备快照。
 *
 * ⚠ 只有两种：**不做「导入厂商文件」那条路**（WEARABLE §10，所有者 2026-11-16 裁定），
 * 所以没有 `IMPORTED_FILE`。
 */
enum class SampleOrigin {
    /** 设备主动推的实时帧。 */
    DEVICE_STREAM,

    /** 按需查询得到的一次性读数。 */
    DEVICE_SNAPSHOT,
    ;

    /** wire 值（不翻译）。 */
    fun wire(): String = name

    companion object {
        /** 未知来源降级为 [DEVICE_SNAPSHOT]（更保守：不声称是实时流）。 */
        fun fromWire(raw: String?): SampleOrigin =
            entries.firstOrNull { it.name == raw } ?: DEVICE_SNAPSHOT
    }
}

/**
 * 一条**落到行程上**的健康采样点（写库形态，§3.3）。
 *
 * @property timestamp 设备时间轴（已同步；§6.1）。
 * @property value **非空**：未上报的样本不进库（§8.3）。
 */
data class HealthPoint(
    val tripId: String,
    val capability: HealthCapability,
    val timestamp: Long,
    val value: Double,
)
