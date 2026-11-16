package com.gohiking.core.wearable.domain

/**
 * 数据形态（docs/WEARABLE-HEALTH-DEVICE.md §3.2 / §7.1）。
 *
 * - [STREAM]：设备主动推（标准 HRS 通知流；JRing 心率帧约 1 Hz）。
 * - [SNAPSHOT]：按需查询（电量、固件、型号）。
 */
enum class Delivery {
    /** 设备主动推流。 */
    STREAM,

    /** 按需查询。 */
    SNAPSHOT,
    ;

    /** wire 值（不翻译）。 */
    fun wire(): String = name

    companion object {
        /** 未知形态降级为 [SNAPSHOT]（更保守：不声称是实时流）。 */
        fun fromWire(raw: String?): Delivery = entries.firstOrNull { it.name == raw } ?: SNAPSHOT
    }
}

/**
 * 能力的采集规格（§3.2）：只有两个字段。
 *
 * 测量窗口秒数是**驱动元数据**（JRing 心率窗口 180 s），不进领域模型。
 */
data class HealthCapabilitySpec(
    val capability: HealthCapability,
    val delivery: Delivery,
    /** 是否需要先「开测量」再等首帧（心率 / 血氧 / ECG）。 */
    val requiresMeasurementWindow: Boolean = false,
)

/**
 * 能力规格目录（§3.2 的默认口径）。
 *
 * 驱动可以覆盖（例如某型号的心率只有快照形态），但**只能覆盖这里**——
 * UI 层不得另写一份能力口径（D-37：一个指标一个口径）。
 */
object HealthCapabilityCatalog {
    /** v1 默认规格：心率 / 血氧是实时流且需要测量窗口；电量 / 设备信息是快照。 */
    val DEFAULT_SPECS: Set<HealthCapabilitySpec> = setOf(
        HealthCapabilitySpec(
            capability = HealthCapability.HEART_RATE,
            delivery = Delivery.STREAM,
            requiresMeasurementWindow = true,
        ),
        HealthCapabilitySpec(
            capability = HealthCapability.SPO2,
            delivery = Delivery.STREAM,
            requiresMeasurementWindow = true,
        ),
        HealthCapabilitySpec(
            capability = HealthCapability.BATTERY,
            delivery = Delivery.SNAPSHOT,
        ),
        HealthCapabilitySpec(
            capability = HealthCapability.DEVICE_INFO,
            delivery = Delivery.SNAPSHOT,
        ),
    )

    /** 取某能力的默认规格；未知能力返回 null。 */
    fun specOf(capability: HealthCapability): HealthCapabilitySpec? =
        DEFAULT_SPECS.firstOrNull { it.capability == capability }
}
