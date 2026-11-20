package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.driver.huawei.sleep.SleepDataParseResult
import com.gohiking.core.wearable.driver.huawei.sleep.SleepStateParseResult
import com.gohiking.core.wearable.driver.huawei.sleep.SleepStateSegment
import com.gohiking.core.wearable.sleep.ppg.PpgPeak
import com.gohiking.core.wearable.sleep.ppg.PpgPeakMetrics
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/**
 * **诊断表的一行**（= 一分钟）。
 *
 * @property startMs 分钟起点（epoch 毫秒）。
 * @property localTime 本地时刻（`HH:mm`；按注入的时区偏移换算）。
 * @property inSleep 该分钟**是否落在在睡区间内**。
 * @property activitySlots 有体动的 4 秒格数（⚠ **按极性换算过**）；`null` = 不可用。
 * @property activityObservedSlots 有观测的 4 秒格数；`null` = 不可用。
 * @property activityOnesCount `status` 位为 **1** 的格数（**极性无关**）；`null` = 不可用。
 * @property activityOnesInverse `15 − activityOnesCount`（**极性相反的口径**）；`null` = 不可用。
 * @property activityRatio 归一化体动量（0..1）；`null` = 不可用。
 * @property ppgPeakCount 该分钟内的峰数；`null` = 没有 PPG 数据。
 * @property heartRateBpm 心率（bpm）；`null` = 不可用。
 * @property ppgRrMeanMs 平均 RR 间期（毫秒）；`null` = 不可用。
 * @property rmssdMs RMSSD（毫秒）；`null` = 不可用。
 * @property sdnnMs SDNN（毫秒）；`null` = 不可用。
 * @property score 睡眠深度标量；`null` = 不可用（未标定）。
 */
data class SleepDiagnosticsRow(
    /** 分钟起点（epoch 毫秒）。 */
    val startMs: Long,

    /** 本地时刻（`HH:mm`）。 */
    val localTime: String,

    /** 是否在在睡区间内。 */
    val inSleep: Boolean,

    /** 有体动的 4 秒格数（**按极性换算过**）；`null` = 不可用。 */
    val activitySlots: Int?,

    /** 有观测的 4 秒格数；`null` = 不可用。 */
    val activityObservedSlots: Int?,

    /** `status` 位为 1 的格数（**极性无关**）；`null` = 不可用。 */
    val activityOnesCount: Int?,

    /** `15 − activityOnesCount`（**极性相反的口径**）；`null` = 不可用。 */
    val activityOnesInverse: Int?,

    /** 归一化体动量；`null` = 不可用。 */
    val activityRatio: Double?,

    /** 该分钟内的峰数；`null` = 没有 PPG 数据。 */
    val ppgPeakCount: Int?,

    /** 心率（bpm）；`null` = 不可用。 */
    val heartRateBpm: Double?,

    /** 平均 RR 间期（毫秒）；`null` = 不可用。 */
    val ppgRrMeanMs: Double?,

    /** RMSSD（毫秒）；`null` = 不可用。 */
    val rmssdMs: Double?,

    /** SDNN（毫秒）；`null` = 不可用。 */
    val sdnnMs: Double?,

    /** 睡眠深度标量；`null` = 不可用。 */
    val score: Int?,
)

/**
 * **诊断报告** —— **只给特征与标量**，⚠ **绝不自己产阶段**。
 *
 * @property rows 逐分钟的行（**按分钟起点升序**）。
 * @property text 紧凑的文本表（**纯 ASCII** ⇒ 列对齐 ⇒ 可直接贴进终端 / 工单）。
 * @property tzOffsetMinutes 本次换算用的时区偏移（分钟）。
 * @property calibrated 是否已标定（⚠ 未标定 ⇒ `score` 列全是 `-`）。
 * @property minuteCount 分钟总数（= [rows] 的行数）。
 */
data class SleepDiagnosticsReport(
    /** 逐分钟的行。 */
    val rows: List<SleepDiagnosticsRow>,

    /** 紧凑文本表（纯 ASCII）。 */
    val text: String,

    /** 时区偏移（分钟）。 */
    val tzOffsetMinutes: Int,

    /** 是否已标定。 */
    val calibrated: Boolean,

    /** 分钟总数。 */
    val minuteCount: Int,
)

/**
 * **睡眠阶段的标定诊断器** —— ⭐ **明天拿到真机文件就要用**。
 *
 * ## ⭐ 它解决什么问题
 *
 * 取证报告 §3.7 说「权重与阈值**必须**真机标定」⇒ ⇒ 但**标定前得先看得见数据**
 * ⇒ ⇒ 本诊断器把真机的 `sleep_state.bin` + `sleep_data.bin` 变成一张
 * ⇒ ⇒ **「分钟起点 / 体动 / 峰数 / HR / RR / RMSSD / SDNN / 标量」**的紧凑表
 * ⇒ ⇒ **照着表定阈值**（⚠ 不许拍脑袋）。
 *
 * ## ⚠⚠ 它**不产阶段**
 *
 * - ⚠ **不许**自己贴阶段标签（那正是「拍脑袋」）；
 * - ⇒ ⇒ 阈值由**人**看表之后填进 [SleepStageCalibration.thresholds]。
 * - ⇒ ⇒ 报告里**没有**「阶段」列。
 *
 * ## ⚠⚠ ACC 极性：**双份输出**（明天真机对齐二选一 ⇒ 一次到位）
 *
 * - 【未知】ACC `status` 位的**极性**（`1` = 有体动 还是 `1` = 静止）
 *   **没有字节级铁证**（取证报告 §6.2 / §6.4）；
 * - ⇒ ⇒ 表里**同时**给两列：`act1`（`1` 的个数，**极性无关**）与 `act1i`（`15 − act1`）；
 * - ⇒ ⇒ 汇总行 `# actPolarity` 再给一次全夜的两份统计；
 * - ⇒ ⇒ 明天用官方的 `statusInMinuteArr` 做相关性 ⇒ ⇒ **哪一列对得上就用哪一列**。
 *
 * ## ⚠⚠ 未标定时 `score` 列是 `-`
 *
 * - 权重没标定 ⇒ 标量算不出来（红线一）⇒ ⇒ **`score` 列全是 `-`**；
 * - ⇒ ⇒ **但体动 / 峰数 / HR / RR / RMSSD / SDNN 照样有** ⇒ ⇒ **这些才是标定用的**。
 *
 * ## ⚠ 表是**纯 ASCII**的
 *
 * ⇒ ⇒ 中文字符宽度不一致 ⇒ ⇒ 列会歪 ⇒ ⇒ **只留 ASCII**，表头也用英文。
 */
object SleepStageDiagnostics {

    /**
     * **出一份诊断报告**。
     *
     * @param state `sleep_state.bin` 的解析结果。
     * @param data `sleep_data.bin` 的解析结果。
     * @param calibration 标定配置（⚠ **未标定 ⇒ `score` 列全是 `-`**）。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（可空 ⇒ PPG 各列全是 `-`）。
     * @param tzOffsetMinutes 时区偏移（分钟）—— **可注入**（⇒ 单测稳定）。
     * @param ppgWaveforms **遗留**：连续波形（⚠ 华为表解不出连续波形 ⇒ 现在只能是空的；
     *   保留是为了**不破坏既有调用方**⇒ ⇒ 内部会把它转成峰再并进 [ppgPeaks]）。
     * @return 诊断报告（⚠ **不抛异常**）。
     */
    fun buildReport(
        state: SleepStateParseResult,
        data: SleepDataParseResult,
        calibration: SleepStageCalibration,
        ppgPeaks: List<PpgPeak> = emptyList(),
        tzOffsetMinutes: Int = 0,
        ppgWaveforms: List<SleepPpgWaveform> = emptyList(),
    ): SleepDiagnosticsReport {
        val segments = state.segments
        if (segments.isEmpty()) {
            return SleepDiagnosticsReport(
                rows = emptyList(),
                text = "# sleep diagnostics: no sleep interval (segments=0)\n",
                tzOffsetMinutes = tzOffsetMinutes,
                calibrated = calibration.isScalarCalibrated,
                minuteCount = 0,
            )
        }

        // ⚠ 遗留波形 ⇒ 转成峰 ⇒ 与峰列表合并（⚠ 特征层只认「峰」）
        val allPeaks = if (ppgWaveforms.isEmpty()) {
            ppgPeaks
        } else {
            ppgPeaks + legacyPeaksOf(ppgWaveforms, calibration)
        }

        val minutes = spanMinutes(segments)
        val extractor = SleepFeatureExtractor(calibration)
        val synthesizer = SleepDepthScalarSynthesizer(calibration)
        val features = extractor.extractForMinutes(minutes, data, allPeaks)
        val scalars = synthesizer.synthesizeAll(features)

        val offset = zoneOffsetOf(tzOffsetMinutes)
        val rows = features.mapIndexed { index, feature ->
            val inSleep = isInSleep(segments, feature.startMs)
            val scalar = scalars.getOrNull(index)
            SleepDiagnosticsRow(
                startMs = feature.startMs,
                localTime = localTimeOf(feature.startMs, offset),
                inSleep = inSleep,
                activitySlots = feature.activitySlots,
                activityObservedSlots = feature.activityObservedSlots,
                activityOnesCount = feature.activityOnesCount,
                activityOnesInverse = feature.activityOnesCount?.let { ACC_SLOTS_PER_MINUTE - it },
                activityRatio = feature.activityRatio,
                ppgPeakCount = feature.ppgPeakCount,
                heartRateBpm = feature.heartRateBpm,
                ppgRrMeanMs = feature.ppgRrMeanMs,
                rmssdMs = feature.rmssdMs,
                sdnnMs = feature.sdnnMs,
                // ⚠ 区间外的分钟 ⇒ 标量恒为 **0**（「醒」）—— 这是**定义**，不是标定结果
                score = if (inSleep) scalar?.value else 0,
            )
        }

        return SleepDiagnosticsReport(
            rows = rows,
            text = renderText(
                rows = rows,
                state = state,
                data = data,
                calibration = calibration,
                ppgPeaks = allPeaks,
                tzOffsetMinutes = tzOffsetMinutes,
            ),
            tzOffsetMinutes = tzOffsetMinutes,
            calibrated = calibration.isScalarCalibrated,
            minuteCount = rows.size,
        )
    }

    // ------------------------------------------------------------------ 文本渲染

    /**
     * **遗留：连续波形 ⇒ 峰**（⚠ 华为表解不出连续波形 ⇒ 现在只能是空的）。
     *
     * ⚠ 采样率来自波形自己；⚠ 两者都没有 ⇒ ⇒ 这段波形**用不了**（**不是**心率 0）。
     */
    private fun legacyPeaksOf(
        waveforms: List<SleepPpgWaveform>,
        calibration: SleepStageCalibration,
    ): List<PpgPeak> {
        val peaks = ArrayList<PpgPeak>()
        for (waveform in waveforms) {
            val rate = waveform.sampleRateHz ?: calibration.ppgSampleRateHz ?: continue
            if (rate <= 0) continue
            peaks.addAll(
                SleepPpgPeakDetector.detectPeaks(waveform, rate, calibration.ppgDetection),
            )
        }
        return peaks
    }

    /** **渲染紧凑文本表**（纯 ASCII）。 */
    private fun renderText(
        rows: List<SleepDiagnosticsRow>,
        state: SleepStateParseResult,
        data: SleepDataParseResult,
        calibration: SleepStageCalibration,
        ppgPeaks: List<PpgPeak>,
        tzOffsetMinutes: Int,
    ): String {
        val builder = StringBuilder()
        builder.append("# sleep diagnostics (huawei watch, self-computed)\n")
        builder.append(
            "# meta intervals=${state.segments.size} acc=${data.accRecords.size} " +
                "ppgRecords=${data.ppgRecords.size} ppgPeaks=${ppgPeaks.size} " +
                "ppgRate=N/A(peak-list) " +
                "polarity=${calibration.activityBitPolarity} " +
                "polarityVerified=${if (calibration.activityPolarityVerified) "YES" else "NO"} " +
                "weights=${if (calibration.isScalarCalibrated) "YES" else "NO"} " +
                "thresholds=${if (calibration.isStageCalibrated) "YES" else "NO"} " +
                "tz=${formatOffset(tzOffsetMinutes)}\n",
        )
        builder.append("# columns: time inSleep act obs act1 act1i peaks hr rr rmssd sdnn score\n")
        for (row in rows) {
            builder.append(row.localTime)
            builder.append(' ')
            builder.append(if (row.inSleep) "Y" else "N")
            builder.append(' ')
            builder.append(pad(row.activitySlots?.toString() ?: "-", 3))
            builder.append(' ')
            builder.append(pad(row.activityObservedSlots?.toString() ?: "-", 3))
            builder.append(' ')
            builder.append(pad(row.activityOnesCount?.toString() ?: "-", 4))
            builder.append(' ')
            builder.append(pad(row.activityOnesInverse?.toString() ?: "-", 4))
            builder.append(' ')
            builder.append(pad(row.ppgPeakCount?.toString() ?: "-", 4))
            builder.append(' ')
            builder.append(pad(formatOne(row.heartRateBpm), 5))
            builder.append(' ')
            builder.append(pad(formatOne(row.ppgRrMeanMs), 6))
            builder.append(' ')
            builder.append(pad(formatOne(row.rmssdMs), 5))
            builder.append(' ')
            builder.append(pad(formatOne(row.sdnnMs), 5))
            builder.append(' ')
            builder.append(pad(row.score?.toString() ?: "-", 3))
            builder.append('\n')
        }
        builder.append("# summary ").append(summaryOf(rows)).append('\n')
        builder.append("# actHistogram ").append(histogramOf(rows.mapNotNull { it.activitySlots })).append('\n')
        builder.append("# actPolarity ").append(actPolarityOf(rows)).append('\n')
        builder.append("# rrNight ").append(nightRrOf(ppgPeaks)).append('\n')
        return builder.toString()
    }

    /** **一行摘要**（各列的 min / mean / max）。 */
    private fun summaryOf(rows: List<SleepDiagnosticsRow>): String {
        val act = rows.mapNotNull { it.activitySlots }
        val peaks = rows.mapNotNull { it.ppgPeakCount }
        val hr = rows.mapNotNull { it.heartRateBpm }
        val rr = rows.mapNotNull { it.ppgRrMeanMs }
        val rmssd = rows.mapNotNull { it.rmssdMs }
        val sdnn = rows.mapNotNull { it.sdnnMs }
        val score = rows.mapNotNull { it.score }
        return buildString {
            append("act=").append(rangeOfInt(act))
            append(" | peaks=").append(rangeOfInt(peaks))
            append(" | hr=").append(rangeOf(hr))
            append(" | rr=").append(rangeOf(rr))
            append(" | rmssd=").append(rangeOf(rmssd))
            append(" | sdnn=").append(rangeOf(sdnn))
            append(" | score=").append(rangeOfInt(score))
        }
    }

    /**
     * **ACC 极性的双份统计**（一行）。
     *
     * ⚠ `act1` = 每分钟 `status` 位为 1 的格数（**极性无关**）；
     * ⚠ `actInv` = `15 − act1`（**极性相反时的口径**）。
     */
    private fun actPolarityOf(rows: List<SleepDiagnosticsRow>): String {
        val ones = rows.mapNotNull { it.activityOnesCount }
        val inverse = rows.mapNotNull { it.activityOnesInverse }
        return "act1=" + rangeOfInt(ones) + " | actInv(15-act1)=" + rangeOfInt(inverse)
    }

    /**
     * **全夜 RR 分布**（min / median / max / 个数）。
     *
     * ⚠ 用的是**每一个 RR 间期**（不是逐分钟的均值）⇒ ⇒ 才是真正的「分布」。
     */
    private fun nightRrOf(ppgPeaks: List<PpgPeak>): String {
        val rr = PpgPeakMetrics.rrIntervals(ppgPeaks)
        if (rr.isEmpty()) return "min=- median=- max=- n=0"
        val median = PpgPeakMetrics.median(rr) ?: 0.0
        return String.format(
            Locale.ROOT,
            "min=%.2f median=%.2f max=%.2f n=%d",
            rr.min(),
            median,
            rr.max(),
            rr.size,
        )
    }

    /** **min/mean/max 的紧凑写法**（空 ⇒ `-`）。 */
    private fun rangeOf(values: List<Double>): String {
        if (values.isEmpty()) return "-"
        val min = values.min()
        val max = values.max()
        val mean = values.average()
        return String.format(Locale.ROOT, "%.1f..%.1f mean=%.1f", min, max, mean)
    }

    /** **整数序列的 min/mean/max**（空 ⇒ `-`）。 */
    private fun rangeOfInt(values: List<Int>): String {
        if (values.isEmpty()) return "-"
        val min = values.min()
        val max = values.max()
        val mean = values.average()
        return String.format(Locale.ROOT, "%d..%d mean=%.2f", min, max, mean)
    }

    /** **直方图**（`值:个数` 空格分隔）。 */
    private fun histogramOf(values: List<Int>): String {
        if (values.isEmpty()) return "-"
        val counts = values.groupingBy { it }.eachCount().toSortedMap()
        return counts.entries.joinToString(" ") { "${it.key}:${it.value}" }
    }

    /** **一个数 ⇒ 一位小数**（`null` ⇒ `-`）。 */
    private fun formatOne(value: Double?): String =
        if (value == null) "-" else String.format(Locale.ROOT, "%.1f", value)

    /** **左对齐补空格**（保证列宽）。 */
    private fun pad(text: String, width: Int): String =
        if (text.length >= width) text else text + " ".repeat(width - text.length)

    // ------------------------------------------------------------------ 时间工具

    /** **整个夜的分钟网格**（从最早的区间起点到最晚的区间结束）。 */
    private fun spanMinutes(segments: List<SleepStateSegment>): List<Long> {
        val start = Math.floorDiv(
            segments.minOf { it.startEpochSeconds } * 1000L,
            MINUTE_MS,
        ) * MINUTE_MS
        val end = segments.maxOf { it.endEpochSeconds } * 1000L
        val minutes = ArrayList<Long>()
        var minute = start
        while (minute < end) {
            minutes.add(minute)
            minute += MINUTE_MS
        }
        return minutes
    }

    /** **该分钟是否落在在睡区间内**（【实证】口径：`区间起 ≤ 分钟起点 < 区间止`）。 */
    private fun isInSleep(segments: List<SleepStateSegment>, startMs: Long): Boolean {
        val second = startMs / 1000L
        return segments.any { it.startEpochSeconds <= second && second < it.endEpochSeconds }
    }

    /** **epoch 毫秒 → 本地 `HH:mm`**。 */
    private fun localTimeOf(timeMs: Long, offset: ZoneOffset): String {
        val local = Instant.ofEpochMilli(timeMs).atOffset(offset).toLocalTime()
        return String.format(Locale.ROOT, "%02d:%02d", local.hour, local.minute)
    }

    /** **偏移夹到合法范围**（不抛异常）。 */
    private fun zoneOffsetOf(tzOffsetMinutes: Int): ZoneOffset =
        ZoneOffset.ofTotalSeconds(
            tzOffsetMinutes.coerceIn(-MAX_TZ_OFFSET_MINUTES, MAX_TZ_OFFSET_MINUTES) * 60,
        )

    /** **偏移的写法**（`+480` / `-300` / `+0`）。 */
    private fun formatOffset(tzOffsetMinutes: Int): String {
        val sign = if (tzOffsetMinutes < 0) "-" else "+"
        return "$sign${Math.abs(tzOffsetMinutes)}"
    }

    /** **时区偏移的合法范围（分钟）**。 */
    private const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

    /** **一分钟的毫秒数**。 */
    private const val MINUTE_MS: Long = 60_000L

    /** **一分钟里的 4 秒格数**（= 60 / 4）。 */
    private const val ACC_SLOTS_PER_MINUTE: Int = 15
}
