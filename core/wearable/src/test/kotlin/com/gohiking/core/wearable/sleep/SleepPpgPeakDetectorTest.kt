package com.gohiking.core.wearable.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * **PPG 峰检测 + HRV 提取**的单元测试（**纯 JVM** ⇒ 不需要设备）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **已知心率的合成信号 ⇒ 检出的心率在容差内** | 峰检测写错 ⇒ 红 |
 * | 2 | **心率过快 ⇒ 不可用**（不是报一个混叠出来的错心率） | 去掉合理性检查 ⇒ 红 |
 * | 3 | **心率过慢 ⇒ 不可用** | 同上 ⇒ 红 |
 * | 4 | **信号缺失 / 平线 ⇒ 不可用**（**不是 0**） | 把空序列当 0 bpm ⇒ 红 |
 * | 5 | **RMSSD / SDNN 随波动增大而增大** | 公式写错 ⇒ 红 |
 * | 6 | **峰数 ≈ 预期心搏数** | 不应期写错 ⇒ 红 |
 */
class SleepPpgPeakDetectorTest {

    // ------------------------------------------------------------------ 合成信号

    /**
     * **合成一段 PPG 波形**（高斯脉冲串 + 确定性噪声）。
     *
     * ⚠ **完全确定**（固定随机种子）⇒ ⇒ 单测稳定。
     *
     * @param heartRateBpm 已知心率（bpm）。
     * @param jitterMs 心搏间隔抖动（毫秒，±）。
     */
    private fun syntheticPpg(
        startEpochSeconds: Long,
        sampleRateHz: Int = 25,
        durationSeconds: Int = 60,
        heartRateBpm: Double = 60.0,
        jitterMs: Double = 0.0,
        noiseAmplitude: Int = 2,
        seed: Long = 20261120L,
    ): SleepPpgWaveform {
        val random = Random(seed)
        val period = 60.0 / heartRateBpm
        val sigma = 0.09
        val beats = ArrayList<Double>()
        var beat = 0.31
        while (beat < durationSeconds) {
            beats.add(beat)
            val jitter = if (jitterMs > 0.0) {
                (random.nextDouble() * 2.0 - 1.0) * jitterMs / 1000.0
            } else {
                0.0
            }
            beat += period + jitter
        }
        val count = sampleRateHz * durationSeconds
        val samples = ArrayList<Int>(count)
        for (index in 0 until count) {
            val time = index.toDouble() / sampleRateHz
            var nearestDistance = Double.MAX_VALUE
            for (candidate in beats) {
                val distance = Math.abs(time - candidate)
                if (distance < nearestDistance) {
                    nearestDistance = distance
                }
            }
            var value = 100.0 * Math.exp(
                -(nearestDistance * nearestDistance) / (2.0 * sigma * sigma),
            )
            value += random.nextDouble() * 2.0 * noiseAmplitude - noiseAmplitude
            samples.add(value.toInt())
        }
        return SleepPpgWaveform(
            startEpochSeconds = startEpochSeconds,
            sampleRateHz = sampleRateHz,
            samples = samples,
        )
    }

    /** **统一参数**。 */
    private val params = PpgDetectionParams()

    // ------------------------------------------------------------------ ① 心率

    @Test
    fun `已知心率的合成信号检出的心率在容差内`() {
        val waveform = syntheticPpg(startEpochSeconds = 1_795_046_400L, heartRateBpm = 60.0)

        val peaks = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)
        val hrv = SleepPpgPeakDetector.hrvOf(peaks, coverage = 1.0, params = params)

        assertNotNull(hrv.heartRateBpm)
        // ⚠ 容差 = 10%（采样栅格量化 ⇒ 必然有毫秒级误差）
        assertTrue(
            "检出心率=${hrv.heartRateBpm}，应接近 60",
            Math.abs(hrv.heartRateBpm!! - 60.0) <= 6.0,
        )
        // ⚠ 60 秒 / 1 秒 = 60 拍（首拍在 0.31 s ⇒ 检出 59..60 个）
        assertTrue("检出峰数=${peaks.size}", peaks.size in 58..60)
    }

    @Test
    fun `心率偏快偏慢都能在容差内检出`() {
        for (target in listOf(48.0, 75.0, 96.0)) {
            val waveform = syntheticPpg(
                startEpochSeconds = 1_795_046_400L,
                heartRateBpm = target,
                seed = 7L,
            )
            val peaks = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)
            val hrv = SleepPpgPeakDetector.hrvOf(peaks, coverage = 1.0, params = params)

            assertNotNull("心率 $target 未检出", hrv.heartRateBpm)
            assertTrue(
                "检出心率=${hrv.heartRateBpm}，应接近 $target",
                Math.abs(hrv.heartRateBpm!! - target) <= target * 0.1,
            )
        }
    }

    // ------------------------------------------------------------------ ② 不可用

    @Test
    fun `心率过快时判为不可用而不是报一个混叠出来的错心率`() {
        // ⚠ 240 bpm ⇒ 间隔 0.25 s ⇒ **超过合理性上界 220** ⇒ ⇒ 不可用
        val waveform = syntheticPpg(
            startEpochSeconds = 1_795_046_400L,
            heartRateBpm = 240.0,
            seed = 11L,
        )
        val peaks = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)
        val hrv = SleepPpgPeakDetector.hrvOf(peaks, coverage = 1.0, params = params)

        // ⚠⚠ **不许**给一个「看起来正常」的心率
        assertNull("过快信号不应给出心率", hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
        assertNull(hrv.sdnnMs)
    }

    @Test
    fun `心率过慢时判为不可用`() {
        // ⚠ 20 bpm ⇒ 低于合理性下界 30 ⇒ ⇒ 不可用
        val waveform = syntheticPpg(
            startEpochSeconds = 1_795_046_400L,
            heartRateBpm = 20.0,
            seed = 13L,
        )
        val peaks = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)
        val hrv = SleepPpgPeakDetector.hrvOf(peaks, coverage = 1.0, params = params)

        assertNull("过慢信号不应给出心率", hrv.heartRateBpm)
    }

    @Test
    fun `信号缺失时判为不可用而不是零`() {
        // ⚠ 空波形
        val empty = SleepPpgWaveform(1_795_046_400L, 25, emptyList())
        assertTrue(SleepPpgPeakDetector.detectPeaks(empty, 25, params).isEmpty())

        // ⚠ 平线（全是同一个值）⇒ 动态范围 0 ⇒ 检不出峰
        val flat = SleepPpgWaveform(1_795_046_400L, 25, List(1500) { 100 })
        assertTrue(SleepPpgPeakDetector.detectPeaks(flat, 25, params).isEmpty())

        // ⚠ 即使有人硬塞一个空峰列表过来 ⇒ HRV 也是不可用（**不是 0**）
        val hrv = SleepPpgPeakDetector.hrvOf(emptyList(), coverage = 1.0, params = params)
        assertNull(hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
    }

    @Test
    fun `覆盖率不足时判为不可用`() {
        val waveform = syntheticPpg(startEpochSeconds = 1_795_046_400L)
        val peaks = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)

        val low = SleepPpgPeakDetector.hrvOf(peaks, coverage = 0.2, params = params)
        assertNull("覆盖不足时不应给出心率", low.heartRateBpm)

        val full = SleepPpgPeakDetector.hrvOf(peaks, coverage = 1.0, params = params)
        assertNotNull(full.heartRateBpm)
    }

    @Test
    fun `采样率非法时直接返回空峰列表`() {
        val waveform = syntheticPpg(startEpochSeconds = 1_795_046_400L)
        assertTrue(SleepPpgPeakDetector.detectPeaks(waveform, 0, params).isEmpty())
        assertTrue(SleepPpgPeakDetector.detectPeaks(waveform, -25, params).isEmpty())
    }

    // ------------------------------------------------------------------ ③ HRV 趋势

    @Test
    fun `RMSSD与SDNN随波动增大而增大`() {
        val steady = syntheticPpg(startEpochSeconds = 1_795_046_400L, jitterMs = 0.0, seed = 3L)
        val noisy = syntheticPpg(startEpochSeconds = 1_795_046_400L, jitterMs = 25.0, seed = 3L)

        val steadyHrv = SleepPpgPeakDetector.hrvOf(
            SleepPpgPeakDetector.detectPeaks(steady, 25, params),
            coverage = 1.0,
            params = params,
        )
        val noisyHrv = SleepPpgPeakDetector.hrvOf(
            SleepPpgPeakDetector.detectPeaks(noisy, 25, params),
            coverage = 1.0,
            params = params,
        )

        assertNotNull(steadyHrv.rmssdMs)
        assertNotNull(noisyHrv.rmssdMs)
        assertNotNull(steadyHrv.sdnnMs)
        assertNotNull(noisyHrv.sdnnMs)
        // ⚠⚠ **趋势必须对**：波动大 ⇒ RMSSD / SDNN 都更大
        assertTrue(
            "抖动信号 RMSSD=${noisyHrv.rmssdMs} 应大于平稳信号 RMSSD=${steadyHrv.rmssdMs}",
            noisyHrv.rmssdMs!! > steadyHrv.rmssdMs!!,
        )
        assertTrue(
            "抖动信号 SDNN=${noisyHrv.sdnnMs} 应大于平稳信号 SDNN=${steadyHrv.sdnnMs}",
            noisyHrv.sdnnMs!! > steadyHrv.sdnnMs!!,
        )
    }

    @Test
    fun `峰少于两个时算不出RMSSD与SDNN`() {
        val waveform = syntheticPpg(startEpochSeconds = 1_795_046_400L)
        val peaks = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)
        val single = peaks.take(1)

        val hrv = SleepPpgPeakDetector.hrvOf(single, coverage = 1.0, params = params)

        assertNull("一个峰算不出心率", hrv.heartRateBpm)
        assertNull(hrv.rmssdMs)
        assertNull(hrv.sdnnMs)
        // ⚠ 幅度还是有的（峰本身是真实观测）
        assertNotNull(hrv.amplitudeMean)
    }

    @Test
    fun `峰检测是确定性的同样输入两次结果相同`() {
        val waveform = syntheticPpg(startEpochSeconds = 1_795_046_400L, jitterMs = 15.0)

        val first = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)
        val second = SleepPpgPeakDetector.detectPeaks(waveform, 25, params)

        assertEquals(first.size, second.size)
        assertEquals(first, second)
    }
}
