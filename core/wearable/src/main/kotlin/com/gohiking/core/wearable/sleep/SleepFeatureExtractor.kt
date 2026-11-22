package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.sleep.ppg.PpgPeak
import com.gohiking.core.wearable.sleep.ppg.PpgPeakMetrics

/**
 * **逐分钟特征提取器** —— 在睡区间 + 原始数据 ⇒ **逐分钟特征向量**。
 *
 * ## ⭐ 输入 / 输出
 *
 * ```
 * 输入：List<SleepStateSegment>（在睡区间）
 *    + SleepDataParseResult（睡眠数据的解析结果：ACC 位图 + PPG 记录）
 *    + List<PpgPeak>（⚠ 可选：**解压后的 PPG 峰列表**；没有 ⇒ HRV 不可用）
 * 输出：List<SleepMinuteFeature>（**按分钟对齐**）
 * ```
 *
 * ## ⚠⚠⚠ **PPG 侧现在吃的是「峰列表」，不是「波形」**
 *
 * - 【实证】厂商表的 PPG 载荷是**逐峰列表**（取证报告 `SLEEP-PPG.md` §3.7）
 *   ⇒ ⇒ **没有采样点、没有固定采样率** ⇒ ⇒ **峰时刻自带 10 ms 量化**；
 * - ⇒ ⇒ **RR 间期 = 相邻两峰的时刻之差** ⇒ ⇒ HR / RMSSD / SDNN **全部**由峰间期算
 *   ⇒ ⇒ **采样率不再需要配置**（[SleepStageCalibration.ppgSampleRateHz] 已废弃）。
 *
 * ## ⚠⚠ **只在在睡区间内的分钟产特征**
 *
 * - 【实证】官方判定「该分钟在不在在睡区间」的口径 = `区间起 ≤ 分钟起点 < 区间止`
 *   （SLEEP-STAGE.md §3.4 / §2.6 的 `ModifyByTimeSeg`）⇒ ⇒ 我们照抄；
 * - ⇒ ⇒ **区间外的分钟不产任何特征**（不是产一个「全 0 的特征」）。
 *
 * ## ⚠ 体动怎么来的
 *
 * - **默认走 ACC 位图**（[ActivitySource.ACC_STATUS_BITS]）
 *   ⇒ 因为【实证】ACC `status` 是 16 个 4 秒格，而【未知】的只是**位的极性**
 *   ⇒ ⇒ 极性错了也只是**整列翻转**，可事后改；
 * - [ActivitySource.PPG_ARTIFACT] **本轮不实现**（没有连续波形 ⇒ 残差能量算不出来）
 *   ⇒ ⇒ 选它 ⇒ 体动特征恒为 `null`（**不可用**，不是 0）。
 *
 * ## ⚠ 时区**不参与**特征计算
 *
 * ⇒ 特征是**绝对时刻**上的 ⇒ ⇒ 只有「归属到哪一天」才需要时区 ⇒ ⇒
 * ⇒ 时区偏移在 [SleepStageResolver] 里**可注入**（⇒ 单测才稳）。
 */
class SleepFeatureExtractor(private val calibration: SleepStageCalibration) {

    /**
     * **提取逐分钟特征**。
     *
     * @param segments 在睡区间（⚠ 顺序不限、允许重叠 ⇒ 内部去重）。
     * @param data 睡眠数据（活动 + PPG 记录）的解析结果（ACC 位图在这里）。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（⚠ 可空 ⇒ **没有 ⇒ HRV 不可用**）。
     * @return 逐分钟特征（**按分钟起点升序**；⚠ **区间外的分钟不在其中**）。
     */
    fun extract(
        segments: List<SleepStateSegment>,
        data: SleepDataParseResult,
        ppgPeaks: List<PpgPeak> = emptyList(),
    ): List<SleepMinuteFeature> = extractIntervals(
        intervals = segments.map { it.toIntervalSegment() },
        data = data,
        ppgPeaks = ppgPeaks,
    )

    /**
     * **在「通用区间段」上提取逐分钟特征**（生产入口用；审查修复：SPC-3-01）。
     *
     * ⚠ **为什么多一个入口**：[SleepStageResolver.resolveStagedNights] 已经按
     * **时间连通分量**分好夜 ⇒ ⇒ 它手上拿到的就是**通用区间段**（毫秒）⇒ ⇒
     * 这里直接吃它 ⇒ ⇒ **不必**再从厂商区间重新推一遍分钟网格（⇒ 不会两套网格口径）。
     *
     * @param intervals 在睡区间（通用结构；⚠ 顺序不限、允许重叠 ⇒ 内部去重）。
     * @param data 睡眠数据（活动 + PPG 记录）的解析结果。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（⚠ 可空 ⇒ HRV 不可用）。
     * @return 逐分钟特征（**按分钟起点升序**；⚠ **区间外的分钟不在其中**）。
     */
    fun extractIntervals(
        intervals: List<SleepSegment>,
        data: SleepDataParseResult,
        ppgPeaks: List<PpgPeak> = emptyList(),
    ): List<SleepMinuteFeature> =
        // ⚠ 分钟网格对外一律是**毫秒**（[SleepMinuteFeature.startMs] 的口径）
        extractForMinutes(
            minuteStarts(intervals),
            data,
            ppgPeaks,
        )

    /**
     * **对**任意**分钟网格提特征**。
     *
     * ⚠ **为什么单独开一个入口**：诊断器要能看**区间外**的分钟长什么样
     * （「夜里 23:00 翻身」这种信息就在区间外）⇒ ⇒ 而 [extract] 的契约是
     * 「**只在在睡区间内**产特征」⇒ ⇒ 两个口径不能混。
     *
     * @param minutes 分钟起点列表（**epoch 毫秒**；⚠ 内部会去重 + 排序）。
     * @param data 睡眠数据（活动 + PPG 记录）的解析结果。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（可空 ⇒ HRV 不可用）。
     */
    fun extractForMinutes(
        minutes: List<Long>,
        data: SleepDataParseResult,
        ppgPeaks: List<PpgPeak> = emptyList(),
    ): List<SleepMinuteFeature> {
        val grid = minutes.distinct().sorted()
        if (grid.isEmpty()) return emptyList()
        val accSlots = expandAccSlots(data.accRecords)
        val peaksByMinute = bucketPeaks(ppgPeaks)
        val hasPpg = ppgPeaks.isNotEmpty()
        return grid.map { minute -> buildFeature(minute, accSlots, peaksByMinute, hasPpg) }
    }

    // ------------------------------------------------------------------ 分钟网格

    /**
     * **在睡区间覆盖到的分钟起点**（对齐**绝对整分钟**）。
     *
     * ⚠【实证】口径 = `区间起 ≤ 分钟起点 < 区间止`（官方 `ModifyByTimeSeg` 同款）。
     */
    private fun minuteStarts(intervals: List<SleepSegment>): List<Long> {
        val starts = sortedSetOf<Long>()
        for (interval in intervals) {
            // ⚠⚠ **向下取整**（审查修复：D-150）—— 段的头部**不许被截掉**
            // ⚠ **旧口径（向上取整）**：区间的头部（`startMs` → 第一个整分钟）**整段丢失**
            //   ⇒ 每段最多丢 **59 秒**（真机的一晚上 = 十几段 ⇒ **累计可丢十几分钟**）
            //   ⇒ ⇒ 而且它还会**制造人为空洞**：两段相接时（[0,100s) + [100s,200s)）
            //   ⇒ 第二段的头（[100s,120s)）没人认领 ⇒ 落库出现 **20 秒的空洞**
            //   ⇒ ⇒ 界面把它读成「中途醒来」⇒ **假的**。
            // ⚠ 改向下取整 ⇒ 网格里**始终有**「包含区间起点的那一分钟」
            //   ⇒ ⇒ 分段时按区间**逐段切开**（见 `SleepStageResolver.buildMinuteSegments`）
            //   ⇒ ⇒ 区间被**完整覆盖**（既不丢头部、也不出空洞）。
            var minute = floorToMinute(interval.startMs)
            while (minute < interval.endMs) {
                starts.add(minute)
                minute += MINUTE_MS
            }
        }
        return starts.toList()
    }

    /** **厂商区间 → 通用区间段**（**只搬时间** ⇒ 阶段恒 `null`）。 */
    private fun SleepStateSegment.toIntervalSegment(): SleepSegment = SleepSegment(
        startMs = startEpochSeconds * 1000L,
        endMs = endEpochSeconds * 1000L,
        stage = null,
    )

    // ------------------------------------------------------------------ ACC 体动位

    /**
     * **把 ACC 记录展开成 4 秒体动格**。
     *
     * ## 【实证】的展开口径（SLEEP-STAGE.md §1.2 / §1.3）
     *
     * - 一条记录覆盖 **64 秒** = **16 个 4 秒窗口**；
     * - `bit15` = 最早（+0 秒）、`bit0` = 最晚（+60 秒）（MSB 在前）；
     * - 记录的时间戳 = **窗口起点**（⚠ 是否为末点【未知】，最多 64 秒偏移 ⇒ 对分钟级无影响）。
     *
     * ## ⚠⚠ **位掩码 = 「把位的选取做成参数」**
     *
     * - [SleepStageCalibration.activityBitMask] 里**没有**的位 ⇒ **该格不观测**
     *   ⇒ ⇒ 不进「有观测格数」的分母（**不是**当成「没体动」）；
     * - ⚠ 默认全选（【实证】16 个位都是 4 秒体动格）。
     *
     * ## ⚠ **这里只存「原始位」**，极性在汇总时才换算
     *
     * ⇒ ⇒ 这样才能同时输出「1 的个数」（**极性无关**）与「按极性换算后的体动格数」。
     */
    private fun expandAccSlots(records: List<SleepAccRecord>): Map<Long, Int> {
        val slots = HashMap<Long, Int>()
        val mask = calibration.activityBitMask
        for (record in records) {
            for (k in 0 until ACC_SLOTS_PER_RECORD) {
                val bitIndex = when (calibration.activityBitOrder) {
                    ActivityBitOrder.MSB_FIRST -> 15 - k
                    ActivityBitOrder.LSB_FIRST -> k
                }
                if ((mask and (1 shl bitIndex)) == 0) continue
                val bit = (record.unknownStatusBits ushr bitIndex) and 1
                val slotStart = record.timeEpochSeconds + ACC_SLOT_SECONDS * k
                // ⚠ **先到先得**（重复的时间戳以文件里靠前的那条为准 ⇒ 确定性）
                slots.putIfAbsent(slotStart, bit)
            }
        }
        return slots
    }

    // ------------------------------------------------------------------ PPG 分析

    /**
     * **把峰列表按分钟分桶**（内部用）。
     *
     * ⚠ **RR 只在「同一个分钟内」相邻的峰之间算** ⇒ ⇒
     * ⇒ 跨分钟的 RR（前一分钟最后一拍 + 后一分钟第一拍）**被丢掉**
     * ⇒ ⇒ 这是分钟级 HRV 的**常规做法**（每分钟独立成段）
     * ⇒ ⇒ ⚠ 代价：分钟边界的拍不参与 ⇒ ⇒ 每分钟少 1 个 RR（可接受）。
     */
    private fun bucketPeaks(peaks: List<PpgPeak>): Map<Long, List<PpgPeak>> {
        val buckets = HashMap<Long, MutableList<PpgPeak>>()
        for (peak in peaks.sortedBy { it.timeMs }) {
            buckets.getOrPut(floorToMinute(peak.timeMs)) { ArrayList() }.add(peak)
        }
        return buckets
    }

    /** **向下取整到整分钟**（毫秒）。 */
    private fun floorToMinute(timeMs: Long): Long =
        Math.floorDiv(timeMs, MINUTE_MS) * MINUTE_MS

    // ------------------------------------------------------------------ 组装特征

    /** **组装某一分钟的特征**。 */
    private fun buildFeature(
        minuteStart: Long,
        accSlots: Map<Long, Int>,
        peaksByMinute: Map<Long, List<PpgPeak>>,
        hasPpg: Boolean,
    ): SleepMinuteFeature {
        val minuteSecond = minuteStart / 1000L

        // 体动（ACC 位图）
        var observed = 0
        var ones = 0
        var second = minuteSecond
        while (second < minuteSecond + 60) {
            val bit = accSlots[second]
            if (bit != null) {
                observed++
                if (bit == 1) ones++
            }
            second++
        }
        val active = when (calibration.activityBitPolarity) {
            ActivityBitPolarity.BIT_SET_IS_ACTIVE -> ones
            ActivityBitPolarity.BIT_CLEAR_IS_ACTIVE -> observed - ones
        }

        // PPG 侧（⚠ 峰列表 ⇒ RR ⇒ HRV）
        val peaks = peaksByMinute[minuteStart].orEmpty()
        val hrv = PpgPeakMetrics.hrvOf(peaks, calibration.ppgDetection)
        val rr = PpgPeakMetrics.rrIntervals(peaks)

        val activityRatio = when (calibration.activitySource) {
            ActivitySource.ACC_STATUS_BITS ->
                if (observed == 0) null else active.toDouble() / observed
            // ⚠⚠ PPG_ARTIFACT 本轮**不实现**（没有连续波形）⇒ ⇒ **不可用**（不是 0）
            ActivitySource.PPG_ARTIFACT -> null
        }
        val activitySlots = when (calibration.activitySource) {
            ActivitySource.ACC_STATUS_BITS -> if (observed == 0) null else active
            ActivitySource.PPG_ARTIFACT -> null
        }
        val activityObserved = when (calibration.activitySource) {
            ActivitySource.ACC_STATUS_BITS -> if (observed == 0) null else observed
            ActivitySource.PPG_ARTIFACT -> null
        }

        return SleepMinuteFeature(
            startMs = minuteStart,
            activitySlots = activitySlots,
            activityObservedSlots = activityObserved,
            activityOnesCount = if (observed == 0) null else ones,
            activityRatio = activityRatio,
            heartRateBpm = hrv.heartRateBpm,
            rmssdMs = hrv.rmssdMs,
            sdnnMs = hrv.sdnnMs,
            ppgAmplitudeMean = hrv.amplitudeMean,
            ppgPeakCount = if (hasPpg) peaks.size else null,
            ppgRrMeanMs = if (rr.isEmpty()) null else rr.average(),
        )
    }

    companion object {
        /** **一条 ACC 记录覆盖的 4 秒格数**（【实证】16）。 */
        const val ACC_SLOTS_PER_RECORD: Int = 16

        /** **一个体动格的时长（秒）**（【实证】4）。 */
        const val ACC_SLOT_SECONDS: Long = 4

        /** **一分钟的毫秒数**。 */
        const val MINUTE_MS: Long = 60_000L

        /** **一分钟里的 4 秒格数**（= 60 / 4）。 */
        const val ACC_SLOTS_PER_MINUTE: Int = 15
    }
}
