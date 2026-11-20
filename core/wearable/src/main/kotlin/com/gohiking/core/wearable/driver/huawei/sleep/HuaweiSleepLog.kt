package com.gohiking.core.wearable.driver.huawei.sleep

import com.gohiking.core.wearable.domain.SleepNight
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * **睡眠取数的日志格式化**（**纯字符串** ⇒ 可 JVM 单测）。
 *
 * ## ⭐ 为什么单独一个文件（而不是直接把 `Timber.i` 写在解析器里）
 *
 * - 【实证】仓库纪律：**日志必须打在协程体里** ⇒ `Timber` 的 tag 取自
 *   「调用栈里第一个非 timber 帧」⇒ 写在 lambda 里 ⇒ tag 变成**合成的 lambda 类名**
 *   ⇒ `adb logcat -s <Tag>:V` **根本抓不到**（2026-11-19 真机踩过）；
 * - ⇒ 所以这里**只产出字符串**（纯函数 ⇒ 单测能断言格式），
 *   **由调用方在协程体里** `Timber.i("wearable.huawei.sleep %s", …)`。
 *
 * ## ⚠ 格式：**纯 ASCII 值 + 中文标签**
 *
 * 目标（真机一眼能核）：
 *
 * ```
 * wearable.huawei.sleep parse state=1024 seg=5 丢弃=0 | data acc=1200 ppg=1200 未知type=0
 * wearable.huawei.sleep day=2026-11-19 入睡=23:10 醒来=07:05 总时长=7h55m 分段=3
 * ```
 *
 * - ⚠ **值一律 ASCII**（`7h55m` / `23:10` / `2026-11-19`）⇒ **可被脚本解析**；
 * - ⚠ **标签用中文**（`入睡` / `醒来` / `总时长` / `分段`）⇒ 人一眼能读；
 * - ⚠ **不用中文标点**（全部用 `=` / `|` / `:`）⇒ grep / 切分都稳。
 */
object HuaweiSleepLog {

    /**
     * **本地时刻**的格式（`HH:mm`）。
     *
     * ⚠ `Locale.ROOT` ⇒ 不随系统语言变（有些语言会用别的数字/符号 ⇒ 会破坏可解析性）。
     */
    private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /**
     * **第一行日志**（解析摘要）。
     *
     * ```
     * parse state=1024 seg=5 丢弃=0 | data acc=1200 ppg=1200 未知type=0
     * ```
     *
     * @param stateBytes `sleep_state.bin` 的**字节数**（**没取到 ⇒ null** ⇒ 打成 `-`）。
     * @param state `sleep_state.bin` 的解析结果（**没取到 ⇒ null**）。
     * @param dataBytes `sleep_data.bin` 的**字节数**（**没取到 ⇒ null** ⇒ 打成 `-`）。
     * @param data `sleep_data.bin` 的解析结果（**没取到 ⇒ null**）。
     * @return **一行**文本（**不含** `wearable.huawei.sleep ` 前缀 ⇒ 由调用方拼）。
     */
    fun parseSummaryLine(
        stateBytes: Int?,
        state: SleepStateParseResult?,
        dataBytes: Int?,
        data: SleepDataParseResult?,
    ): String {
        val stateSize = stateBytes?.toString() ?: "-"
        val segCount = state?.segments?.size ?: 0
        val discarded = state?.trailingBytesDiscarded ?: 0
        val accCount = data?.accRecords?.size ?: 0
        val ppgCount = data?.ppgRecords?.size ?: 0
        val unknownTypes = data?.unknownTypeCount ?: 0
        return "parse state=$stateSize seg=$segCount 丢弃=$discarded | " +
            "data acc=$accCount ppg=$ppgCount 未知type=$unknownTypes"
    }

    /**
     * **第二行日志**（某一天的汇总）。
     *
     * ```
     * day=2026-11-19 入睡=23:10 醒来=07:05 总时长=7h55m 分段=3
     * ```
     *
     * @param summary 一天的汇总。
     * @return **一行**文本（**不含** `wearable.huawei.sleep ` 前缀）。
     */
    fun daySummaryLine(summary: SleepDaySummary): String {
        val fallAsleep = summary.fallAsleepLocal?.let { TIME_FORMAT.format(it) } ?: "-"
        val wakeUp = summary.wakeUpLocal?.let { TIME_FORMAT.format(it) } ?: "-"
        return "day=${summary.localDate} 入睡=$fallAsleep 醒来=$wakeUp " +
            "总时长=${formatDuration(summary.totalSleepSeconds)} 分段=${summary.segments.size}"
    }

    /**
     * **第二行日志**（某一天的汇总）—— **统一结构版**（2026-11-20 新增）。
     *
     * ```
     * day=2026-11-19 入睡=23:10 醒来=07:05 总时长=7h55m 分段=3
     * ```
     *
     * ## ⚠⚠ **输出与 [daySummaryLine]（汇总版）逐字相同**
     *
     * ⚠⚠ **日志格式一个字都不许变** —— 2026-11-21 真机自证要靠它核对
     * ⇒ ⇒ 改成用**统一结构**（[SleepNight]）拼装之后，输出**必须**一模一样
     * ⇒ ⇒ 单测把两个版本**对拍**（改一个 ⇒ 立刻红）。
     *
     * ⚠ **本地时刻要靠时区偏移换算**（统一结构里存的是**绝对时刻** ⇒ 换算回 `HH:mm`
     * 需要偏移）⇒ ⇒ 偏移**由调用方注入**（**不依赖系统默认时区** ⇒ 单测稳）。
     *
     * @param night 一夜（统一结构）。
     * @param tzOffsetMinutes 时区偏移（分钟；东八区 = `480`）。
     * @return **一行**文本（**不含** `wearable.huawei.sleep ` 前缀）。
     */
    fun daySummaryLine(night: SleepNight, tzOffsetMinutes: Int): String {
        val offset = zoneOffsetOf(tzOffsetMinutes)
        val fallAsleep = night.fallAsleepAtMs?.let { TIME_FORMAT.format(localTimeOf(it, offset)) } ?: "-"
        val wakeUp = night.wakeUpAtMs?.let { TIME_FORMAT.format(localTimeOf(it, offset)) } ?: "-"
        return "day=${night.localDate} 入睡=$fallAsleep 醒来=$wakeUp " +
            "总时长=${formatDuration(night.totalSleepMs / 1000)} 分段=${night.segments.size}"
    }

    /**
     * 时区偏移（分钟）→ [ZoneOffset]（**夹到合法范围**，**不抛异常**）。
     *
     * ⚠ 范围常量**复用** [HuaweiSleepDay.MAX_TZ_OFFSET_MINUTES]（唯一出处 ⇒ 不会两处跑偏）。
     */
    private fun zoneOffsetOf(tzOffsetMinutes: Int): ZoneOffset =
        ZoneOffset.ofTotalSeconds(
            tzOffsetMinutes.coerceIn(
                -HuaweiSleepDay.MAX_TZ_OFFSET_MINUTES,
                HuaweiSleepDay.MAX_TZ_OFFSET_MINUTES,
            ) * 60,
        )

    /** 绝对时刻（epoch 毫秒）→ 本地时刻（按注入的偏移换算）。 */
    private fun localTimeOf(epochMs: Long, offset: ZoneOffset): LocalDateTime =
        Instant.ofEpochMilli(epochMs).atOffset(offset).toLocalDateTime()

    /**
     * **时长 → `7h55m` 这样的 ASCII 串**。
     *
     * - **不足 1 小时** ⇒ `45m`（**不写成 `0h45m`** ⇒ 一眼能看出「不到一小时」）；
     * - **整小时** ⇒ `8h0m`（**保留 `0m`** ⇒ 格式统一 ⇒ 好切分）。
     *
     * @param seconds 时长（秒）；**负数按 0 处理**。
     */
    fun formatDuration(seconds: Long): String {
        val safe = if (seconds < 0) 0L else seconds
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        return if (hours > 0) "${hours}h${minutes}m" else "${minutes}m"
    }

    /**
     * **可选的补充行**：`state` 里有**非法记录**时打一行（**只在非 0 时才打**）。
     *
     * ```
     * state 非法记录=2（start=0 或 end<=start ⇒ 官方记 errCode 0x66 ⇒ 已丢弃）
     * ```
     *
     * @param state `sleep_state.bin` 的解析结果；**null / 0 ⇒ null**（**不打这行**）。
     */
    fun invalidRecordsNote(state: SleepStateParseResult?): String? {
        val invalid = state?.invalidRecordCount ?: 0
        if (invalid <= 0) return null
        return "state 非法记录=$invalid（start=0 或 end<=start ⇒ 官方记 errCode 0x66 ⇒ 已丢弃）"
    }

    /**
     * **可选的补充行**：`sleep_data.bin` **解析失败**时打一行（**只在失败时打**）。
     *
     * ```
     * data 解析失败位置=1234 原因=ACC 长度越界（声明 200 字节，剩余 12）
     * ```
     *
     * @param data `sleep_data.bin` 的解析结果；**没失败 ⇒ null**（**不打这行**）。
     */
    fun failureNote(data: SleepDataParseResult?): String? {
        val offset = data?.failureOffset ?: return null
        val reason = data.failureReason ?: "未知原因"
        return "data 解析失败位置=$offset 原因=$reason"
    }

    /**
     * **可选的补充行**：`state` 的**时间跨度**（UTC epoch 秒 ⇒ 可直接与文件字节对拍）。
     *
     * ```
     * state 时间=1795101000..1795129500
     * ```
     *
     * ⚠ **给真机自证用**：报告 §8.2 判据第 2 条要核「按 u32 LE 解出的是 ≈1.7e9」
     * ⇒ ⇒ 这一行直接给出**首尾两个时刻**（**秒级 epoch ⇒ 一眼能看出量级**）。
     *
     * @param state `sleep_state.bin` 的解析结果；**没有分段 ⇒ null**（**不打这行**）。
     */
    fun stateRangeNote(state: SleepStateParseResult?): String? {
        val segments = state?.segments ?: return null
        if (segments.isEmpty()) return null
        val first = segments.minOf { it.startEpochSeconds }
        val last = segments.maxOf { it.endEpochSeconds }
        return "state 时间=$first..$last"
    }

    /**
     * **可选的补充行**：`data` 的**取证摘要**（ACC 的 len 分布 / PPG 的 count 范围 / 各自时间跨度）。
     *
     * ```
     * data acc len 分布=6x1200 时间=1795101000..1795199999 | ppg count 范围=20..40 数量=1200 时间=1795101000..1795199999
     * ```
     *
     * ## ⚠ 为什么加这一行（真机自证用）
     *
     * 取证报告 §8.3 的判据要核三件事：
     *
     | 要核的 | 这一行怎么给 |
     |---|---|
     | **ACC 的 `len` 是否恒为 6** | `acc len 分布=6x1200`（**恒 6 ⇒ 只有一个 6**） |
     | **PPG 的步长 / count** | `ppg count 范围=20..40`（**count = 压缩波形字节数**） |
     | **ACC / PPG 时间轴是否与 state 区间吻合** | 各自给**首尾 epoch 秒** ⇒ 可与 `state 时间=` 对拍 |
     *
     * @param data `sleep_data.bin` 的解析结果；**没有任何记录 ⇒ null**（**不打这行**）。
     */
    fun accPpgDetailLine(data: SleepDataParseResult?): String? {
        val acc = data?.accRecords.orEmpty()
        val ppg = data?.ppgRecords.orEmpty()
        if (acc.isEmpty() && ppg.isEmpty()) return null
        val parts = mutableListOf<String>()
        if (acc.isNotEmpty()) {
            val histogram = acc.groupingBy { it.payloadLength }.eachCount()
                .toSortedMap()
                .entries
                .joinToString(",") { "${it.key}x${it.value}" }
            parts += "acc len 分布=$histogram 时间=${acc.first().timeEpochSeconds}..${acc.last().timeEpochSeconds}"
        }
        if (ppg.isNotEmpty()) {
            val counts = ppg.map { it.count }
            parts += "ppg count 范围=${counts.min()}..${counts.max()} 数量=${ppg.size} " +
                "时间=${ppg.first().timeEpochSeconds}..${ppg.last().timeEpochSeconds}"
        }
        return "data ${parts.joinToString(" | ")}"
    }
}
