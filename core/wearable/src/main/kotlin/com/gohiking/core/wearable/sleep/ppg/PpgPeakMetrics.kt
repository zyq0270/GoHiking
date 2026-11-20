package com.gohiking.core.wearable.sleep.ppg

import com.gohiking.core.wearable.sleep.PpgDetectionParams
import kotlin.math.sqrt

/**
 * **峰列表 ⇒ HRV 指标**（纯函数 ⇒ 可 JVM 单测）。
 *
 * ## ⭐ 为什么现在是「峰间期」而不是「采样点」
 *
 * - 【实证】华为表的 PPG 载荷是**逐峰列表**（取证报告 `SLEEP-PPG.md` §3.7）
 *   ⇒ ⇒ **没有固定采样率** ⇒ ⇒ **RR 间期 = 相邻两峰的时刻之差**；
 * - ⇒ ⇒ **RMSSD（主力）**：定义就是「相邻 NN 间期差的均方根」⇒ ⇒ 逐拍 NN 序列直接可算；
 * - ⇒ ⇒ **SDNN（次要）**：⚠ 教科书定义在 **1 Hz 插值**后的 NN 序列上
 *   ⇒ ⇒ 我们没有插值 ⇒ ⇒ **有系统偏差**（【推断】）⇒ ⇒ 只作次要参考。
 *
 * ## ⚠⚠ 「不可用」的三种情形（一律 `null`，**绝不用 0 冒充**）
 *
 * 1. **峰不足**：`< 2` 个峰 ⇒ 算不出 RR ⇒ 连心率都算不出；
 * 2. **RR 越界**：某个 RR 落在 [PpgDetectionParams.minRrIntervalMs] ~ [maxRrIntervalMs] 之外
 *    ⇒ ⇒ **该分钟整体判为不可用**（⚠ 见下面的取舍）；
 * 3. **心率不合理**：超出 [PpgDetectionParams.minHeartRateBpm] ~ [maxHeartRateBpm]
 *    ⇒ ⇒ **该分钟整体判为不可用**。
 *
 * ## ⚠⚠ 取舍：RR 越界 ⇒ **整分钟不可用**（而不是「把坏 RR 剔掉继续算」）
 *
 * - 「剔掉坏 RR 继续算」= **静默丢弃** ⇒ ⇒ 算出来的 RMSSD 会**偏小**（看起来更「深睡」）
 *   ⇒ ⇒ 那就是在**编数据**；
 * - ⇒ ⇒ **宁可整分钟给 `null`**，让下游知道「这一分钟不可信」。
 * - ⚠ **代价**：漏拍一次就废掉一分钟 ⇒ ⇒ 真机上可能「丢很多分钟」
 *   ⇒ ⇒ **[PpgDetectionParams.minRrIntervalMs] / [maxRrIntervalMs] 是可配置的**
 *   ⇒ ⇒ 真机标定时可以放宽（⚠ 但放宽 = 放水 ⇒ 要有依据）。
 */
object PpgPeakMetrics {

    /**
     * **相邻峰的 RR 间期**（毫秒）。
     *
     * ⚠ **输入必须按时间升序**（本函数内部会自己排一次 ⇒ 安全）。
     *
     * @param peaks 峰列表。
     * @return RR 序列（长度 = `peaks.size − 1`）。
     */
    fun rrIntervals(peaks: List<PpgPeak>): List<Double> {
        if (peaks.size < 2) return emptyList()
        val sorted = peaks.sortedBy { it.timeMs }
        val result = ArrayList<Double>(sorted.size - 1)
        for (index in 1 until sorted.size) {
            result.add((sorted[index].timeMs - sorted[index - 1].timeMs).toDouble())
        }
        return result
    }

    /**
     * **由峰列表算出一分钟的 HRV 指标**。
     *
     * @param peaks 该分钟内的峰（⚠ **不必**预先排序）。
     * @param params 峰检测 / HRV 参数（RR 合理区间、心率合理区间…）。
     * @return HRV 指标（⚠ **每一项都可能不可用**）。
     */
    fun hrvOf(peaks: List<PpgPeak>, params: PpgDetectionParams): PpgHrv {
        if (peaks.isEmpty()) return PpgHrv(null, null, null, null)
        val sorted = peaks.sortedBy { it.timeMs }
        val amplitudeMean = sorted.map { it.amplitude }.average()
        // ⚠ 一个峰 ⇒ 算不出 RR ⇒ 心率都算不出（但幅度还是**真实观测**）
        if (sorted.size < 2) return PpgHrv(null, null, null, amplitudeMean)

        val rr = rrIntervals(sorted)
        // ⚠ RR 越界 ⇒ 整分钟不可信 ⇒ **全部 null**（红线三）
        if (rr.any { it < params.minRrIntervalMs || it > params.maxRrIntervalMs }) {
            return PpgHrv(null, null, null, null)
        }
        val meanRr = rr.average()
        if (meanRr <= 0.0) return PpgHrv(null, null, null, null)
        val heartRate = 60_000.0 / meanRr
        if (heartRate < params.minHeartRateBpm || heartRate > params.maxHeartRateBpm) {
            // ⚠⚠ 心率不合理 ⇒ 这一分钟整体不可信 ⇒ ⇒ 全部 null（红线三）
            return PpgHrv(null, null, null, null)
        }
        // ⚠ 只有一个 RR ⇒ 算不出 RMSSD / SDNN（方差至少要两个样本）
        if (rr.size < 2) return PpgHrv(heartRate, null, null, amplitudeMean)

        // ⚠ RMSSD = √( mean( (RR[i+1] − RR[i])² ) )（教科书口径：分母 = 差的个数）
        var squareSum = 0.0
        for (index in 0 until rr.size - 1) {
            val diff = rr[index + 1] - rr[index]
            squareSum += diff * diff
        }
        val rmssd = sqrt(squareSum / (rr.size - 1))
        val sdnn = sampleStandardDeviation(rr)
        return PpgHrv(heartRate, rmssd, sdnn, amplitudeMean)
    }

    /**
     * **中位数**（诊断器要「全夜 RR 分布」的 median ⇒ ⇒ 放在这里共用）。
     *
     * ⚠ 偶数个 ⇒ 取**中间两个的平均**。
     *
     * @param values 数值序列（⚠ 空 ⇒ 返回 `null`）。
     */
    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle]
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }

    /** **样本标准差**（分母 `n − 1`；`n < 2` ⇒ 0）。 */
    private fun sampleStandardDeviation(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val mean = values.average()
        var sum = 0.0
        for (value in values) {
            val diff = value - mean
            sum += diff * diff
        }
        return sqrt(sum / (values.size - 1))
    }
}
