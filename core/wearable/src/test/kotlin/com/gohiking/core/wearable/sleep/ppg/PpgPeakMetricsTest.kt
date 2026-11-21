package com.gohiking.core.wearable.sleep.ppg

import com.gohiking.core.wearable.sleep.PpgDetectionParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **峰列表 ⇒ HRV** 的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **RMSSD = √(mean(差²))**（分母 = 差的个数） | 分母写错 ⇒ 红 |
 * | 2 | **SDNN = 样本标准差**（分母 `n − 1`） | 用总体标准差 ⇒ 红 |
 * | 3 | **HR = 60000 / 平均 RR** | 公式写错 ⇒ 红 |
 * | 4 | **峰不足 ⇒ 不可用**（**不是 0**） | 默认 0 ⇒ 红 |
 * | 5 | **RR 越界 ⇒ 整分钟不可用** | 剔掉坏 RR 继续算 ⇒ 红 |
 * | 6 | **心率不合理 ⇒ 不可用** | 去掉检查 ⇒ 红 |
 */
class PpgPeakMetricsTest {

    /** **默认参数**。 */
    private val params = PpgDetectionParams()

    /** **在 `baseMs` 之后按给定偏移造峰**。 */
    private fun peaksAt(baseMs: Long, vararg offsetsMs: Long): List<PpgPeak> =
        offsetsMs.map { PpgPeak(timeMs = baseMs + it, amplitude = 100) }

    // ------------------------------------------------------------------ ① 已知 RR 序列

    @Test
    fun `RMSSD按相邻RR差的均方根算且数值可断言`() {
        // ⚠ RR = [1000, 1010, 990, 1030] ⇒ 差 = [10, −20, 40]
        //    ⇒ Σd² = 100 + 400 + 1600 = 2100 ⇒ /3 = 700 ⇒ √700 ≈ 26.4575
        val peaks = peaksAt(0L, 0L, 1000L, 2010L, 3000L, 4030L)

        val hrv = PpgPeakMetrics.hrvOf(peaks, params)

        assertNotNull(hrv.rmssdMs)
        assertEquals(Math.sqrt(700.0), requireNotNull(hrv.rmssdMs), 1e-9)
    }

    @Test
    fun `SDNN按样本标准差算且数值可断言`() {
        // ⚠ RR = [1000, 1010, 990, 1030] ⇒ 均值 1007.5
        //    ⇒ 偏差² = 56.25 + 6.25 + 306.25 + 506.25 = 875 ⇒ /3 = 291.6667 ⇒ √ ≈ 17.0783
        val peaks = peaksAt(0L, 0L, 1000L, 2010L, 3000L, 4030L)

        val hrv = PpgPeakMetrics.hrvOf(peaks, params)

        assertNotNull(hrv.sdnnMs)
        assertEquals(Math.sqrt(875.0 / 3.0), requireNotNull(hrv.sdnnMs), 1e-9)
    }

    @Test
    fun `心率按平均RR的倒数算`() {
        // ⚠ RR = [1000, 1010, 990, 1030] ⇒ 均值 1007.5 ⇒ HR = 60000/1007.5
        val peaks = peaksAt(0L, 0L, 1000L, 2010L, 3000L, 4030L)

        val hrv = PpgPeakMetrics.hrvOf(peaks, params)

        assertNotNull(hrv.heartRateBpm)
        assertEquals(60_000.0 / 1007.5, requireNotNull(hrv.heartRateBpm), 1e-9)
    }

    @Test
    fun `峰间期就是相邻峰的时刻之差`() {
        val peaks = peaksAt(0L, 0L, 800L, 1600L)

        val rr = PpgPeakMetrics.rrIntervals(peaks)

        assertEquals(listOf(800.0, 800.0), rr)
    }

    // ------------------------------------------------------------------ ② 不可用

    @Test
    fun `没有峰时全部不可用而不是零`() {
        val hrv = PpgPeakMetrics.hrvOf(emptyList(), params)

        assertNull(hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
        assertNull(hrv.sdnnMs)
        assertNull(hrv.amplitudeMean)
    }

    @Test
    fun `只有一个峰时算不出心率但幅度还是真实观测`() {
        val hrv = PpgPeakMetrics.hrvOf(peaksAt(0L, 0L), params)

        assertNull("一个峰算不出心率", hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
        assertNull(hrv.sdnnMs)
        assertNotNull(hrv.amplitudeMean)
    }

    @Test
    fun `RR越界时整分钟不可用而不是剔掉坏RR继续算`() {
        // ⚠ RR = [100, 5000] ⇒ 一个太短、一个太长 ⇒ ⇒ **整分钟不可用**
        val peaks = peaksAt(0L, 0L, 100L, 5100L)

        val hrv = PpgPeakMetrics.hrvOf(peaks, params)

        assertNull("RR 越界时不应给出心率", hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
        assertNull(hrv.sdnnMs)
    }

    @Test
    fun `心率不合理时判为不可用`() {
        // ⚠ RR = 200 ms ⇒ HR = 300 bpm（**> 220** ⇒ 越界）
        //    ⚠ 默认 RR 下界 300 会**先**拦下来 ⇒ 这里**放宽 RR 区间** ⇒ 让**心率检查**来拦
        val peaks = peaksAt(0L, 0L, 200L, 400L, 600L)

        val hrv = PpgPeakMetrics.hrvOf(peaks, params.copy(minRrIntervalMs = 50.0))

        assertNull(hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
    }

    @Test
    fun `RR合理区间可配置放宽之后原来越界的能用`() {
        // ⚠ RR = 100 ms ⇒ 默认区间（300..2000）判为不可用
        val peaks = peaksAt(0L, 0L, 100L, 200L, 300L)
        val strict = PpgPeakMetrics.hrvOf(peaks, params)
        assertNull(strict.heartRateBpm)

        // ⚠ 放宽 RR 区间（**同时**放宽心率区间，否则心率检查会先拦下来）
        //    ⚠ RR = 100 ms ⇒ HR = 600 bpm ⇒ ⇒ 心率上界必须放到 700 以上
        val relaxed = PpgPeakMetrics.hrvOf(
            peaks,
            params.copy(
                minRrIntervalMs = 50.0,
                minHeartRateBpm = 10.0,
                maxHeartRateBpm = 700.0,
            ),
        )
        assertNotNull(relaxed.heartRateBpm)
    }

    // ------------------------------------------------------------------ ③ 中位数

    @Test
    fun `中位数奇数取正中偶数取中间两个的平均`() {
        assertEquals(2.0, requireNotNull(PpgPeakMetrics.median(listOf(1.0, 2.0, 3.0))), 1e-9)
        assertEquals(2.5, requireNotNull(PpgPeakMetrics.median(listOf(1.0, 2.0, 3.0, 4.0))), 1e-9)
        assertNull(PpgPeakMetrics.median(emptyList()))
    }

    @Test
    fun `峰列表不需要预先排序也能算对`() {
        val shuffled = listOf(
            PpgPeak(timeMs = 3000L, amplitude = 100),
            PpgPeak(timeMs = 0L, amplitude = 100),
            PpgPeak(timeMs = 2000L, amplitude = 100),
            PpgPeak(timeMs = 1000L, amplitude = 100),
        )

        val hrv = PpgPeakMetrics.hrvOf(shuffled, params)

        assertNotNull(hrv.heartRateBpm)
        // ⚠ RR 全是 1000 ⇒ HR = 60
        assertEquals(60.0, requireNotNull(hrv.heartRateBpm), 1e-9)
        assertTrue(hrv.rmssdMs == 0.0)
    }
}
