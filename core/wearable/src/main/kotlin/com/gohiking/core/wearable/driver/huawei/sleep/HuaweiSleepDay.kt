package com.gohiking.core.wearable.driver.huawei.sleep

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * **某一天的一个睡眠分段**（**本地时刻**）。
 *
 * @property startEpochSeconds 区间开始（**UTC** epoch 秒）。
 * @property endEpochSeconds 区间结束（**UTC** epoch 秒）。
 * @property startLocal 区间开始的**本地**时刻（按注入的时区偏移换算）。
 * @property endLocal 区间结束的**本地**时刻。
 * @property durationSeconds 这一段的时长（秒）。
 */
data class SleepDaySegment(
    val startEpochSeconds: Long,
    val endEpochSeconds: Long,
    val startLocal: LocalDateTime,
    val endLocal: LocalDateTime,
    val durationSeconds: Long,
)

/**
 * **某一天的睡眠汇总**（**只给区间级结果** ⇒ **没有深睡 / REM**）。
 *
 * ## ⚠⚠ 这里**没有**「深睡时长 / REM 时长 / 睡眠评分」
 *
 * 【实证】那些是官方用**闭源 `libCPC.so`** 从 PPG + 加速度**算**出来的
 * ⇒ ⇒ 我们**算不出来** ⇒ ⇒ **不编**（PRD 红线）。
 *
 * @property localDate 这一天的**本地日期**（= 归属口径，见 `HuaweiSleepDay`）。
 * @property tzOffsetMinutes 本次换算用的**时区偏移（分钟）**（可注入 ⇒ 单测稳定）。
 * @property fallAsleepLocal **入睡时刻**（= 当天第一段的开始；**本地**）；**没有分段 ⇒ null**。
 * @property wakeUpLocal **醒来时刻**（= 当天最后一段的结束；**本地**）；**没有分段 ⇒ null**。
 * @property totalSleepSeconds **总睡眠时长（秒）** = 当天各段时长之和。
 * @property segments 当天的分段（**按开始时刻升序**）。
 * @property wakeUpCount **醒来次数** = 分段数 − 1（**0 段 ⇒ 0**）。
 */
data class SleepDaySummary(
    val localDate: LocalDate,
    val tzOffsetMinutes: Int,
    val fallAsleepLocal: LocalDateTime?,
    val wakeUpLocal: LocalDateTime?,
    val totalSleepSeconds: Long,
    val segments: List<SleepDaySegment>,
    val wakeUpCount: Int,
)

/**
 * **睡眠的日级聚合** —— **纯 Kotlin 纯函数**（⇒ 可 JVM 单测）。
 *
 * ## ⭐ 口径（三条，全部写死在这里，别各处另搞一套）
 *
 * 1. **归属：按「分段开始时刻」的本地日期** ⇒ **跨本地午夜的那一段，
 *    整个算在「它开始的那一天」**（夜里 23:10 → 第二天 07:05 ⇒ 算 **11-19** 那天）。
 *    ⚠ 这是**自定的口径**（官方是按 `statusInDayArr` 的逐分钟状态切分 ⇒ 口径不同）⇒
 *    ⇒ **写清楚**（KDoc + 日志里 `day=` 就是这个日期）。
 * 2. **时区偏移可注入**（[aggregateByLocalDate] 的 `tzOffsetMinutes`）⇒
 *    ⇒ **不依赖系统默认时区** ⇒ 单测稳定 ⇒ 真机上由调用方给手机当前的本地偏移。
 * 3. **时长 = 各段 `end − start` 之和**（**不做跨天切分** ⇒ 跨天那一段算满整个时长）。
 *
 * ## ⚠ 为什么用 [ZoneOffset] 而不是 [java.time.ZoneId]
 *
 * 官方 native 拿到的是一个**固定的偏移小时数**（`tzHours = tz/100.0 + (tz%100)/60.0`）
 * ⇒ ⇒ 本聚合也只认**一个固定偏移**（[ZoneOffset]）⇒
 * ⇒ **不引入夏令时规则**（那会让「昨天/今天」的边界随日期变化 ⇒ 更难自证）。
 */
object HuaweiSleepDay {

    /**
     * **时区偏移的合法范围（分钟）** —— `ZoneOffset` 只允许 ±18 小时。
     *
     * ⚠ 超范围的偏移**会被夹到边界**（**不抛异常** ⇒ 真机上不会因一个脏值崩掉）。
     */
    const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

    /**
     * 把分段按**本地日期**分组 ⇒ 每组一份汇总。
     *
     * @param segments 分段列表（**可以乱序** ⇒ 内部会按开始时刻排序）。
     * @param tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— **可注入**。
     * @return 汇总列表（**按本地日期升序**）；**没有分段 ⇒ 空列表**。
     */
    fun aggregateByLocalDate(
        segments: List<SleepStateSegment>,
        tzOffsetMinutes: Int,
    ): List<SleepDaySummary> {
        if (segments.isEmpty()) return emptyList()
        val offset = zoneOffsetOf(tzOffsetMinutes)
        val ordered = segments.sortedBy { it.startEpochSeconds }
        val grouped = ordered.groupBy { localDateOf(it.startEpochSeconds, offset) }
        return grouped.keys.sorted().map { date ->
            summarize(date, grouped[date].orEmpty(), tzOffsetMinutes, offset)
        }
    }

    /**
     * 取**某一天**的汇总。
     *
     * @param segments 分段列表。
     * @param tzOffsetMinutes **时区偏移（分钟）**（可注入）。
     * @param localDate 想要的**本地日期**。
     * @return 汇总；**那天没有分段 ⇒ null**。
     */
    fun aggregateForDate(
        segments: List<SleepStateSegment>,
        tzOffsetMinutes: Int,
        localDate: LocalDate,
    ): SleepDaySummary? =
        aggregateByLocalDate(segments, tzOffsetMinutes).firstOrNull { it.localDate == localDate }

    /** 汇总一天的分段（**内部**）。 */
    private fun summarize(
        date: LocalDate,
        daySegments: List<SleepStateSegment>,
        tzOffsetMinutes: Int,
        offset: ZoneOffset,
    ): SleepDaySummary {
        val ordered = daySegments.sortedBy { it.startEpochSeconds }
        val mapped = ordered.map { segment ->
            SleepDaySegment(
                startEpochSeconds = segment.startEpochSeconds,
                endEpochSeconds = segment.endEpochSeconds,
                startLocal = localTimeOf(segment.startEpochSeconds, offset),
                endLocal = localTimeOf(segment.endEpochSeconds, offset),
                durationSeconds = segment.durationSeconds,
            )
        }
        return SleepDaySummary(
            localDate = date,
            tzOffsetMinutes = tzOffsetMinutes,
            fallAsleepLocal = mapped.firstOrNull()?.startLocal,
            wakeUpLocal = mapped.lastOrNull()?.endLocal,
            totalSleepSeconds = mapped.sumOf { it.durationSeconds },
            segments = mapped,
            wakeUpCount = (mapped.size - 1).coerceAtLeast(0),
        )
    }

    /** 把偏移夹到 [ZoneOffset] 的合法范围（**不抛异常**）。 */
    private fun zoneOffsetOf(tzOffsetMinutes: Int): ZoneOffset =
        // ⚠ `ZoneOffset` 只有 `ofTotalSeconds`（没有 `ofTotalMinutes`）⇒ 分钟 × 60
        ZoneOffset.ofTotalSeconds(
            tzOffsetMinutes.coerceIn(-MAX_TZ_OFFSET_MINUTES, MAX_TZ_OFFSET_MINUTES) * 60,
        )

    /** UTC 秒 → 本地日期。 */
    private fun localDateOf(epochSeconds: Long, offset: ZoneOffset): LocalDate =
        Instant.ofEpochSecond(epochSeconds).atOffset(offset).toLocalDate()

    /** UTC 秒 → 本地时刻。 */
    private fun localTimeOf(epochSeconds: Long, offset: ZoneOffset): LocalDateTime =
        Instant.ofEpochSecond(epochSeconds).atOffset(offset).toLocalDateTime()
}
