package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.deviceChannel

/**
 * **候选源的身份**（PRD §6.11.3「数据类与候选源」）。
 *
 * ## 手机侧有**五条链**，不是一个「手机」
 *
 * 气压计 / 计步器 / GPS / 融合海拔 / 气压爬升 —— 它们是**不同的传感器链**，不是同一个「手机」。
 * ⇒ 源身份必须带 `channel`；只按「设备」分会把手机的五条链混成一个源
 * ⇒ `DataSourceId.wire` 的四段（`KIND|vendorId|deviceId|channel`）里 **channel 是第四段，不能漏**。
 *
 * ⚠ 本文件只负责**身份**（稳定标识）；**显示名是调用方给的**（要本地化 ⇒ 由 UI 文案资源决定，
 * core 层不写死中文）。
 */
object PhoneHealthSources {

    /** 手机侧的厂商标识（wire 串第二段；与导出 / UI 的 `wearPhoneSourceId` 同值）。 */
    const val VENDOR_ID: String = "phone"

    /** 通道：手机气压计。 */
    const val CHANNEL_BAROMETER: String = "barometer"

    /** 通道：手机计步器（级①计数器 / 级②事件检测器 / 级③自研算法都是它）。 */
    const val CHANNEL_STEP_COUNTER: String = "step-counter"

    /** 通道：手机 GPS（速度 / 配速 / 纯 GPS 海拔都归它）。 */
    const val CHANNEL_GPS: String = "gps"

    /** 手机气压计（气压 + 由它派生的海拔 / 爬升）。 */
    fun barometer(displayName: String): DataSourceRef = phone(CHANNEL_BAROMETER, displayName)

    /** 手机计步器（步数）。 */
    fun stepCounter(displayName: String): DataSourceRef = phone(CHANNEL_STEP_COUNTER, displayName)

    /** 手机 GPS（速度 / 配速；无气压计时的海拔）。 */
    fun gps(displayName: String): DataSourceRef = phone(CHANNEL_GPS, displayName)

    private fun phone(channel: String, displayName: String): DataSourceRef = DataSourceRef(
        kind = SourceKind.PHONE_SENSOR,
        vendorId = VENDOR_ID,
        deviceId = null, // 手机没有稳定设备号
        deviceName = null,
        channel = channel,
        displayName = displayName,
    )
}

/**
 * 构造**设备侧**候选源的身份。
 *
 * ⚠ `channel` 用 [MetricClass.deviceChannel]（每个量一个通道）⇒ 同一台设备的心率与步数
 * 是**两个源**（wire 串第四段不同）⇒ 落库后按来源分组统计不会把两台设备的同一个量混成一组。
 *
 * @param vendorId 厂商标识（驱动认领的结果）。
 * @param deviceId 设备稳定 UUID（**不是 MAC** ⇒ 不违反 F-WEAR-18）。
 * @param displayName 设备自述名（**非本地化**，原样显示）。
 */
fun deviceHealthSource(
    vendorId: String,
    deviceId: String?,
    displayName: String?,
    metric: MetricClass,
): DataSourceRef = deviceHealthSource(
    vendorId = vendorId,
    deviceId = deviceId,
    displayName = displayName,
    channel = metric.deviceChannel,
)

/**
 * 构造**设备侧**候选源的身份（通道直接给字符串的版本）。
 *
 * ⚠ `channel` 必须是该量自己的通道（[MetricClass.deviceChannel]）⇒ 同一台设备的心率与步数
 * 是**两个源**（wire 串第四段不同）⇒ 落库后按来源分组统计不会把两台设备的同一个量混成一组。
 *
 * @param vendorId 厂商标识（驱动认领的结果）。
 * @param deviceId 设备稳定 UUID（**不是 MAC** ⇒ 不违反 F-WEAR-18）。
 * @param displayName 设备自述名（**非本地化**，原样显示）。
 */
fun deviceHealthSource(
    vendorId: String,
    deviceId: String?,
    displayName: String?,
    channel: String?,
): DataSourceRef = DataSourceRef(
    kind = SourceKind.WEARABLE,
    vendorId = vendorId,
    deviceId = deviceId,
    deviceName = displayName,
    channel = channel,
    displayName = displayName.orEmpty(),
)

/**
 * 行程 `stepSource` 列的 wire 值（**设备赢了**时用）。
 *
 * ⚠ 手机计步链自己的级别（`SENSOR_COUNTER` / `SENSOR_DETECTOR` / `ACCEL_ALGORITHM` / `UNAVAILABLE`）
 *   描述的是「**手机**用哪一级计步」；一旦**设备步数**被仲裁选中，继续写那个值就是**谎报来源**
 *   ⇒ 这里单开一个值 `WEARABLE`（PRD `F-WEAR-33`：行程步数 = 仲裁选中的那一个值，来源可标注）。
 *
 * ⚠⚠ **规格待所有者裁定**（审查发现：SPC-6-09）：PRD **§7.1** 的 `stepSource` 枚举目前只登记了
 *   「`SENSOR_COUNTER` / `SENSOR_DETECTOR` / `ACCEL_ALGORITHM` / `MANUAL` / `UNAVAILABLE`」，
 *   **§7.5** 的导入兼容规则也**未登记** `WEARABLE` ⇒ 与 §7.1 的枚举条文**冲突**。
 *   ⇒ 这里**保留实现**（值本身是对的：设备侧步数确实需要**独立来源**，塞进手机的级别就是谎报）
 *   ⇒ ⚠ **需要所有者 / docs lane 在 PRD §7.1 与 §7.5 补登 `WEARABLE`**（本条不改规格）。
 */
object HealthStepSourceWire {
    /** 行程步数来自**可穿戴设备**（仲裁选中了设备步数）。 */
    const val WEARABLE: String = "WEARABLE"
}

