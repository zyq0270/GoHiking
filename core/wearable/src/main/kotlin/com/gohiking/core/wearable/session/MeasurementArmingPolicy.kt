package com.gohiking.core.wearable.session

import com.gohiking.core.wearable.domain.HealthCapability

/**
 * 「开测量」的目标选择（WEARABLE §6.2 / §7.1）—— 纯逻辑，可 JVM 单测。
 *
 * 背景：能力位图只说明设备**声称支持**什么，**不代表已经在测量**。JRing 的心率 / 血氧都是
 * 「写命令开窗口」型（`0x14` 窗口 180 s、`0x3E` 持续推 `0x3F`），不主动开 ⇒ **永远收不到数据**。
 * 所以连接成功后必须按能力集逐个开，并在窗口到期前续开。
 */
object MeasurementArmingPolicy {

    /**
     * 需要「开窗口」的能力（按开启顺序：先心率，再血氧）。
     *
     * ⚠ `BATTERY` / `DEVICE_INFO` **不在这里** —— 它们是按需查询的快照，不是窗口型测量
     * （电量由 [shouldRefreshBattery] 单独判断）。
     */
    val WINDOWED: List<HealthCapability> = listOf(
        HealthCapability.HEART_RATE,
        HealthCapability.SPO2,
    )

    /**
     * 本次会话要开哪些测量。
     *
     * @param capabilities 握手期复核到的能力集。
     *
     * ⚠ **空集**（老固件没回功能位图 / 位图解析失败）⇒ 仍然尝试**心率**：
     * 实测 `0x14` 有应答，而「哪些能力可用」本来就只能靠**试**才知道 ——
     * 宁可多发一条命令（超时只损失 3 s），也不要因为位图为空就整段采不到数据。
     */
    fun targets(capabilities: Set<HealthCapability>): List<HealthCapability> {
        val supported = WINDOWED.filter { capabilities.contains(it) }
        if (supported.isNotEmpty()) return supported
        return if (capabilities.isEmpty()) listOf(HealthCapability.HEART_RATE) else emptyList()
    }

    /**
     * 是否要顺带刷新一次电量。
     *
     * 电量是**设备属性**（F-WEAR-09 记录页卡片要显示），不是窗口型测量；
     * 能力集为空时也照样问一次（同 [targets] 的理由）。
     */
    fun shouldRefreshBattery(capabilities: Set<HealthCapability>): Boolean =
        capabilities.isEmpty() || capabilities.contains(HealthCapability.BATTERY)
}
