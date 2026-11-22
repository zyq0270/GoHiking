package com.gohiking.core.wearable.arbitration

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
 *
 * ## ⚠⚠ 为什么在 `core:wearable`（审查修复：分层倒置）
 *
 * ⚠⚠ 审查发现：为了「消掉第二份常量」，`core:designsystem` 被加上了
 *   `implementation(project(":core:data"))` ⇒ ⇒ **最底层的 UI 组件反向依赖数据层**
 *   ⇒ ⇒ 把 Room / DataStore / Hilt / 可穿戴驱动全拖进 UI 模块的编译 classpath
 *   ⇒ ⇒ 与 DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」相悖。
 * ⇒ ⇒ 把**源身份**归回它的**模型主人**（`core:wearable` 的 `arbitration` 包
 *   —— [DataSourceRef] / [SourceKind] / [MetricClass] 本来就在这儿）
 *   ⇒ ⇒ `core:designsystem` 只依赖 `core:wearable`（它本来就 `api` 依赖）⇒ ⇒ **依赖方向恢复**。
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

