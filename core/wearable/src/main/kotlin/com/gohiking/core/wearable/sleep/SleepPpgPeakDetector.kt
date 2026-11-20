package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.sleep.ppg.PpgHrv
import com.gohiking.core.wearable.sleep.ppg.PpgPeak
import com.gohiking.core.wearable.sleep.ppg.PpgPeakMetrics
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * **PPG 峰检测**（波形 ⇒ 峰）—— **遗留路径**。
 *
 * ## ⚠⚠ 为什么标成「遗留」
 *
 * - 【实证】华为表的 PPG 载荷是**逐峰列表**（取证报告 `SLEEP-PPG.md` §3.7）
 *   ⇒ ⇒ **解不出连续波形** ⇒ ⇒ 现在**没有数据源**会喂进本类
 *   ⇒ ⇒ 特征链改走 `com.gohiking.core.wearable.sleep.ppg.PpgPeak`（峰列表）；
 * - ⇒ ⇒ **保留**是因为这套信号处理（去基线 → 平滑 → 局部极大 → 不应期去重）
 *   本身是对的，**将来若固件给出连续波形**（例如新格式）可以直接复用。
 *
 * ## ⭐ 做法（四步，全部写死在这里，便于逐条钉死）
 *
 * 1. **去基线**：减掉窗口均值（去掉佩戴位置 / 环境造成的直流偏置）；
 * 2. **平滑**：滑动平均（窗长 = 采样率 ÷ [PpgDetectionParams.smoothingDivisor]）
 *    ⇒ 压掉传感器毛刺（否则毛刺会被当成峰）；
 * 3. **峰提取**：局部极大（`x[i] > x[i-1] && x[i] >= x[i+1]`）**且**超过阈值
 *    （阈值 = `min + 比例 × (max − min)`）⇒ ⇒ 再用**不应期**（= 最短可能心搏间隔）
 *    去重（同一搏动上的双峰只留一个，**留更高的那个**）；
 * 4. **峰间期**：相邻峰的时间差 = **RR 间期** ⇒ ⇒ 由 RR 算 HR / RMSSD / SDNN。
 *
 * ## ⚠⚠ 为什么「心率过快 / 过慢 ⇒ 不可用」是**必须**的
 *
 * - 检测时的**不应期**按 [PpgDetectionParams.detectionMaxHeartRateBpm] 算（比合理性上界**宽**）
 *   ⇒ ⇒ **真的过快**的信号**能被解出来**（不会被混叠成「一半心率」）；
 * - 解出来之后由 [PpgDetectionParams.minHeartRateBpm] / [maxHeartRateBpm] 做**合理性检查**
 *   ⇒ ⇒ 超界 ⇒ **判为不可用**（`null`）⇒ ⇒ **绝不**报一个「看起来正常」的错心率。
 */
object SleepPpgPeakDetector {

    /**
     * 在一段波形里**检出脉搏峰**。
     *
     * @param waveform 波形（⚠ 其 [SleepPpgWaveform.sampleRateHz] 为 `null` 时用 [sampleRateHz]）。
     * @param sampleRateHz **实际**采样率（Hz）；⚠ ≤ 0 ⇒ 直接返回空（不可用）。
     * @param params 峰检测参数。
     * @return 峰列表（**按时间升序**）；⚠ **检不出就是空列表**（不是「心率 0」）。
     */
    fun detectPeaks(
        waveform: SleepPpgWaveform,
        sampleRateHz: Int,
        params: PpgDetectionParams,
    ): List<PpgPeak> {
        val samples = waveform.samples
        val n = samples.size
        if (n < 3 || sampleRateHz <= 0) return emptyList()

        val analysis = analyze(waveform, sampleRateHz, params)
        val smoothed = analysis.smoothed

        // ③ 动态范围（平线 ⇒ 没有脉搏 ⇒ 不可用）
        var minValue = smoothed[0]
        var maxValue = smoothed[0]
        for (i in 1 until n) {
            if (smoothed[i] < minValue) minValue = smoothed[i]
            if (smoothed[i] > maxValue) maxValue = smoothed[i]
        }
        val dynamicRange = maxValue - minValue
        if (dynamicRange < params.minDynamicRange) return emptyList()

        // ④ 阈值 + 局部极大
        val threshold = minValue + params.peakThresholdFactor * dynamicRange
        val candidates = ArrayList<Int>(n / 2)
        for (i in 1 until n - 1) {
            if (smoothed[i] > smoothed[i - 1] &&
                smoothed[i] >= smoothed[i + 1] &&
                smoothed[i] >= threshold
            ) {
                candidates.add(i)
            }
        }
        if (candidates.isEmpty()) return emptyList()

        // ⑤ 不应期去重（同一搏动上的双峰 ⇒ 留更高的那个）
        val minDistance = max(
            1,
            ceil(sampleRateHz * 60.0 / max(1.0, params.detectionMaxHeartRateBpm)).toInt(),
        )
        val kept = ArrayList<Int>(candidates.size)
        for (candidate in candidates) {
            val last = kept.lastOrNull()
            if (last == null || candidate - last >= minDistance) {
                kept.add(candidate)
            } else if (smoothed[candidate] > smoothed[last]) {
                kept[kept.size - 1] = candidate
            }
        }

        // ⑥ 换算成时间
        val periodMs = 1000.0 / sampleRateHz
        val baseMs = waveform.startEpochSeconds * 1000L
        return kept.map { index ->
            PpgPeak(
                timeMs = baseMs + Math.round(index * periodMs),
                amplitude = samples[index],
            )
        }
    }

    /**
     * **波形分析**（去基线 + 平滑 + 残差）。
     *
     * @property smoothed 平滑后的信号（**已去基线**）。
     * @property residual 残差（`原始 − 基线 − 平滑`）—— **运动伪迹**的来源。
     */
    data class PpgWaveAnalysis(
        /** 平滑后的信号（已去基线）。 */
        val smoothed: DoubleArray,

        /** 残差（原始 − 基线 − 平滑）。 */
        val residual: DoubleArray,
    )

    /**
     * **去基线 + 平滑 + 残差**（峰检测与运动伪迹共用同一次分析）。
     *
     * @param waveform 波形。
     * @param sampleRateHz 采样率（Hz）；⚠ ≤ 0 ⇒ 返回空数组（不可用）。
     * @param params 峰检测参数（平滑窗由它决定）。
     */
    fun analyze(
        waveform: SleepPpgWaveform,
        sampleRateHz: Int,
        params: PpgDetectionParams,
    ): PpgWaveAnalysis {
        val samples = waveform.samples
        val n = samples.size
        if (n == 0 || sampleRateHz <= 0) {
            return PpgWaveAnalysis(DoubleArray(0), DoubleArray(0))
        }
        val baseline = samples.average()
        val centered = DoubleArray(n) { samples[it] - baseline }
        val window = max(1, sampleRateHz / max(1, params.smoothingDivisor))
        val smoothed = movingAverage(centered, window)
        val residual = DoubleArray(n) { centered[it] - smoothed[it] }
        return PpgWaveAnalysis(smoothed, residual)
    }

    /**
     * **由峰算出这一分钟的 HRV 指标**（**遗留路径**：带「覆盖率」这一关）。
     *
     * ⚠ **覆盖率**是波形路径特有的概念（峰列表路径没有覆盖率 ⇒ 见 [PpgPeakMetrics.hrvOf]）。
     *
     * @param peaks 该分钟内的峰（**按时间升序**）。
     * @param coverage 该分钟的 PPG 覆盖率（0..1）。
     * @param params 峰检测参数。
     */
    fun hrvOf(
        peaks: List<PpgPeak>,
        coverage: Double,
        params: PpgDetectionParams,
    ): PpgHrv {
        if (coverage < params.minMinuteCoverage) return PpgHrv(null, null, null, null)
        return PpgPeakMetrics.hrvOf(peaks, params)
    }

    /** **滑动平均**（尾部窗口；窗口开头按实际样本数求平均）。 */
    private fun movingAverage(input: DoubleArray, window: Int): DoubleArray {
        val n = input.size
        val out = DoubleArray(n)
        var sum = 0.0
        for (i in 0 until n) {
            sum += input[i]
            if (i >= window) sum -= input[i - window]
            val count = min(i + 1, window)
            out[i] = sum / count
        }
        return out
    }
}
