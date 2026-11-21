package com.gohiking.core.data.impl.sleep

import com.gohiking.core.data.repository.SleepRepository
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.driver.huawei.sleepflow.SleepNightSink
import javax.inject.Inject
import timber.log.Timber

/**
 * **睡眠夜的落库出口**（`core:data` 侧的实现；PRD `F-WEAR-44` ㉔）。
 *
 * ## ⭐ 它就是「通道的另一端」
 *
 * ```
 * 驱动（core:wearable）
 *   ⇒ 解析出几夜（driver/huawei/sleepflow/HuaweiSleepCoordinator）
 *   ⇒ 交给 [SleepNightSink]（**接口在 core:wearable**）
 *   ⇒ ★ 本类接住 ⇒ 逐夜 [SleepRepository.persist]
 * ```
 *
 * ## ⭐⭐ 为什么依赖方向仍然是 `core:data → core:wearable`
 *
 * - **驱动不许 import `core:data`**（⇒ 驱动只知道接口 [SleepNightSink]）
 *   ⇒ ⇒ **反向依赖根本不会发生**（⇒ 编译期就挡住）；
 * - ⇒ ⇒ 本类在 `core:data` 里、接口在 `core:wearable` 里 ⇒ ⇒ **依赖方向没变**。
 *
 * ## ⚠ 「一批夜 ⇒ 逐夜落库」
 *
 * - 一个文件里**可能有多个归属日** ⇒ ⇒ 产出**多夜** ⇒ ⇒ **一夜一次 `persist`**；
 * - ⚠ **替换语义在仓储里**（同一 `(来源, 首段起点)` 再写 ⇒ 库里只有一夜）
 *   ⇒ ⇒ 本类**不去重**（⇒ 重复交同一批 ⇒ 库里还是一夜 ⇒ **不会重复计数**）。
 *
 * ## ⚠ 某一夜落库失败 ⇒ **异常照抛**
 *
 * - 抛给驱动侧 ⇒ 驱动只记日志、**不阻断连接**（⇒ 连接流程不受落库失败影响）；
 * - ⚠ 已经落成功的那几夜**留在库里**（⇒ 下次重连会**覆盖**它们 ⇒ 不会重复计数）。
 */
class SleepRepositorySink @Inject constructor(
    private val repository: SleepRepository,
) : SleepNightSink {

    /**
     * **逐夜落库**。
     *
     * ## ⚠⚠ 同源批次**自重叠**守卫
     *
     * - 仓储的替换语义是「**同源 + 区间精确重叠** ⇒ 旧夜被整行删掉」
     *   ⇒ ⇒ 如果**同一批**里有两夜**同源且区间相交** ⇒ 后者会把前者**静默删掉**
     *   ⇒ ⇒ **数据丢失**（而且日志里什么都看不出来 ⇒ 最坏的一种 bug）；
     * - ⚠ 生产侧（`SleepNights.groupByConnectedComponent`）**已经**按**连通分量**分组
     *   ⇒ ⇒ 理论上**不该发生** ⇒ ⇒ 这道守卫是「**防生产侧口径改错**」的兜底；
     * - ⇒ ⇒ 同一批里若两夜**同源且区间相交** ⇒ **记日志**并**跳过相交的后者**
     *   （⚠ 跳过而不是删除 ⇒ 至少留了痕迹、且不会互删）。
     *
     * @param nights 这一批夜（**空 ⇒ 什么都不做**）。
     * @param tzOffsetMinutes 落这一批夜时的**时区偏移**（分钟）⇒ 随夜一起存下来。
     */
    override suspend fun onNights(nights: List<SleepNight>, tzOffsetMinutes: Int) {
        // ⚠ 本批里**已接受**的夜（用来判「后者是否与前者同源且相交」）
        val accepted = mutableListOf<SleepNight>()
        for (night in nights) {
            val fall = night.fallAsleepAtMs
            val wake = night.wakeUpAtMs
            if (fall == null || wake == null) {
                // ⚠ 没有区间 ⇒ 没法判重叠 ⇒ 交给仓储自己处理（仓储会「不落库」）
                continue
            }
            val conflicting = accepted.firstOrNull { it.overlapsSameSource(night) }
            if (conflicting != null) {
                Timber.w(
                    "同一批里同源的两夜区间相交 ⇒ 跳过后者（source=%s，%d..%d vs %d..%d）" +
                        "（生产侧本应已按连通分量分组 ⇒ 这是口径出错的兜底）",
                    night.sourceId,
                    conflicting.fallAsleepAtMs,
                    conflicting.wakeUpAtMs,
                    fall,
                    wake,
                )
                continue
            }
            accepted += night
            repository.persist(night, tzOffsetMinutes)
        }
    }

    /**
     * 两夜是否「**同源**且**区间精确重叠**」。
     *
     * ⚠ **半开区间**（`a.fall < b.wake && a.wake > b.fall`）⇒ **相接不算重叠**
     *   ⇒ ⇒ 白天补觉（前觉 07:05 醒、补觉 13:00 睡）**不会被判成冲突**。
     * ⚠⚠ **禁止 epsilon**：放宽 ⇒ 「相邻但独立」的两段被判成重叠 ⇒ **误丢合法补觉**。
     */
    private fun SleepNight.overlapsSameSource(other: SleepNight): Boolean {
        if (sourceId != other.sourceId) return false
        val aFall = fallAsleepAtMs ?: return false
        val aWake = wakeUpAtMs ?: return false
        val bFall = other.fallAsleepAtMs ?: return false
        val bWake = other.wakeUpAtMs ?: return false
        return aFall < bWake && aWake > bFall
    }
}
