package com.gohiking.core.wearable.arbitration

/**
 * 仲裁单测的公共夹具（源身份 / 候选值构造）。
 */

/** 手机侧候选源（气压计 / 计步器 / GPS…）。 */
internal fun phoneSource(
    channel: String = "barometer",
    displayName: String = "本机气压计",
): DataSourceRef = DataSourceRef(
    kind = SourceKind.PHONE_SENSOR,
    vendorId = "phone",
    deviceId = null,
    deviceName = null,
    channel = channel,
    displayName = displayName,
)

/** 可穿戴设备侧候选源（戒指 / 手表 / 心率带…）。 */
internal fun wearableSource(
    vendorId: String = "huawei-watch",
    deviceId: String = "watch-1",
    channel: String = "heart-rate",
    displayName: String = "HUAWEI WATCH GT 3 Pro",
): DataSourceRef = DataSourceRef(
    kind = SourceKind.WEARABLE,
    vendorId = vendorId,
    deviceId = deviceId,
    deviceName = displayName,
    channel = channel,
    displayName = displayName,
)

/** 一个候选源在某一刻的取值。 */
internal fun candidate(
    source: DataSourceRef,
    value: Double?,
    receivedAtMs: Long,
    measuredAtMs: Long? = receivedAtMs,
): SourceCandidate = SourceCandidate(
    source = source,
    value = value,
    measuredAtMs = measuredAtMs,
    receivedAtMs = receivedAtMs,
)

/** 手工构造规则（用于覆盖缺省表之外的组合）。 */
internal fun customRule(
    metric: MetricClass,
    strategy: ArbitrationStrategy = ArbitrationStrategy.FALLBACK,
    priority: List<DataSourceId> = emptyList(),
    sourcePreference: SourcePreference = SourcePreference.WEARABLE_FIRST,
    switchDebounceMs: Long,
    minHoldMs: Long,
    freezeOnFirstValid: Boolean = false,
    fusionAllowed: Boolean = true,
): ArbitrationRule = ArbitrationRule(
    metric = metric,
    strategy = strategy,
    priority = priority,
    sourcePreference = sourcePreference,
    switchDebounceMs = switchDebounceMs,
    minHoldMs = minHoldMs,
    freezeOnFirstValid = freezeOnFirstValid,
    fusionAllowed = fusionAllowed,
)
