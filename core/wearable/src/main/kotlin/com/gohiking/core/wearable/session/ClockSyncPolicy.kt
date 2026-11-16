package com.gohiking.core.wearable.session

import kotlin.math.abs

/**
 * 时钟同步策略（docs/WEARABLE-HEALTH-DEVICE.md §6.1）—— 纯逻辑，可 JVM 单测。
 *
 * 背景（教训 1）：JRing 实测设备时钟偏差 **≈ 16.8 天**，不自行同步则历史数据时间戳整体偏，
 * **数值看着合理所以看不出来** ⇒ 时间同步是接入的**强制步骤**，且要复读确认。
 */
object ClockSyncPolicy {

    /** 偏差超过 1 分钟 ⇒ 必须同步。 */
    const val SKEW_THRESHOLD_MS = 60_000L

    /** 超过 5 分钟 ⇒ 该设备的时间轴不可信（样本的 `measuredAtMs` 不渲染，§7.2）。 */
    const val MAX_ACCEPTABLE_SKEW_MS = 5 * 60_000L

    /**
     * 是否需要同步设备时钟。
     *
     * @param deviceTimeMs 设备侧时间（epoch 毫秒）；**null = 设备无时钟** ⇒ 不需要同步
     *   （标准 BLE HRS 不带时间戳，§12 差异 1：此时 `measuredAtMs = null`，只用 `receivedAtMs`）。
     * @param phoneTimeMs 手机当前时间（epoch 毫秒）。
     */
    fun needsSync(deviceTimeMs: Long?, phoneTimeMs: Long): Boolean =
        deviceTimeMs != null && abs(deviceTimeMs - phoneTimeMs) > SKEW_THRESHOLD_MS

    /**
     * 设备时间轴是否可信。
     *
     * 设备无时钟 ⇒ **恒为可信**（`measuredAtMs` 用手机接收时间）；
     * 偏差超过 [MAX_ACCEPTABLE_SKEW_MS] ⇒ 不可信（§7.2：未判定可信的 `measuredAtMs` 不渲染）。
     */
    fun isTrustworthy(deviceTimeMs: Long?, phoneTimeMs: Long): Boolean =
        deviceTimeMs == null || abs(deviceTimeMs - phoneTimeMs) <= MAX_ACCEPTABLE_SKEW_MS
}
