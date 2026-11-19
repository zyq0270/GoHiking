package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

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
): List<HealthDayGroup> {
    val capabilities = (stored.keys + live.keys).filter { it != HealthCapability.UNKNOWN }
    val byDay = LinkedHashMap<LocalDate, MutableMap<HealthCapability, MutableList<HealthSample>>>()
    for (capability in capabilities) {
        val merged = mergeHistory(stored[capability].orEmpty(), live[capability].orEmpty())
        for (sample in merged) {
            val day = sample.measuredAtMs?.toLocalDate() ?: sample.receivedAtMs.toLocalDate()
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

/** 毫秒时刻 → 本地日期（手机时区）。 */
internal fun Long.toLocalDate(): LocalDate =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

/**
 * 该天某项能力**最后一条样本**自带的**来源**（wire 串 + 显示名快照）。
 *
 * ## ⚠ 为什么来源要跟着「那一条样本」走（PRD `F-WEAR-44` ⑥）
 *
 * - 这一页显示的是「**那一天落下来的数据**」⇒ 来源必须与那一行**同源**
 *   （否则会出现「值是手表测的、来源却写本机计步器」这种自相矛盾）；
 * - ⚠⚠ **不能用「实时快照」的来源**：设备没连上时快照是空的 ⇒ 来源也会跟着空
 *   ⇒ 就会出现「**有值却没来源**」（违反「有值 ⇒ 显示来源」这条红线）。
 *
 * @return 来源；该天该项**没有样本** ⇒ null（⇒ 界面不显示来源那一行）。
 */
fun sourceOfLastSample(group: HealthDayGroup, capability: HealthCapability): SampleSource? {
    val sample = group.lastSampleOf(capability) ?: return null
    return SampleSource(sourceId = sample.sourceId, sourceName = sample.sourceName)
}
