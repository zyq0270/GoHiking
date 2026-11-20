package com.gohiking.core.wearable.driver.huawei.sleep

import java.time.LocalDate
import java.time.LocalDateTime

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
 * @property localDate 这一天的**本地日期**（⚠ **解析层口径** = 按「分段开始时刻」归属；
 *   ⚠⚠ **生产侧**的分夜走 `SleepNights.groupByConnectedComponent`（按「时间连通分量」））。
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
 * **华为表睡眠的「解析层」日级数据结构 + 时区偏移范围常量**（**纯 Kotlin 纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐⭐ 口径界线：**解析层 vs 生产侧**（**两套口径不要混用**）
 *
 * | | 分组口径 | 用途 |
 * |---|---|---|
 * | **解析层**（本文件） | ⚠ **只做字节级解析**（`sleep_state.bin` / `sleep_data.bin`） ⇒ ⇒ **不再做日级聚合** | 只产出**分段**（`SleepDaySegment`）⇒ ⇒ **分夜交给生产侧** |
 * | ⚠⚠ **生产侧** | ⚠⚠ **按「时间连通分量」**（`SleepNights.groupByConnectedComponent`） | **落库 + 界面上的「一夜」** ⇒ **库里一行 = 一个物理夜** |
 *
 * ⚠⚠ **为什么生产侧不能按本地日期**（两条都踩过）：
 * - **同一物理夜中间醒一次**（23:10–00:30 + 01:00–07:05）⇒ ⇒ 按日期分组会把它切成**两夜**
 *   ⇒ ⇒ 库里一行 ≠ 物理夜 ⇒ ⇒ 界面上的「这一夜」被劈成两半；
 * - **同一物理夜的不同来源归属日可能不同**（表侧 23:10→07:05 算 11-19、戒指侧 00:10→01:00 算 11-20）
 *   ⇒ ⇒ 按日期分组 ⇒ ⇒ **跨源同夜永远融不到一起**。
 *
 * ## ⚠ 为什么「按本地日期聚合」的**函数**已被移除（2026-11-20）
 *
 * - ⚠ `aggregateByLocalDate` / `aggregateForDate`（**按本地日期聚合**）**已无任何生产调用方**
 *   ⇒ ⇒ 生产侧走 `SleepNights.groupByConnectedComponent`；
 *   ⇒ ⇒ 离线标定台（`HuaweiSleepBench`）与真机走的是**协调器**（`HuaweiSleepCoordinator`）
 *   ⇒ ⇒ **同样不用**这两个函数 ⇒ ⇒ 属于**孤儿代码** ⇒ ⇒ 删掉；
 * - ⚠ **归属日口径不变**：`localDate` 仍是**分量首段起点**的本地日期（按「开始时刻」归属）。
 *
 * ## ⚠ 为什么用 [java.time.ZoneOffset] 而不是 [java.time.ZoneId]
 *
 * 官方 native 拿到的是一个**固定的偏移小时数**（`tzHours = tz/100.0 + (tz%100)/60.0`）
 * ⇒ ⇒ 本层也只认**一个固定偏移**（[java.time.ZoneOffset]）⇒
 * ⇒ **不引入夏令时规则**（那会让「昨天/今天」的边界随日期变化 ⇒ 更难自证）。
 */
object HuaweiSleepDay {

    /**
     * **时区偏移的合法范围（分钟）** —— `ZoneOffset` 只允许 ±18 小时。
     *
     * ⚠ 超范围的偏移**会被夹到边界**（**不抛异常** ⇒ 真机上不会因一个脏值崩掉）；
     * ⚠ **夹取在哪做**：由使用方各自的 `zoneOffsetOf`（`HuaweiSleepLog` / `SleepNights`）负责
     * ⇒ ⇒ 本文件**不再有换算代码**（**只留数据结构 + 范围常量**）。
     */
    const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60
}
