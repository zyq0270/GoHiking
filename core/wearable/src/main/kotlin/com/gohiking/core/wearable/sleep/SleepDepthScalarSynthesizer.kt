package com.gohiking.core.wearable.sleep

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * **逐分钟睡眠深度标量的合成器** —— 特征向量 ⇒ **单调标量**（0..100）。
 *
 * ## ⭐ 三条硬约束（SLEEP-STAGE.md §3.5）—— 本类**逐条保证**
 *
 * | # | 硬约束 | 本类的保证方式 |
 * |---|---|---|
 * | 1 | **清醒分钟必须得 0** | [awake] 造出 `0`；**区间外的分钟只走这条路**（不参与打分） |
 * | 2 | **区间内的分钟至少得 1** | 打分后 `coerceIn(1, 100)` ⇒ ⇒ **`0` 只可能表示「醒」** |
 * | 3 | **分数必须单调**（体动↑ ⇒ 分数↓；越「睡着」⇒ 分数↑） | 公式里每个特征项的**符号固定**、**权重非负** ⇒ ⇒ 逐特征单调 |
 *
 * ## ⚠⚠ 权重**默认未标定** ⇒ ⇒ **不产出标量**（红线一）
 *
 * - [SleepStageCalibration.uncalibrated] 的 `weights` = `null` ⇒
 *   ⇒ 本类产出的每一个标量都是 **`value = null` + [SleepScalarUnavailableReason.NOT_CALIBRATED]**；
 * - ⇒ ⇒ **没有任何「看起来合理」的默认阈值**。
 *
 * ## ⭐ 公式
 *
 * ```
 * 深度因子(RMSSD) = 1 − min(1, RMSSD / rmssdReferenceMs)
 * 深度因子(HR)    = 1 − min(1, HR    / heartRateReferenceBpm)
 *
 * score = baseScore
 *       − activityWeight × activityRatio
 *       + rmssdWeight    × 深度因子(RMSSD)
 *       + heartRateWeight× 深度因子(HR)
 * score = clamp(1, 100, round(score))
 * ```
 *
 * ## ⚠ 缺特征怎么办（**不用 0 冒充**）
 *
 * - 某个特征**不可用** ⇒ **该项不参与**（不是「当成 0 参与」）
 *   ⇒ ⚠ 例：`activityRatio = null` ⇒ **不减分**（不是「减 0 分」——这两件事恰好一样，
 *   但 `rmssdMs = null` ⇒ **不加深度分**（= 0 贡献））；
 * - [SleepDepthWeights.strictFeatures] = `true` ⇒ 缺任一特征 ⇒ **整个标量不可用**。
 *
 * ## ⚠⚠ 红线：**只有体动 ⇒ 最多两档 ⇒ 绝不产深睡**（PRD v1.66 ㉞ ①）
 *
 * - ⚠ **没有 PPG 贡献**（RMSSD 与心率都不可用）⇒ ⇒ 分不出「浅 vs 深」
 *   ⇒ ⇒ 此时把标量**压在深睡阈值之下**（⇒ 分档器最多给到 `LIGHT`）；
 * - ⇒ ⇒ **深睡的唯一出路 = 把 PPG 解压算法挖出来**（不是「调高 `baseScore` 调出个深睡」）。
 */
class SleepDepthScalarSynthesizer(private val calibration: SleepStageCalibration) {

    /**
     * **合成一个分钟的标量**。
     *
     * @param feature 该分钟的特征。
     * @return 标量（⚠ **未标定 ⇒ `value = null`**）。
     */
    fun synthesize(feature: SleepMinuteFeature): SleepDepthScalar {
        val weights = calibration.weights
        if (!calibration.isScalarCalibrated || weights == null) {
            return SleepDepthScalar(
                startMs = feature.startMs,
                value = null,
                reason = SleepScalarUnavailableReason.NOT_CALIBRATED,
            )
        }
        if (weights.strictFeatures && feature.isEmpty) {
            return SleepDepthScalar(
                startMs = feature.startMs,
                value = null,
                reason = SleepScalarUnavailableReason.MISSING_FEATURES,
            )
        }

        // ⚠⚠ **权重一律夹到 ≥ 0** ⇒ ⇒ **单调性由代码保证**（不依赖配置写对）
        //   ⇒ ⇒ 即使配置里误填了负权重，也不会把「越醒分越高」的违反单调性带进来。
        val activityWeight = weights.activityWeight.coerceAtLeast(0.0)
        val rmssdWeight = weights.rmssdWeight.coerceAtLeast(0.0)
        val heartRateWeight = weights.heartRateWeight.coerceAtLeast(0.0)

        // ⚠ 体动项：体动越多 ⇒ 分越低（单调性的第一条腿）
        val activityTerm = feature.activityRatio?.let { ratio ->
            activityWeight * ratio.coerceIn(0.0, 1.0)
        } ?: 0.0

        // ⚠ RMSSD 项：**RMSSD 越低 ⇒ 深度分越高**（深睡 = 副交感主导 ⇒ HRV 下降）
        val rmssdTerm = feature.rmssdMs?.let { rmssd ->
            val reference = weights.rmssdReferenceMs
            if (reference <= 0.0) {
                0.0
            } else {
                rmssdWeight * (1.0 - min(1.0, rmssd / reference))
            }
        } ?: 0.0

        // ⚠ 心率项：**HR 越高 ⇒ 深度分越低**
        val heartRateTerm = feature.heartRateBpm?.let { heartRate ->
            val reference = weights.heartRateReferenceBpm
            if (reference <= 0.0) {
                0.0
            } else {
                heartRateWeight * (1.0 - min(1.0, heartRate / reference))
            }
        } ?: 0.0

        val raw = weights.baseScore - activityTerm + rmssdTerm + heartRateTerm
        var score = raw.roundToInt().coerceIn(MIN_SCORE, MAX_SCORE)

        // ⚠⚠ **红线（PRD v1.66 ㉞ ①）：只有加速度体动位图 ⇒ 最多两档 ⇒ 绝不产深睡**
        //
        // ⚠ **为什么**：没有 PPG ⇒ 没有「自主神经 / 心率」信号 ⇒ **区分不出「浅 vs 深」**
        //   ⇒ 「醒 vs 睡」两档是**上限** ⇒ ⇒ **深睡的唯一出路 = 把 PPG 解压算法挖出来**；
        // ⚠ **为什么必须在合成器里压**：本类**只**看得到特征，看不到「分档器」——
        //   若不在这里压 ⇒ `baseScore` 一高（标定时很容易调高）⇒ **只靠体动就能越过深睡阈值**
        //   ⇒ ⇒ 那就是**编出来的深睡**（PRD 红线：不编数据）。
        if (feature.rmssdMs == null && feature.heartRateBpm == null) {
            val deepThreshold = calibration.thresholds?.deepThreshold
            if (deepThreshold != null) {
                score = score.coerceAtMost(deepThreshold - 1)
                if (score < MIN_SCORE) {
                    // ⚠ 阈值退化（深睡阈值 = 1 ⇒ 压不到 1 以下）⇒ ⇒ **宁可不给标量**，也不产深睡
                    return SleepDepthScalar(
                        startMs = feature.startMs,
                        value = null,
                        reason = SleepScalarUnavailableReason.MISSING_FEATURES,
                    )
                }
            }
        }
        return SleepDepthScalar(startMs = feature.startMs, value = score, reason = null)
    }

    /**
     * **合成一串分钟的标量**（**与入参一一对应、同序**）。
     *
     * @param features 特征列表。
     */
    fun synthesizeAll(features: List<SleepMinuteFeature>): List<SleepDepthScalar> =
        features.map { synthesize(it) }

    companion object {
        /** **标量的下限**（区间内至少 1 —— 硬约束二）。 */
        const val MIN_SCORE: Int = 1

        /** **标量的上限**。 */
        const val MAX_SCORE: Int = 100

        /**
         * **「醒」的标量 = 0**（硬约束一）。
         *
         * ⚠⚠ **区间外的分钟只走这条路** ⇒ ⇒ `0` **只**表示「不在在睡区间」，
         * ⇒ ⇒ 区间内的分钟**永远不会**是 `0`（硬约束二）⇒ ⇒ 两件事**不会混在一起**。
         *
         * @param startMs 分钟起点（epoch 毫秒）。
         */
        fun awake(startMs: Long): SleepDepthScalar =
            SleepDepthScalar(startMs = startMs, value = 0, reason = null)
    }
}
