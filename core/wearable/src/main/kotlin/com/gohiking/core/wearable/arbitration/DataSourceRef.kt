package com.gohiking.core.wearable.arbitration

/**
 * 候选源身份（§3.1）。
 *
 * ⚠ **手机侧有多个候选源**：气压计 / 计步器 / GPS / 融合海拔 / 气压爬升 —— 它们是**不同的传感器链**，
 * 不是同一个「手机」。⇒ 源身份必须带 [channel]；只按「设备」分会把手机的五条链混成一个源。
 *
 * @property kind 源类别：手机传感器链 / 可穿戴设备 / **融合（汇总）源**（[SourceKind.FUSED]）。
 * @property vendorId 厂商标识（"phone" / "jring" / "huawei-watch" / "standard-hrs" / "fused"）。
 * @property deviceId 设备稳定 UUID；**手机为 null**；**融合源为 null**（它不是任何一台设备）。
 * @property deviceName 设备自述名（"HUAWEI WATCH GT 3 Pro"）—— **非本地化**，原样显示。
 * @property channel 通道标识："barometer" / "step-counter" / "gps" / "heart-rate"…
 *   （融合源那一段是**融合方法**，见 [FusedSource]）。
 * @property displayName **本地化后**的显示名："本机气压计" / "HUAWEI WATCH GT 3 Pro"。
 *   ⚠ **融合源留空串**（wearable 层没有 `R.string` ⇒ 本地化在 UI 层按 [kind] 做）。
 */
data class DataSourceRef(
    val kind: SourceKind,
    val vendorId: String,
    val deviceId: String?,
    val deviceName: String?,
    val channel: String?,
    val displayName: String,
) {
    /** 该源的**稳定标识**（= kind + vendorId + deviceId + channel 拼成的 wire 串）。 */
    val id: DataSourceId = DataSourceId(kind = kind, vendorId = vendorId, deviceId = deviceId, channel = channel)
}

/**
 * 源的**稳定标识**（§3.1）。
 *
 * = `kind + vendorId + deviceId + channel` 拼成的一条 wire 串 ⇒
 * **相等性 / 哈希只看这四项**，与显示名、设备自述名（可能随用户改名而变）**无关**。
 */
data class DataSourceId(
    val kind: SourceKind,
    val vendorId: String,
    val deviceId: String?,
    val channel: String?,
) {
    /** wire 串（落库 / 导出的来源列用它；`null` 段落用空串占位）。 */
    val wire: String = buildString {
        append(kind.name)
        append(SEPARATOR)
        append(vendorId)
        append(SEPARATOR)
        append(deviceId.orEmpty())
        append(SEPARATOR)
        append(channel.orEmpty())
    }

    override fun toString(): String = wire

    companion object {
        /** wire 串分隔符（`|`，各段都不允许出现该字符）。 */
        const val SEPARATOR: Char = '|'

        /**
         * 由 wire 串反解回 [DataSourceId]。
         *
         * @return 解析失败（段数不对 / 类别不认识）时返回 null，**不抛异常**（外部数据不可信时不崩）。
         */
        fun fromWire(wire: String?): DataSourceId? {
            if (wire.isNullOrEmpty()) return null
            val parts = wire.split(SEPARATOR)
            if (parts.size != 4) return null
            val kind = SourceKind.entries.firstOrNull { it.name == parts[0] } ?: return null
            return DataSourceId(
                kind = kind,
                vendorId = parts[1],
                deviceId = parts[2].ifEmpty { null },
                channel = parts[3].ifEmpty { null },
            )
        }
    }
}
