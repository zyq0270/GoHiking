package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.driver.huawei.sleep.SleepDataParseResult
import com.gohiking.core.wearable.driver.huawei.sleep.SleepStateSegment
import com.gohiking.core.wearable.sleep.ppg.PpgPeak
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * **一夜的解析结果** —— 特征 + 标量 + 阶段。
 *
 * @property night 一夜睡眠（**归属日按「开始时刻」**；⚠ **未标定 ⇒ 所有段的 `stage` 都是 `null`**）。
 * @property features 逐分钟特征（**按分钟起点升序**）。
 * @property scalars 逐分钟标量（⚠ **未标定 ⇒ 全部 `value = null`**）。
 * @property calibrationState 本次用的标定状态。
 */
data class SleepStageResolution(
    /** 一夜睡眠。 */
    val night: SleepNight,

    /** 逐分钟特征。 */
    val features: List<SleepMinuteFeature>,

    /** 逐分钟标量。 */
    val scalars: List<SleepDepthScalar>,

    /** 标定状态。 */
    val calibrationState: SleepCalibrationState,
) {
    /** **这一夜的分段**（= [night] 的分段）。 */
    val segments: List<SleepSegment> get() = night.segments
}

/**
 * **睡眠阶段的组装层** —— 在睡区间 + 特征 + 标量 + 分档 ⇒ **一夜**。
 *
 * ## ⭐ 归属口径：**跨本地午夜的分段按「开始时刻」归属到那一天**
 *
 * ⚠ 这是**既有口径**（见 `driver/huawei/sleep/HuaweiSleepDay.kt`）⇒ ⇒ **沿用，不改**。
 * ⚠ **时区偏移可注入**（[resolveNight] 的 `tzOffsetMinutes`）⇒ ⇒
 * ⇒ **不依赖系统默认时区** ⇒ ⇒ 单测才稳 ⇒ ⇒ **换偏移 ⇒ 归属随之变化**。
 *
 * ## ⚠⚠ 未标定 ⇒ **`stage` 全为 `null`**
 *
 * ⇒ ⇒ 界面拿到的 `SleepNight.stageCoverage` = `NONE` ⇒ ⇒ 走「无阶段」降级形态
 * ⇒ ⇒ **绝不许**把「没有阶段」伪装成「浅睡」。
 *
 * ## ⚠ 分钟网格 ⇒ 时长按**整分钟**量化
 *
 * - 【实证】官方阶段数组就是**逐分钟**的（SLEEP-STAGE.md §2.5）；
 * - ⇒ ⇒ 我们也按分钟切段 ⇒ ⇒ **段的边界落在整分钟上**；
 * - ⇒ ⇒ **不会**把区间之外的时间算成睡眠（末分钟会被**裁到区间末尾**）。
 */
object SleepStageResolver {

    /**
     * **解析出一夜**。
     *
     * @param segments 在睡区间（⚠ 顺序不限、允许重叠）。
     * @param data `sleep_data.bin` 的解析结果。
     * @param calibration 标定配置（⚠ **未标定 ⇒ `stage` 全为 `null`**）。
     * @param tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— **可注入**。
     * @param sourceId 来源 wire 串（`KIND|vendorId|deviceId|channel`）。
     * @param sourceName 来源显示名快照（可空）。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（可空 ⇒ HRV 不可用）。
     * @param localDate 归属日；⚠ `null` ⇒ 按**最早分段的开始时刻** + 时区偏移推算。
     * @return 一夜的解析结果（⚠ **不抛异常**）。
     */
    fun resolveNight(
        segments: List<SleepStateSegment>,
        data: SleepDataParseResult,
        calibration: SleepStageCalibration,
        tzOffsetMinutes: Int,
        sourceId: String,
        sourceName: String? = null,
        ppgPeaks: List<PpgPeak> = emptyList(),
        localDate: LocalDate? = null,
    ): SleepStageResolution {
        val extractor = SleepFeatureExtractor(calibration)
        val synthesizer = SleepDepthScalarSynthesizer(calibration)
        val features = extractor.extract(segments, data, ppgPeaks)
        val scalars = synthesizer.synthesizeAll(features)

        val stages = scalars.map { SleepStageClassifier.classify(it, calibration) }
        val minuteSegments = buildMinuteSegments(features, stages, segments)
        val merged = mergeAdjacent(minuteSegments)

        val date = localDate ?: localDateOf(earliestStart(segments), tzOffsetMinutes)
        val night = SleepNight.of(
            localDate = date,
            segments = merged,
            sourceId = sourceId,
            sourceName = sourceName,
        )
        return SleepStageResolution(
            night = night,
            features = features,
            scalars = scalars,
            calibrationState = calibration.state,
        )
    }

    /**
     * **按本地日期解析出「几夜」**（**按开始时刻归属**）。
     *
     * ⚠ 用来做「按天出图」：跨本地午夜的那一段**整个算在它开始的那一天**。
     *
     * @param segments 全部在睡区间。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（可空 ⇒ HRV 不可用）。
     * @return 每一夜一个解析结果（**按本地日期升序**）。
     */
    fun resolveByLocalDate(
        segments: List<SleepStateSegment>,
        data: SleepDataParseResult,
        calibration: SleepStageCalibration,
        tzOffsetMinutes: Int,
        sourceId: String,
        sourceName: String? = null,
        ppgPeaks: List<PpgPeak> = emptyList(),
    ): List<SleepStageResolution> {
        if (segments.isEmpty()) return emptyList()
        val grouped = segments.groupBy { localDateOf(it.startEpochSeconds, tzOffsetMinutes) }
        return grouped.keys.sorted().map { date ->
            resolveNight(
                segments = grouped[date].orEmpty(),
                data = data,
                calibration = calibration,
                tzOffsetMinutes = tzOffsetMinutes,
                sourceId = sourceId,
                sourceName = sourceName,
                ppgPeaks = ppgPeaks,
                localDate = date,
            )
        }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * **把分钟切成段**（每段 = 一个分钟；末分钟**裁到区间末尾**）。
     *
     * ⚠ **裁剪的理由**：宁可少算一点睡眠，也**不许**把区间之外的时间算成在睡。
     */
    private fun buildMinuteSegments(
        features: List<SleepMinuteFeature>,
        stages: List<SleepStage?>,
        intervals: List<SleepStateSegment>,
    ): List<SleepSegment> {
        val result = ArrayList<SleepSegment>(features.size)
        for (index in features.indices) {
            val start = features[index].startMs
            val end = minOf(start + MINUTE_MS, intervalEndAt(intervals, start))
            if (end <= start) continue
            result += SleepSegment(
                startMs = start,
                endMs = end,
                stage = stages.getOrNull(index),
            )
        }
        return result
    }

    /** **合并相邻且同阶段的段**（⚠ 相邻 = 首尾相接）。 */
    private fun mergeAdjacent(segments: List<SleepSegment>): List<SleepSegment> {
        if (segments.isEmpty()) return emptyList()
        val merged = ArrayList<SleepSegment>(segments.size)
        for (segment in segments.sortedBy { it.startMs }) {
            val last = merged.lastOrNull()
            if (last != null && last.endMs == segment.startMs && last.stage == segment.stage) {
                merged[merged.size - 1] = last.copy(endMs = segment.endMs)
            } else {
                merged.add(segment)
            }
        }
        return merged
    }

    /**
     * **包含该分钟的区间里，最晚的那个结束时刻**（用于裁剪分钟末尾）。
     *
     * ⚠ 找不到 ⇒ 该分钟的结束 = `start + 60s`（理论上限，不会越界）。
     */
    private fun intervalEndAt(intervals: List<SleepStateSegment>, minuteStartMs: Long): Long {
        val second = minuteStartMs / 1000L
        var latest = -1L
        for (interval in intervals) {
            if (interval.startEpochSeconds <= second && second < interval.endEpochSeconds) {
                if (interval.endEpochSeconds > latest) latest = interval.endEpochSeconds
            }
        }
        if (latest < 0) return minuteStartMs + MINUTE_MS
        return latest * 1000L
    }

    /** **最早的分段开始时刻**（没有分段 ⇒ `0`）。 */
    private fun earliestStart(segments: List<SleepStateSegment>): Long =
        segments.minOfOrNull { it.startEpochSeconds } ?: 0L

    /** **UTC 秒 → 本地日期**（按注入的偏移换算；⚠ **不依赖系统默认时区**）。 */
    private fun localDateOf(epochSeconds: Long, tzOffsetMinutes: Int): LocalDate {
        val offset = ZoneOffset.ofTotalSeconds(
            tzOffsetMinutes.coerceIn(-MAX_TZ_OFFSET_MINUTES, MAX_TZ_OFFSET_MINUTES) * 60,
        )
        return Instant.ofEpochSecond(epochSeconds).atOffset(offset).toLocalDate()
    }

    /** **时区偏移的合法范围（分钟）**（与 `HuaweiSleepDay` 同口径）。 */
    private const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

    /** **一分钟的毫秒数**。 */
    private const val MINUTE_MS: Long = 60_000L
}
