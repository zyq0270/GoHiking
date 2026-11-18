package com.gohiking.core.wearable.arbitration

/**
 * 候选源的**类别**（§3.1）。
 *
 * ⚠ 手机是**一等公民源**（气压计 / 计步器 / GPS / 融合海拔 / 气压爬升），
 * 不再是「兜底」⇒ 类别只有两类，但**同一类别内还可能有多个不同的传感器链**
 * （所以 [DataSourceRef] 还要带 `channel`）。
 */
enum class SourceKind {
    /** 手机自身的传感器链（气压计 / 计步器 / GPS / 融合海拔 / 气压爬升…）。 */
    PHONE_SENSOR,

    /** 可穿戴设备（戒指 / 手表 / 心率带…）。 */
    WEARABLE,
}
