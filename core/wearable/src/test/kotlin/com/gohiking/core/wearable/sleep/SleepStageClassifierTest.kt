package com.gohiking.core.wearable.sleep

import com.gohiking.core.wearable.domain.SleepStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **阶段分档器**的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **阈值未标定 ⇒ 不产出阶段**（`null`） | 改成「产出 LIGHT」⇒ **红** |
 * | 2 | **深睡阈值边界**（`>=` 归深睡） | 改成 `>` ⇒ 红 |
 * | 3 | **浅睡阈值边界**（`>=` 归浅睡） | 改成 `>` ⇒ 红 |
 * | 4 | **区间内但分很低 ⇒ 清醒**（不是 null） | 改成 null ⇒ 红 |
 * | 5 | **标量 0 ⇒ 清醒** | 改成浅睡 ⇒ 红 |
 * | 6 | **⚠⚠ 永远不产出 `REM`** | 枚举里加 REM 分支 ⇒ 红 |
 * | 7 | **标量不可用 ⇒ 不产出阶段** | 兜底成浅睡 ⇒ 红 |
 * | 8 | **非法阈值 ⇒ 不产出阶段** | 硬贴 ⇒ 红 |
 */
class SleepStageClassifierTest {

    /** 一组阈值。 */
    private fun thresholds(deep: Int = 80, light: Int = 1) =
        SleepStageThresholds(deepThreshold = deep, lightThreshold = light)

    /** 已标定的配置。 */
    private fun calibrated(thresholds: SleepStageThresholds = thresholds()) =
        SleepStageCalibration.uncalibrated().copy(
            state = SleepCalibrationState.CALIBRATED,
            thresholds = thresholds,
        )

    /** 一个标量。 */
    private fun scalar(value: Int?) = SleepDepthScalar(0L, value, null)

    // ------------------------------------------------------------------ ① 未标定

    @Test
    fun `阈值未标定时不产出阶段`() {
        // ⚠⚠ **反向验证**：把这里改成「产出 LIGHT」⇒ **这条测试必须红**
        val stage = SleepStageClassifier.classify(
            scalar(50),
            SleepStageCalibration.uncalibrated(),
        )

        assertNull("未标定 ⇒ 不产出阶段", stage)
    }

    @Test
    fun `状态是总闸_标成未标定即使阈值在位也不产出阶段`() {
        val calibration = calibrated().copy(state = SleepCalibrationState.UNCALIBRATED)

        assertNull(SleepStageClassifier.classify(scalar(50), calibration))
    }

    @Test
    fun `标量不可用时不产出阶段`() {
        val stage = SleepStageClassifier.classify(
            SleepDepthScalar(0L, null, SleepScalarUnavailableReason.NOT_CALIBRATED),
            calibrated(),
        )

        assertNull(stage)
    }

    // ------------------------------------------------------------------ ② 边界

    @Test
    fun `标量等于深睡阈值时判为深睡`() {
        val stage = SleepStageClassifier.classify(scalar(80), calibrated(thresholds(deep = 80)))

        assertEquals(SleepStage.DEEP, stage)
    }

    @Test
    fun `标量比深睡阈值小一档时判为浅睡`() {
        val stage = SleepStageClassifier.classify(scalar(79), calibrated(thresholds(deep = 80)))

        assertEquals(SleepStage.LIGHT, stage)
    }

    @Test
    fun `标量等于浅睡阈值时判为浅睡`() {
        val stage = SleepStageClassifier.classify(scalar(1), calibrated(thresholds(light = 1)))

        assertEquals(SleepStage.LIGHT, stage)
    }

    @Test
    fun `区间内但分低于浅睡阈值时判为清醒`() {
        // ⚠ 浅睡阈值抬到 30 ⇒ 20 分落在「区间内但不够浅睡」⇒ ⇒ 清醒
        val stage = SleepStageClassifier.classify(scalar(20), calibrated(thresholds(light = 30)))

        assertEquals(SleepStage.AWAKE, stage)
    }

    @Test
    fun `标量为零时判为清醒`() {
        val stage = SleepStageClassifier.classify(scalar(0), calibrated())

        assertEquals(SleepStage.AWAKE, stage)
    }

    // ------------------------------------------------------------------ ③ 永不 REM

    @Test
    fun `永远不产出REM`() {
        // ⚠⚠ **红线二**：把整个 0..100 全扫一遍 ⇒ **一个 REM 都不许出现**
        for (value in 0..100) {
            val stage = SleepStageClassifier.classify(scalar(value), calibrated())
            assertTrue("标量 $value 产出了 REM", stage != SleepStage.REM)
        }
        // ⚠ 阈值再离谱也不许出现 REM
        for (deep in 1..100) {
            for (light in 1..deep) {
                val stage = SleepStageClassifier.classify(
                    scalar(100),
                    calibrated(thresholds(deep = deep, light = light)),
                )
                assertTrue("深睡阈值 $deep / 浅睡阈值 $light 产出了 REM", stage != SleepStage.REM)
            }
        }
    }

    // ------------------------------------------------------------------ ④ 非法阈值

    @Test
    fun `非法阈值不产出阶段`() {
        // ⚠ 浅睡阈值 = 0（非法：区间内至少 1）
        assertNull(
            SleepStageClassifier.classify(
                scalar(50),
                calibrated(thresholds(deep = 80, light = 0)),
            ),
        )
        // ⚠ 深睡阈值 < 浅睡阈值（非法）
        assertNull(
            SleepStageClassifier.classify(
                scalar(50),
                calibrated(thresholds(deep = 20, light = 30)),
            ),
        )
        // ⚠ 超出 100（非法）
        assertNull(
            SleepStageClassifier.classify(
                scalar(50),
                calibrated(thresholds(deep = 120, light = 1)),
            ),
        )
    }
}
