package com.gohiking.feature.health

import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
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
 * 该天该指标的**来源**（wire 串 + 显示名快照）—— 与「界面上那个值」**同一批行**。
 *
 * ## ⚠⚠ 为什么**不能**取「最后一条样本」（2026-11-19 真机实测：派生量整行没有来源）
 *
 * - 界面上**派生量**（步数 / 活动距离 / 活动卡路里）的值 = **当天合计** = **Σ 窗口行增量**
 *   （见 [dayTotalOf]）⇒ **值是「那批窗口行」算出来的**；
 * - 而「该天最后一条样本」通常是**本次会话的实时缓冲行**（分钟级、**会话累计值**）
 *   ⇒ ⚠⚠ 它**不是**产生那个值的那批行 ⇒ 来源取自它 = **值与来源不同源**；
 * - ⚠⚠ 更糟：华为驱动**故意不写来源**（`sourceId = "unknown"` / `sourceName = null`，
 *   KDoc：来源由**数据层**在**落库时**按当时绑定的设备补上 —— 驱动层「不编」来源）
 *   ⇒ **实时缓冲行天生没有来源** ⇒ 取「最后一条」⇒ 来源**整行消失**
 *   （所有者真机截图：心率 / 血氧有来源，**步数 / 活动距离 / 活动卡路里没有**）。
 *
 * ## ⇒ 口径：**来源跟着值走**（同一批行）
 *
 * 1. **有窗口行** ⇒ 来源取**窗口行**（值就是它们算出来的 ⇒ 同一批行 ⇒ 不会自相矛盾）
 *    ⇒ 批内按**时间升序**取**最后一条带来源的**（老数据里有些行没来源 ⇒ 换一个更可靠的）；
 * 2. **没有窗口行** ⇒ 退回「**其它样本**」（率值类的值 = 最后一条样本的值 ⇒ 来源跟着那一条走）。
 *
 * ## ⚠ 老数据（已落库、来源为空的行）怎么办
 *
 * - 批内**还有**别的行带来源 ⇒ 取那条（**不编造**，只是换一条更可靠的）；
 * - 整批行都取不到 ⇒ **null** ⇒ 界面**不显示来源那一行**
 *   （⚠ 绝不返回「未知来源」这种断言 —— 见 `wearSourceLabel` 的 KDoc）。
 *
 * ## ⚠⚠ **已无生产调用点**（oracle 复审 2026-11-20 · m3-3）
 *
 * ⚠ 健康页的指标行**不再**逐项显示来源（所有者 2026-11-19 裁定 ⇒ 改成**页级图例**）
 * ⇒ ⇒ 本函数在**生产代码里零调用点** ⇒ **保留**（有单测、且改动面大 ⇒ 不动它）
 * ⇒ ⇒ 只作「**数据口径**」的参考（它回答的是「这个值依据的是哪批行」）。
 *
 * @return 来源；该天该项没有样本 / 样本全都没有来源 ⇒ `null`（⇒ 界面不显示来源那一行）。
 */
fun sourceOfDayValue(group: HealthDayGroup, capability: HealthCapability): SampleSource? {
    val samples = group.samples[capability].orEmpty()
    if (samples.isEmpty()) return null
    // ⚠⚠ **窗口行优先**：当天合计 = Σ 窗口行增量（`dayTotalOf`）⇒ 值与来源必须同一批行
    //   ⚠ **再排除无值的窗口行**（与 `effectiveSourceIdOf` 同一口径）⇒ 否则「生效来源」
    //   与「来源行」可能落在**两条不同的行**上 ⇒ 界面上「合计」与「来源」对不上。
    val windowRows = samples.filter { it.isWindowRow() && it.value != null }
    val batch = if (windowRows.isNotEmpty()) windowRows else samples
    // ⚠ 批内取**最后一条带来源的**（`group.samples` 已按测量时刻升序 ⇒ 越靠后越新）
    batch.lastOrNull { it.sourceName?.isNotBlank() == true }
        ?.let { return SampleSource(sourceId = it.sourceId, sourceName = it.sourceName) }
    // ⚠ 名字空着、但**来源 id 认得出**（如手机传感器链）⇒ 界面仍能本地化出名字 ⇒ 也算「有来源」
    batch.lastOrNull { it.sourceId.isNotBlank() && it.sourceId != UNKNOWN_SOURCE_ID }
        ?.let { return SampleSource(sourceId = it.sourceId, sourceName = it.sourceName) }
    // ⚠⚠ 整批行都取不到来源 ⇒ **不显示来源那一行**（绝不编一个「未知来源」）
    return null
}
