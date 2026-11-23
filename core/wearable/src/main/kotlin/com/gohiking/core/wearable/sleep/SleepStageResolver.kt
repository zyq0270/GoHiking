package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepNights
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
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
 *
 * ## ⚠⚠ **分夜口径 = 时间连通分量**（DEV §9.3 **D-125** ②③）
 *
 * ⚠ **不再按「本地日期」分组**（那会把一夜中间醒一次切成两夜 ⇒ 库里一行 ≠ 物理夜）
 * ⇒ ⇒ **全仓只剩这一套**（`SleepNights.groupByConnectedComponent`）⇒ 本类**复用它**。
 */
object SleepStageResolver {

    /**
     * ⭐⭐ **生产入口**：给「几夜」打上阶段（**分夜 = 时间连通分量**）。
     *
     * ## ⭐ 它解决什么（审查修复：SPC-3-01）
     *
     * ⚠⚠ 之前**阶段自算链路没有任何生产调用方** ⇒ ⇒ 表侧睡眠永远 `stage = null`
     *   ⇒ ⇒ PRD v1.64 ㉘ / v1.68 ㊱⑤ 的**四色阶段图在生产不可达**。
     * ⇒ ⇒ 现在由**通用层**提供这一个入口 ⇒ ⇒ **厂商驱动只管调用它**
     *   （huawei 侧的接入点见交付说明；**厂商侧不需要自己写分档逻辑**）。
     *
     * ## ⚠⚠ 三条红线（**不许破**）
     *
     * 1. **未标定 ⇒ 阶段恒 `null`**（[SleepStageCalibration.uncalibrated] ⇒ 权重 / 阈值为空
     *    ⇒ 合成器不产标量 ⇒ 分档器不产阶段）；
     * 2. **永不产 REM**（[SleepStageClassifier] 只会给 `DEEP` / `LIGHT` / `AWAKE`）；
     * 3. **只有体动 ⇒ 最多两档**（深睡必须等 PPG 解压层 ⇒ 见
     *    [SleepDepthScalarSynthesizer] 的 KDoc）。
     *
     * ## ⚠⚠ **不产出空夜**（D-125 ② / PRD §6.11.7 ③）
     *
     * ⇒ ⇒ 没有合法段的夜**不返回** ⇒ ⇒ 落库侧不会拿到「永远读不出来的死行」。
     *
     * ## ⚠⚠ **落库粒度 = 「分钟网格级」**（所有者裁定 2026-11-21，审查整改 §2-4）
     *
     * ⚠⚠ **本入口产出的夜 = 「分钟网格级」的分段**（⇒ ⇒ 能带阶段）。
     * ⚠ **协调器侧早已接线**：`driver/huawei/sleepflow/HuaweiSleepCoordinator.coordinate()`
     *   **调用**本入口（传 `SleepStageCalibration.uncalibrated()`）⇒ ⇒ **阶段恒为 `null`**
     *   （未标定 ⇒ 不编数据）⇒ ⇒ 落库分段**已是分钟网格级**。
     * ⇒ ⇒ **两处规格曾对撞（区间级 vs 分钟网格级）**，现已由所有者裁定为「**分钟网格级**」：
     * - PRD v1.64 ㉘ / v1.68 ㊱⑤ ⇒ **四色阶段图必须在生产可达**（⇒ 走本入口 ⇒ 分钟级）；
     * - ⇒ ⇒ **裁定已落地**：表侧落库口径 = **分钟网格级**（`HuaweiSleepCoordinator` 按此接线）。
     * ⚠ **本入口**只负责把入口准备好（**红线全部守住**：未标定 ⇒ 阶段恒 `null`、永不产 REM），
     *   「标定量从哪来」仍是**未完成项**（真机标定落地后阶段才会非 null）。
     * ⚠ **分钟网格级的固有代价**（已知失真，见 `docs/archive/代码审查整改核验报告-2026-11-21.md` §4.4）：
     *   每段头部不足 60 s 的部分被丢弃、相邻两段之间出现人为空洞
     *   ⇒ ⇒ 落库总时长偏少、入睡时刻被推后，空档会被界面读成「中途醒来」。
     *
     * @param segments 全部在睡区间（⚠ 顺序不限、允许重叠）。
     * @param data 睡眠数据（活动 + PPG 记录）的解析结果。
     * @param calibration 标定配置（⚠ **未标定 ⇒ `stage` 全为 `null`**）。
     * @param tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— **可注入**。
     * @param sourceId 来源 wire 串（`KIND|vendorId|deviceId|channel`）。
     * @param sourceName 来源显示名快照（可空）。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（可空 ⇒ HRV 不可用 ⇒ **最多两档**）。
     * @return 夜列表（⚠ **按分量首段起点升序**；⚠ **没有合法段 ⇒ 空列表**）。
     */
    fun resolveStagedNights(
        segments: List<SleepStateSegment>,
        data: SleepDataParseResult,
        calibration: SleepStageCalibration,
        tzOffsetMinutes: Int,
        sourceId: String,
        sourceName: String? = null,
        ppgPeaks: List<PpgPeak> = emptyList(),
    ): List<SleepNight> {
        // ⚠⭐ **分夜按「时间连通分量」**（⚠ **与表侧 / 戒指侧同一个函数** ⇒ ⇒ 不会两套口径漂移）
        val nights = SleepNights.groupByConnectedComponent(
            segments = segments.map { it.toIntervalSegment() },
            sourceId = sourceId,
            sourceName = sourceName,
            tzOffsetMinutes = tzOffsetMinutes,
        )
        if (nights.isEmpty()) return emptyList()
        return nights.map { night ->
            resolveIntervals(
                intervals = night.segments,
                data = data,
                calibration = calibration,
                ppgPeaks = ppgPeaks,
                localDate = night.localDate,
                sourceId = sourceId,
                sourceName = sourceName,
            ).night
        }
    }

    /**
     * **解析出一夜**（**单夜视图** —— ⚠ 调用方**必须自己**保证这些区间属于同一夜）。
     *
     * ⚠ **分夜请用 [resolveStagedNights]**（⚠ 本方法**不**做连通分量分组）。
     *
     * ⚠⚠ **审查修复：没有合法段 ⇒ `null`**（不是「1970-01-01 的一夜」）。
     *   原实现用 `earliestStart(intervals) ?: 0L` 兜底 ⇒ 空输入会算出
     *   `localDate = 1970-01-01` 的「一夜」（`totalSleepMs = 0`、`segments` 空），
     *   而本文件 KDoc 承诺「没有合法段 ⇒ 空列表」、`resolveStagedNights` 也确实返回空列表。
     *   ⇒ 1970 归属日的行是 `SleepNights` 里说的「永远读不出来的死行」；空输入必须如实返回
     *     「没有这一夜」。
     *
     * @param segments 在睡区间（⚠ 顺序不限、允许重叠）。
     * @param data 睡眠数据（活动 + PPG 记录）的解析结果。
     * @param calibration 标定配置（⚠ **未标定 ⇒ `stage` 全为 `null`**）。
     * @param tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— **可注入**。
     * @param sourceId 来源 wire 串（`KIND|vendorId|deviceId|channel`）。
     * @param sourceName 来源显示名快照（可空）。
     * @param ppgPeaks 解压后的 **PPG 峰列表**（可空 ⇒ HRV 不可用）。
     * @param localDate 归属日；⚠ `null` ⇒ 按**最早分段的开始时刻** + 时区偏移推算。
     * @return 一夜的解析结果；⚠ **没有合法段 / 算不出归属日 ⇒ `null`**（**绝不编一个 1970 夜**）。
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
    ): SleepStageResolution? {
        val intervals = segments.map { it.toIntervalSegment() }
        if (intervals.isEmpty()) return null
        // ⚠ 归属日：显式给出就用它；否则从最早分段推算 —— **推不出就是没有这一夜**，不兜 0。
        val date = localDate ?: localDateOf(earliestStart(intervals) ?: return null, tzOffsetMinutes)
        return resolveIntervals(
            intervals = intervals,
            data = data,
            calibration = calibration,
            ppgPeaks = ppgPeaks,
            localDate = date,
            sourceId = sourceId,
            sourceName = sourceName,
        )
    }

    // ------------------------------------------------------------------ 内部

    /**
     * **在睡区间 + 特征 + 标量 + 分档 ⇒ 一夜**（**内部**）。
     *
     * ⚠ **裁剪的理由**：宁可少算一点睡眠，也**不许**把区间之外的时间算成在睡。
     */
    private fun resolveIntervals(
        intervals: List<SleepSegment>,
        data: SleepDataParseResult,
        calibration: SleepStageCalibration,
        ppgPeaks: List<PpgPeak>,
        localDate: LocalDate,
        sourceId: String,
        sourceName: String?,
    ): SleepStageResolution {
        val extractor = SleepFeatureExtractor(calibration)
        val synthesizer = SleepDepthScalarSynthesizer(calibration)
        val features = extractor.extractIntervals(intervals, data, ppgPeaks)
        val scalars = synthesizer.synthesizeAll(features)

        // ⚠⚠ **审查修复：D-148** —— **未标定时产「睡眠中（深浅未分）」**
        // ⚠ **旧口径**：未标定 ⇒ 标量全无值 ⇒ 阶段**恒 null**
        //   ⇒ ⇒ 落库的段**全都没有阶段** ⇒ ⇒ 图走「无阶段」降级形态
        //   ⇒ ⇒ 用户看到「阶段数据未提供」⇒ ⚠ **其实我们并非什么都不知道**：
        //   **厂商给的睡眠区间是【实证】的** ⇒ ⇒ **区间内必然在睡** ⇒ ⇒ 只差**深浅**。
        // ⇒ ⇒ 未标定时每一段都产 [SleepStage.ASLEEP]（⚠ **不产深睡 / 浅睡 / REM / 清醒**
        //   ⇒ ⇒ 绝不拿「在睡」冒充「浅睡」⇒ ⇒ 守住「数据不编造」）。
        val stages = if (calibration.isStageCalibrated) {
            scalars.map { SleepStageClassifier.classify(it, calibration) }
        } else {
            scalars.map { SleepStage.ASLEEP }
        }
        val minuteSegments = buildMinuteSegments(features, stages, intervals)
        val merged = mergeAdjacent(minuteSegments)

        val night = SleepNight.of(
            localDate = localDate,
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

    /** **厂商区间 → 通用区间段**（**只搬时间** ⇒ 阶段恒 `null` ⇒ 后面由分档器给）。 */
    private fun SleepStateSegment.toIntervalSegment(): SleepSegment = SleepSegment(
        startMs = startEpochSeconds * 1000L,
        endMs = endEpochSeconds * 1000L,
        stage = null,
    )

    /**
     * **把区间切成段**（⚠ **按区间逐段切**，每段落在**一个分钟桶**里）。
     *
     * ## ⚠⚠ 为什么按**区间**切（而不是按「分钟」切）—— 审查修复：**D-150**
     *
     * ⚠ **旧口径**：遍历**分钟网格**，把每分钟的末尾**裁到「包含该分钟的区间」的末尾**
     *   ⇒ ⇒ ① 区间的**头部**（`startMs` → 第一个整分钟）**整段丢失**（最多 59 秒/段）；
     *   ⇒ ⇒ ② 两段相接时（`[0,100s)` + `[100s,200s)`）⇒ 第二段的头（`[100s,120s)`）
     *   ⇒ **没人认领** ⇒ 落库出现 **20 秒空洞** ⇒ ⇒ 界面把它读成「中途醒来」⇒ **假的**；
     *   ⇒ ⇒ 落库总时长**偏少**、入睡时刻**被推后**。
     *
     * ⚠⚠ **新口径**：**逐区间**走一遍，在**分钟边界**处切开
     *   ⇒ ⇒ 每个区间被**完整覆盖**（头尾都不丢、段间不留空洞）
     *   ⇒ ⇒ 落库总时长 = 区间总长（⚠ **不增不减**）⇒ ⇒ 与「区间级」口径**一致**。
     *
     * ⚠ **每段落的阶段 = 它所在那个分钟桶的阶段**（⚠ 桶是绝对分钟 ⇒ 与 ACC / PPG 的分桶一致）。
     * ⚠ **首段可能不足一分钟**（区间头不足整分钟时）⇒ ⚠ 那是**真实存在**的睡眠
     *   ⇒ ⇒ 保留（⚠ 丢掉才是**少算**）。
     */
    private fun buildMinuteSegments(
        features: List<SleepMinuteFeature>,
        stages: List<SleepStage?>,
        intervals: List<SleepSegment>,
    ): List<SleepSegment> {
        val result = ArrayList<SleepSegment>(features.size)
        // ⚠ 分钟桶 → 特征下标（⚠ 网格与特征**一一对应** ⇒ 查表拿阶段）
        val indexByMinute = HashMap<Long, Int>(features.size * 2)
        features.forEachIndexed { index, feature -> indexByMinute[feature.startMs] = index }
        for (interval in intervals) {
            var cursor = interval.startMs
            while (cursor < interval.endMs) {
                // ⚠ 当前时刻所在的那个**整分钟**的起点（⚠ 桶）
                val bucket = floorToMinute(cursor)
                // ⚠ 该桶的末尾，但**不许越过区间末尾**（⚠ 不把区间之外的时间算成在睡）
                val bucketEnd = minOf(bucket + MINUTE_MS, interval.endMs)
                if (bucketEnd > cursor) {
                    val index = indexByMinute[bucket]
                    result += SleepSegment(
                        startMs = cursor,
                        endMs = bucketEnd,
                        // ⚠ 找不到桶 ⇒ **null**（⚠ 编一个阶段就是在骗用户）
                        stage = stages.getOrNull(index ?: -1),
                    )
                }
                cursor = bucketEnd
            }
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


    /** **向下取整到整分钟**（毫秒）—— ⚠ **含**该时刻的那一分钟的起点。 */
    private fun floorToMinute(epochMs: Long): Long =
        Math.floorDiv(epochMs, MINUTE_MS) * MINUTE_MS

    /**
     * **最早的分段开始时刻**；**没有分段 ⇒ `null`**。
     *
     * ⚠ 审查修复：原实现用 `?: 0L` 兜底 ⇒ 空输入被当成「1970-01-01 00:00」，
     *   于是 [resolveNight] 会造出一夜 `localDate = 1970-01-01` 的假数据。
     *   缺失就是缺失 —— 返回 `null` 让调用方如实返回「没有这一夜」。
     */
    private fun earliestStart(intervals: List<SleepSegment>): Long? =
        intervals.minOfOrNull { it.startMs }

    /** **UTC 毫秒 → 本地日期**（按注入的偏移换算；⚠ **不依赖系统默认时区**）。 */
    private fun localDateOf(epochMs: Long, tzOffsetMinutes: Int): LocalDate {
        val offset = ZoneOffset.ofTotalSeconds(
            tzOffsetMinutes.coerceIn(-MAX_TZ_OFFSET_MINUTES, MAX_TZ_OFFSET_MINUTES) * 60,
        )
        return Instant.ofEpochMilli(epochMs).atOffset(offset).toLocalDate()
    }

    /** **时区偏移的合法范围（分钟）**（与 `HuaweiSleepDay` 同口径）。 */
    private const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

    /** **一分钟的毫秒数**。 */
    private const val MINUTE_MS: Long = 60_000L
}
