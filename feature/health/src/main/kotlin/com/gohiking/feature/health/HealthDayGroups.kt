package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * **某一天**的健康数据（健康页按天切换时的一页）。
 *
 * @property day 该天的**本地日期**（手机时区）。
 * @property samples 该天的样本（能力 → 当天的样本，按测量时刻升序）。
 */
data class HealthDayGroup(
    val day: LocalDate,
    val samples: Map<HealthCapability, List<HealthSample>>,
) {
    /** 该天某项能力的**最后一条**样本（= 那天结束时的值）。 */
    fun lastSampleOf(capability: HealthCapability): HealthSample? = samples[capability]?.lastOrNull()
}

/**
 * 把「数据库里的历史」+「本次会话的实时缓冲」按**本地日期**分组（**今天在前**）。
 *
 * ## ⚠ 为什么要按天分组
 *
 * 手表的分钟块是**环形缓冲**（实测存 **183 块 ≈ 6 天**）⇒ 一次拉回来就是 6 天的数据。
 * 全画在一张图上 ⇒ **今天的数据被压成最右边一条细线**（用户反馈「没有今天的数据」）
 * ⇒ ⇒ **按天分组 + 按天切换**（所有者 2026-11-19 指示：日期提到页面上方、可左右滑动、
 * 图表只显示所选日期的数据）。
 *
 * @param stored 数据库里的历史（跨重启还在）。
 * @param live 本次会话的实时缓冲（更新鲜，覆盖同一条）。
 * @return 按日期**降序**（今天 → 昨天 → …）的分组；没有数据 ⇒ 空列表。
 */
fun buildDayGroups(
    stored: Map<HealthCapability, List<HealthSample>>,
    live: Map<HealthCapability, List<HealthSample>>,
    /**
     * ⚠⚠ **时区偏移（分钟）**（审查修复：**STD-5-10**）。
     *
     * ⚠ **归属日必须与 ViewModel / 界面同一套偏移** ⇒ ⇒ 这里是**注入**的
     *   ⇒ ⇒ 跨时区时归属日与「测于 HH:mm」**对得上**。
     */
    tzOffsetMinutes: Int = currentLocalTzOffsetMinutes(),
): List<HealthDayGroup> {
    val capabilities = (stored.keys + live.keys).filter { it != HealthCapability.UNKNOWN }
    val byDay = LinkedHashMap<LocalDate, MutableMap<HealthCapability, MutableList<HealthSample>>>()
    for (capability in capabilities) {
        val merged = mergeHistory(stored[capability].orEmpty(), live[capability].orEmpty())
        for (sample in merged) {
            val day = sample.measuredAtMs?.toLocalDate(tzOffsetMinutes)
                ?: sample.receivedAtMs.toLocalDate(tzOffsetMinutes)
            byDay.getOrPut(day) { LinkedHashMap() }
                .getOrPut(capability) { mutableListOf() }
                .add(sample)
        }
    }
    return byDay.entries
        .sortedByDescending { it.key }
        .map { (day, perCapability) ->
            HealthDayGroup(
                day = day,
                samples = perCapability.mapValues { (_, list) -> list.sortedBy { it.measuredAtMs ?: it.receivedAtMs } },
            )
        }
}

/**
 * 毫秒时刻 → 本地日期（⚠ **按给定偏移**算 ⇒ 不读系统默认时区）。
 *
 * ⚠⚠ **审查修复：STD-5-10** —— 原先读 `ZoneId.systemDefault()`
 *   ⇒ ⇒ 与 ViewModel 注入的偏移**可能不是一份** ⇒ ⇒ 归属日与显示时刻会错位。
 */
internal fun Long.toLocalDate(tzOffsetMinutes: Int): LocalDate =
    Instant.ofEpochMilli(this)
        .atOffset(ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60))
        .toLocalDate()
