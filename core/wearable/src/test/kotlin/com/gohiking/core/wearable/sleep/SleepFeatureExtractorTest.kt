package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.sleep.ppg.PpgPeak
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **逐分钟特征提取器**的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **只在在睡区间内的分钟产特征** | 区间外也产 ⇒ 红 |
 * | 2 | **分钟对齐整分钟** | 不对齐 ⇒ 红 |
 * | 3 | **有运动的分钟体动量高于静止的分钟** | 极性写反 ⇒ 红 |
 * | 4 | **体动位的选取可配置**（位掩码） | 掩码写死 ⇒ 红 |
 * | 5 | **体动位的极性可配置** | 极性写死 ⇒ 红 |
 * | 6 | **没有 ACC 数据 ⇒ 体动不可用**（**不是 0**） | 默认 0 ⇒ 红 |
 * | 7 | **「1 的个数」与极性无关**（明天对齐用） | 跟着极性翻 ⇒ 红 |
 * | 8 | **峰列表 ⇒ RR ⇒ HR**（**不需要采样率**） | 还要采样率 ⇒ 红 |
 * | 9 | **RMSSD / SDNN 数值可断言** | 公式写错 ⇒ 红 |
 * | 10 | **峰不足 ⇒ 特征为 `null`**（**不是 0**） | 默认 0 ⇒ 红 |
 * | 11 | **峰间隔超界 ⇒ 该分钟不可用** | 剔掉坏 RR 继续算 ⇒ 红 |
 * | 12 | **峰按分钟分桶** | 分桶错 ⇒ 红 |
 */
class SleepFeatureExtractorTest {

    // ------------------------------------------------------------------ 夹具

    /** 2026-11-19T15:10:00Z（**整分钟**）。 */
    private val baseSecond: Long = 1_795_101_000L

    /** 这一分钟的起点（epoch 毫秒）。 */
    private val baseMs: Long = baseSecond * 1000L

    /** 一条在睡区间。 */
    private fun segment(start: Long, end: Long) = SleepStateSegment(
        startEpochSeconds = start,
        endEpochSeconds = end,
        unknownFieldA = 0,
        unknownFieldB = 0,
    )

    /** 一条 ACC 记录（`status` 的 16 位 = 16 个 4 秒格，**MSB 在前**）。 */
    private fun accRecord(time: Long, status: Int) = SleepAccRecord(
        timeEpochSeconds = time,
        unknownStatusBits = status,
        payloadLength = 6,
    )

    /** 一个 `sleep_data.bin` 的解析结果。 */
    private fun dataOf(vararg records: SleepAccRecord) = SleepDataParseResult(
        accRecords = records.toList(),
        ppgRecords = emptyList(),
        unknownTypeCount = 0,
        failureOffset = null,
        failureReason = null,
        consumedBytes = 0,
    )

    /** **默认（未标定）配置**。 */
    private fun uncalibrated() = SleepStageCalibration.uncalibrated()

    /**
     * **合成峰列表**（每 `intervalMs` 一个峰，从 `startMs` 开始）。
     *
     * ⚠ 峰时刻是 **10 ms 量化的**（【实证】PPG 的量化）⇒ ⇒ 用整 10 ms 的间隔。
     */
    private fun syntheticPeaks(
        startMs: Long = baseMs,
        count: Int = 60,
        intervalMs: Long = 1000L,
        amplitude: Int = 100,
    ): List<PpgPeak> = (0 until count).map { index ->
        PpgPeak(
            timeMs = startMs + index * intervalMs,
            amplitude = amplitude,
        )
    }

    // ------------------------------------------------------------------ ① 分钟网格

    @Test
    fun `只在在睡区间内的分钟产特征`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(
            segment(baseSecond, baseSecond + 180),
            segment(baseSecond + 600, baseSecond + 660),
        )

        val features = extractor.extract(segments, dataOf())

        // ⚠ 3 分钟 + 1 分钟 = **4**（⚠ 区间之间那 9 分钟**不产**特征）
        assertEquals(4, features.size)
        assertEquals(baseMs, features[0].startMs)
        assertEquals(baseMs + 120_000L, features[2].startMs)
        assertEquals(baseMs + 600_000L, features[3].startMs)
    }

    /**
     * ⚠⚠ **分钟起点对齐整分钟，且**区间头部**不许被截掉**（审查修复：**D-150**）。
     *
     * ⚠ **旧口径**（向上取整）：区间 `[30s, 90s)` ⇒ 网格里只有 `60s` 那一分钟
     *   ⇒ ⇒ 区间的头（`[30s, 60s)`）**整段丢失** ⇒ 落库少算 30 秒
     *   ⇒ ⇒ 而且两段相接时会造成**人为空洞**（界面读成「中途醒来」）。
     *
     * ⚠ **新口径**（向下取整）：网格里是 `0s` 与 `60s` **两**分钟
     *   ⇒ ⇒ 区间被**完整覆盖**（分段时按区间逐段切开 ⇒ 头尾都不丢）。
     */
    @Test
    fun `分钟起点对齐整分钟且区间头部不被截掉`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        // ⚠ 区间不是整分钟开始 ⇒ 首分钟**向下**取整 ⇒ 区间头部的那一分钟**也在网格里**
        val segments = listOf(segment(baseSecond + 30, baseSecond + 90))

        val features = extractor.extract(segments, dataOf())

        assertEquals(2, features.size)
        assertEquals(baseSecond * 1000L, features[0].startMs)
        assertEquals((baseSecond + 60) * 1000L, features[1].startMs)
    }

    @Test
    fun `没有区间时不产任何特征`() {
        val extractor = SleepFeatureExtractor(uncalibrated())

        assertTrue(extractor.extract(emptyList(), dataOf()).isEmpty())
    }

    // ------------------------------------------------------------------ ② 体动

    @Test
    fun `有运动的分钟体动量高于静止的分钟`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        // ⚠ 第一条记录 16 格全「动」，第二条全「静」
        val segments = listOf(segment(baseSecond, baseSecond + 120))
        val data = dataOf(
            accRecord(baseSecond, 0xFFFF),
            accRecord(baseSecond + 64, 0x0000),
        )

        val features = extractor.extract(segments, data)

        assertEquals(2, features.size)
        // ⚠ 第一分钟：15 个格全动
        assertEquals(15, features[0].activitySlots)
        assertEquals(15, features[0].activityObservedSlots)
        assertEquals(1.0, requireNotNull(features[0].activityRatio), 1e-9)
        // ⚠ 第二分钟：15 格里有 1 格来自第一条记录（= 动），其余来自第二条（= 静）
        assertEquals(1, features[1].activitySlots)
        assertEquals(15, features[1].activityObservedSlots)
        assertEquals(1.0 / 15.0, requireNotNull(features[1].activityRatio), 1e-9)
        // ⚠ **动的那分钟明显更高**
        assertTrue(requireNotNull(features[0].activityRatio) > requireNotNull(features[1].activityRatio))
    }

    @Test
    fun `体动位的选取可配置`() {
        val segments = listOf(segment(baseSecond, baseSecond + 60))
        val data = dataOf(accRecord(baseSecond, 0xFFFF))

        val full = SleepFeatureExtractor(uncalibrated()).extract(segments, data).single()
        // ⚠ 只选 bit15（第一个 4 秒格）⇒ 其余格**不观测**
        val masked = SleepFeatureExtractor(uncalibrated().copy(activityBitMask = 0x8000))
            .extract(segments, data).single()

        assertEquals(15, full.activityObservedSlots)
        assertEquals(15, full.activitySlots)
        assertEquals(1, masked.activityObservedSlots)
        assertEquals(1, masked.activitySlots)
        assertEquals(1.0, requireNotNull(masked.activityRatio), 1e-9)
    }

    @Test
    fun `体动位的极性可配置`() {
        val data = dataOf(accRecord(baseSecond, 0xFFFF))
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val setIsActive = SleepFeatureExtractor(uncalibrated())
            .extract(segments, data).single()
        val clearIsActive = SleepFeatureExtractor(
            uncalibrated().copy(activityBitPolarity = ActivityBitPolarity.BIT_CLEAR_IS_ACTIVE),
        ).extract(segments, data).single()

        assertEquals(1.0, requireNotNull(setIsActive.activityRatio), 1e-9)
        // ⚠ 极性反过来 ⇒ 「全 1」变成「全静」
        assertEquals(0.0, requireNotNull(clearIsActive.activityRatio), 1e-9)
    }

    @Test
    fun `没有加速度数据时体动不可用而不是零`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val feature = extractor.extract(segments, dataOf()).single()

        // ⚠⚠ **红线三**：不许用 0 冒充「没有体动」
        assertNull(feature.activitySlots)
        assertNull(feature.activityRatio)
        assertTrue(!feature.hasActivity)
    }

    @Test
    fun `一的个数与极性无关可用来明天对齐`() {
        val data = dataOf(accRecord(baseSecond, 0x00FF))
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val setIsActive = SleepFeatureExtractor(uncalibrated())
            .extract(segments, data).single()
        val clearIsActive = SleepFeatureExtractor(
            uncalibrated().copy(activityBitPolarity = ActivityBitPolarity.BIT_CLEAR_IS_ACTIVE),
        ).extract(segments, data).single()

        // ⚠⚠ **原始计数必须一模一样**（极性只影响「有几格算体动」）
        //    ⚠ `0x00FF` = bit0..bit7 为 1；本分钟观测到的是 bit15..bit1 ⇒ ⇒ **7 个 1**
        assertEquals(7, setIsActive.activityOnesCount)
        assertEquals(7, clearIsActive.activityOnesCount)
        // ⚠ 极性换算后的「体动格数」则相反（15 格里 7 个是 1 ⇒ 8 个是 0）
        assertEquals(7, setIsActive.activitySlots)
        assertEquals(8, clearIsActive.activitySlots)
    }

    // ------------------------------------------------------------------ ③ PPG / HRV

    @Test
    fun `有峰时心率可用且不需要任何采样率配置`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val feature = extractor.extract(segments, dataOf(), syntheticPeaks()).single()

        assertTrue(feature.hasHeartRate)
        assertNotNull(feature.heartRateBpm)
        // ⚠ 60 秒 / 1 秒 = 60 拍
        assertEquals(60.0, requireNotNull(feature.heartRateBpm), 1e-6)
        // ⚠⚠ **不需要采样率**（【实证】峰时刻自带 10 ms 量化）
        assertNull(uncalibrated().ppgSampleRateHz)
    }

    @Test
    fun `RMSSD与SDNN按峰间期算且数值可断言`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))
        // ⚠ RR = [1000, 1010, 990, 1030] ⇒ 差 = [10, −20, 40] ⇒ RMSSD = √700
        val peaks = listOf(0L, 1000L, 2010L, 3000L, 4030L).map {
            PpgPeak(timeMs = baseMs + it, amplitude = 100)
        }

        val feature = extractor.extract(segments, dataOf(), peaks).single()

        assertEquals(Math.sqrt(700.0), requireNotNull(feature.rmssdMs), 1e-9)
        assertEquals(Math.sqrt(875.0 / 3.0), requireNotNull(feature.sdnnMs), 1e-9)
        assertEquals(60_000.0 / 1007.5, requireNotNull(feature.heartRateBpm), 1e-9)
    }

    @Test
    fun `没有峰时HRV不可用而不是零`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val feature = extractor.extract(segments, dataOf()).single()

        assertNull(feature.heartRateBpm)
        assertNull(feature.rmssdMs)
        assertNull(feature.sdnnMs)
        assertNull(feature.ppgPeakCount)
    }

    @Test
    fun `峰不足时特征为null而不是零`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val feature = extractor.extract(segments, dataOf(), syntheticPeaks(count = 1)).single()

        // ⚠⚠ 一个峰 ⇒ 算不出 RR ⇒ 心率/HRV 全都**不可用**（**不是 0**）
        assertNull(feature.heartRateBpm)
        assertNull(feature.rmssdMs)
        assertNull(feature.sdnnMs)
        assertEquals(1, feature.ppgPeakCount)
    }

    @Test
    fun `峰间隔超界时该分钟判为不可用`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))
        // ⚠ RR = 100 ms（**< 300** ⇒ 越界）⇒ ⇒ 整分钟不可用
        val peaks = syntheticPeaks(count = 10, intervalMs = 100L)

        val feature = extractor.extract(segments, dataOf(), peaks).single()

        assertNull("RR 越界时不应给出心率", feature.heartRateBpm)
        assertNull(feature.rmssdMs)
        assertNull(feature.sdnnMs)
        // ⚠ 但**峰数**与**RR 均值**是**直接观测**，仍然给出来（供标定看）
        assertEquals(10, feature.ppgPeakCount)
        assertEquals(100.0, requireNotNull(feature.ppgRrMeanMs), 1e-9)
    }

    @Test
    fun `峰按分钟分桶每分钟各算各的`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 120))
        // ⚠ 第一分钟 30 个峰（1 秒一个）、第二分钟 10 个峰（**3 秒一个** ⇒ 心率 20 ⇒ 越界）
        val peaks = syntheticPeaks(count = 30) +
            syntheticPeaks(startMs = baseMs + 60_000L, count = 10, intervalMs = 3000L)

        val features = extractor.extract(segments, dataOf(), peaks)

        assertEquals(2, features.size)
        assertEquals(30, features[0].ppgPeakCount)
        assertEquals(10, features[1].ppgPeakCount)
        // ⚠ 第一分钟：RR = 1000 ⇒ HR = 60
        assertEquals(60.0, requireNotNull(features[0].heartRateBpm), 1e-6)
        // ⚠ 第二分钟：RR = 3000 ⇒ **超界** ⇒ ⇒ 不可用
        assertNull(features[1].heartRateBpm)
    }

    @Test
    fun `每分钟的峰数会被记下来`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 60))

        val feature = extractor.extract(segments, dataOf(), syntheticPeaks(count = 42)).single()

        assertEquals(42, feature.ppgPeakCount)
    }

    @Test
    fun `特征是确定性的同样输入两次结果相同`() {
        val extractor = SleepFeatureExtractor(uncalibrated())
        val segments = listOf(segment(baseSecond, baseSecond + 180))
        val data = dataOf(accRecord(baseSecond, 0xFFFF), accRecord(baseSecond + 64, 0x00FF))
        val peaks = syntheticPeaks(count = 180)

        val first = extractor.extract(segments, data, peaks)
        val second = extractor.extract(segments, data, peaks)

        assertEquals(first, second)
    }
}
