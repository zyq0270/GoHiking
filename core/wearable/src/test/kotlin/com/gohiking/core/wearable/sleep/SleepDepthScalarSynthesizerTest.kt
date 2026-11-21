package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **标量合成器**的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **硬约束一：区间外 = 0（醒）** | 区间外给 1 ⇒ 红 |
 * | 2 | **硬约束二：区间内 ≥ 1** | 允许出现 0 ⇒ 红 |
 * | 3 | **硬约束三：单调**（往「更醒」推 ⇒ 标量不增） | 权重符号写反 ⇒ 红 |
 * | 4 | **权重未标定 ⇒ 不产出标量** | 给个默认权重 ⇒ 红 |
 * | 5 | **缺特征 ⇒ 该项不参与**（不是当成 0 参与） | 缺特征当成 0 ⇒ 红 |
 * | 6 | **严格模式 ⇒ 缺特征 ⇒ 标量不可用** | 去掉严格模式 ⇒ 红 |
 * | 7 | ⚠ **只有体动 ⇒ 最多两档 ⇒ 绝不产深睡**（PRD v1.66 ㉞ ①） | 不压深睡阈值 ⇒ 红 |
 */
class SleepDepthScalarSynthesizerTest {

    // ------------------------------------------------------------------ 夹具

    /** **一组「像样」的权重**（⚠ 真机上必须重新标）。 */
    private val weights = SleepDepthWeights(
        baseScore = 50,
        activityWeight = 40.0,
        rmssdWeight = 20.0,
        heartRateWeight = 20.0,
        rmssdReferenceMs = 50.0,
        heartRateReferenceBpm = 80.0,
    )

    /** **已标定的配置**。 */
    private fun calibrated(weights: SleepDepthWeights = this.weights) =
        SleepStageCalibration.uncalibrated().copy(
            state = SleepCalibrationState.CALIBRATED,
            weights = weights,
        )

    /** **一个特征**。 */
    private fun feature(
        startMs: Long = 0L,
        activityRatio: Double? = 0.0,
        rmssdMs: Double? = 20.0,
        heartRateBpm: Double? = 60.0,
    ) = SleepMinuteFeature(
        startMs = startMs,
        activitySlots = activityRatio?.let { Math.round(it * 15).toInt() },
        activityObservedSlots = if (activityRatio == null) null else 15,
        activityRatio = activityRatio,
        heartRateBpm = heartRateBpm,
        rmssdMs = rmssdMs,
        sdnnMs = rmssdMs,
        ppgAmplitudeMean = null,
    )

    // ------------------------------------------------------------------ ① 硬约束一

    @Test
    fun `硬约束一_区间外的分钟标量恒为零`() {
        val awake = SleepDepthScalarSynthesizer.awake(1_795_101_000_000L)

        assertEquals(0, awake.value)
        assertTrue(awake.isAvailable)
        assertNull(awake.reason)
    }

    // ------------------------------------------------------------------ ② 硬约束二

    @Test
    fun `硬约束二_区间内的标量至少为一`() {
        // ⚠ 体动权重拉到 100 ⇒ 原始分会被压到负数 ⇒ **必须被夹到 1**
        val harsh = weights.copy(activityWeight = 100.0)
        val synthesizer = SleepDepthScalarSynthesizer(calibrated(harsh))

        val scalar = synthesizer.synthesize(feature(activityRatio = 1.0))

        assertNotNull(scalar.value)
        assertTrue("区间内的标量必须 ≥ 1，实际=${scalar.value}", requireNotNull(scalar.value) >= 1)
        assertEquals(1, scalar.value)
    }

    @Test
    fun `标量永远落在一到一百之间`() {
        val synthesizer = SleepDepthScalarSynthesizer(calibrated())

        val lowest = synthesizer.synthesize(feature(activityRatio = 1.0, rmssdMs = 500.0, heartRateBpm = 300.0))
        val highest = synthesizer.synthesize(feature(activityRatio = 0.0, rmssdMs = 0.0, heartRateBpm = 0.0))

        assertTrue(requireNotNull(lowest.value) in 1..100)
        assertTrue(requireNotNull(highest.value) in 1..100)
    }

    // ------------------------------------------------------------------ ③ 硬约束三（单调）

    @Test
    fun `硬约束三_体动越大标量越小`() {
        val synthesizer = SleepDepthScalarSynthesizer(calibrated())

        val still = requireNotNull(synthesizer.synthesize(feature(activityRatio = 0.0)).value)
        val moving = requireNotNull(synthesizer.synthesize(feature(activityRatio = 0.5)).value)
        val movingMore = requireNotNull(synthesizer.synthesize(feature(activityRatio = 1.0)).value)

        assertTrue("体动↑ ⇒ 标量↓：$still → $moving", moving <= still)
        assertTrue("体动↑ ⇒ 标量↓：$moving → $movingMore", movingMore <= moving)
    }

    @Test
    fun `硬约束三_RMSSD越大标量越小`() {
        val synthesizer = SleepDepthScalarSynthesizer(calibrated())

        val low = requireNotNull(synthesizer.synthesize(feature(rmssdMs = 10.0)).value)
        val mid = requireNotNull(synthesizer.synthesize(feature(rmssdMs = 30.0)).value)
        val high = requireNotNull(synthesizer.synthesize(feature(rmssdMs = 60.0)).value)

        assertTrue("RMSSD↑ ⇒ 标量↓：$low → $mid", mid <= low)
        assertTrue("RMSSD↑ ⇒ 标量↓：$mid → $high", high <= mid)
    }

    @Test
    fun `硬约束三_心率越高标量越小`() {
        val synthesizer = SleepDepthScalarSynthesizer(calibrated())

        val slow = requireNotNull(synthesizer.synthesize(feature(heartRateBpm = 45.0)).value)
        val fast = requireNotNull(synthesizer.synthesize(feature(heartRateBpm = 75.0)).value)

        assertTrue("HR↑ ⇒ 标量↓：$slow → $fast", fast <= slow)
    }

    @Test
    fun `硬约束三_把特征整体往更醒的方向推标量不增`() {
        val synthesizer = SleepDepthScalarSynthesizer(calibrated())

        // ⚠ 一条「越来越醒」的序列：体动↑、RMSSD↑、心率↑
        val features = listOf(
            feature(activityRatio = 0.0, rmssdMs = 10.0, heartRateBpm = 45.0),
            feature(activityRatio = 0.25, rmssdMs = 20.0, heartRateBpm = 55.0),
            feature(activityRatio = 0.5, rmssdMs = 35.0, heartRateBpm = 65.0),
            feature(activityRatio = 0.75, rmssdMs = 50.0, heartRateBpm = 75.0),
            feature(activityRatio = 1.0, rmssdMs = 80.0, heartRateBpm = 90.0),
        )

        val scores = synthesizer.synthesizeAll(features).map { requireNotNull(it.value) }

        for (index in 1 until scores.size) {
            assertTrue(
                "越醒 ⇒ 标量不增：${scores[index - 1]} → ${scores[index]}",
                scores[index] <= scores[index - 1],
            )
        }
    }

    // ------------------------------------------------------------------ ④ 未标定

    @Test
    fun `权重未标定时不产出标量`() {
        val synthesizer = SleepDepthScalarSynthesizer(SleepStageCalibration.uncalibrated())

        val scalar = synthesizer.synthesize(feature())

        assertNull("未标定 ⇒ 不产出标量", scalar.value)
        assertEquals(SleepScalarUnavailableReason.NOT_CALIBRATED, scalar.reason)
        assertTrue(!scalar.isAvailable)
    }

    @Test
    fun `状态是总闸_标成未标定即使权重在位也不产出标量`() {
        val calibration = calibrated().copy(state = SleepCalibrationState.UNCALIBRATED)
        val synthesizer = SleepDepthScalarSynthesizer(calibration)

        assertNull(synthesizer.synthesize(feature()).value)
    }

    // ------------------------------------------------------------------ ⑤ 缺特征

    @Test
    fun `缺少某个特征时该项不参与而不是当成零参与`() {
        val synthesizer = SleepDepthScalarSynthesizer(calibrated())

        val missing = requireNotNull(synthesizer.synthesize(feature(rmssdMs = null)).value)
        // ⚠ RMSSD = 参考值 ⇒ 深度因子 = 0 ⇒ 与「没有这一项」等价
        val zeroFactor = requireNotNull(synthesizer.synthesize(feature(rmssdMs = 50.0)).value)

        assertEquals(zeroFactor, missing)
    }

    @Test
    fun `严格模式下缺特征则标量不可用`() {
        val strict = weights.copy(strictFeatures = true)
        val synthesizer = SleepDepthScalarSynthesizer(calibrated(strict))

        val scalar = synthesizer.synthesize(feature(activityRatio = null, rmssdMs = null, heartRateBpm = null))

        assertNull(scalar.value)
        assertEquals(SleepScalarUnavailableReason.MISSING_FEATURES, scalar.reason)
    }

    // 审查修复：SPC-4-04 「只有体动 ⇒ 最多两档、深睡必须等 PPG 解压」红线
    @Test
    fun `只有加速度体动位图时最多只到浅睡 绝不产深睡`() {
        // ⚠⚠ **反向验证点**：把「只有体动 ⇒ 压在深睡阈值之下」这段去掉
        //   ⇒ `baseScore = 90`（体动权重只有 5）⇒ 分数 85 ≥ 深睡阈值 80 ⇒ **会产深睡** ⇒ 本用例必红
        val greedy = weights.copy(baseScore = 90, activityWeight = 5.0)
        val thresholds = SleepStageThresholds(deepThreshold = 80, lightThreshold = 20)
        val calibration = calibrated(greedy).copy(thresholds = thresholds)
        val synthesizer = SleepDepthScalarSynthesizer(calibration)

        // ⚠ **只有加速度体动位图** ⇒ 没有任何 PPG 贡献（RMSSD 与心率都不可用）
        val scalar = synthesizer.synthesize(feature(activityRatio = 0.0, rmssdMs = null, heartRateBpm = null))
        val stage = SleepStageClassifier.classify(scalar, calibration)

        assertNotEquals("只有体动 ⇒ 绝不产深睡（PRD v1.66 ㉞ ①）", SleepStage.DEEP, stage)
        assertTrue(
            "只有体动 ⇒ 最多只到浅睡，实际=$stage",
            stage == SleepStage.LIGHT || stage == SleepStage.AWAKE,
        )
        // ⚠ 标量本身也必须被压在深睡阈值之下
        assertTrue(
            "只有体动 ⇒ 标量必须 < 深睡阈值",
            requireNotNull(scalar.value) < thresholds.deepThreshold,
        )
    }

    @Test
    fun `有PPG贡献时可以越过深睡阈值`() {
        // ⚠ **反向验证点**：把上面的「压阈值」误改成「无条件压」⇒ 这里就永远产不出深睡 ⇒ 本用例必红
        val greedy = weights.copy(baseScore = 90, activityWeight = 5.0)
        val thresholds = SleepStageThresholds(deepThreshold = 80, lightThreshold = 20)
        val calibration = calibrated(greedy).copy(thresholds = thresholds)
        val synthesizer = SleepDepthScalarSynthesizer(calibration)

        val scalar = synthesizer.synthesize(feature(activityRatio = 0.0, rmssdMs = 10.0, heartRateBpm = 50.0))

        assertEquals("有 PPG ⇒ 深睡是可达的", SleepStage.DEEP, SleepStageClassifier.classify(scalar, calibration))
    }
}
