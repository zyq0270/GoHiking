package com.gohiking.core.location.step

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 计步源选择的纯判定（PRD §4.5.3 四级降级 / F-REC-70）。
 *
 * 覆盖的核心断言：**没有 `ACTIVITY_RECOGNITION` 权限时 ①② 不可用，
 * 直接落到 ③（加速度计自研算法，不需要任何运行时权限）**，而不是「完全不可用」。
 */
class StepSourcePlanTest {

    @Test
    fun `有权限且有计步器时选 counter`() {
        assertEquals(
            StepLevel.COUNTER,
            StepSourcePlan.decide(hasPermission = true, hasCounter = true, hasDetector = true, hasAccel = true),
        )
    }

    @Test
    fun `无 counter 但有 detector 时选 detector`() {
        assertEquals(
            StepLevel.DETECTOR,
            StepSourcePlan.decide(hasPermission = true, hasCounter = false, hasDetector = true, hasAccel = true),
        )
    }

    @Test
    fun `无权限时跳过 counter 与 detector 直接落到加速度算法`() {
        assertEquals(
            StepLevel.ACCEL,
            StepSourcePlan.decide(hasPermission = false, hasCounter = true, hasDetector = true, hasAccel = true),
        )
    }

    @Test
    fun `无权限且无加速度计时不可用`() {
        assertEquals(
            StepLevel.UNAVAILABLE,
            StepSourcePlan.decide(hasPermission = false, hasCounter = true, hasDetector = true, hasAccel = false),
        )
    }

    @Test
    fun `有权限但无计步器时落到加速度算法`() {
        assertEquals(
            StepLevel.ACCEL,
            StepSourcePlan.decide(hasPermission = true, hasCounter = false, hasDetector = false, hasAccel = true),
        )
    }

    @Test
    fun `什么都没有时不可用`() {
        assertEquals(
            StepLevel.UNAVAILABLE,
            StepSourcePlan.decide(hasPermission = true, hasCounter = false, hasDetector = false, hasAccel = false),
        )
    }
}
