package com.gohiking.feature.settings

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **设备详情页「可用指标」的纯逻辑**（[resolveAvailableCapabilities]）—— JVM 单测。
 *
 * ⚠ 覆盖的是 2026-11-19 真机验收暴露出来的那条：「可用指标」一直是空的
 *   ⇒ 三个来源必须**取并集**（契约层那条路首次连接时会把能力清空）。
 *
 * ⚠ 「请点亮手表屏幕」的判定在 [WearArbitrationFormatTest] 里（那边已有）。
 */
class WearDeviceDetailLogicTest {

    @Test
    fun `可用指标取三个来源的并集`() {
        val result = resolveAvailableCapabilities(
            declared = setOf(HealthCapability.DEVICE_INFO),
            verified = setOf(HealthCapability.BATTERY, HealthCapability.HEART_RATE),
            observed = setOf(HealthCapability.STEPS),
        )

        // ⚠ 排序按枚举声明顺序（稳定 ⇒ 界面不会每次重组都换顺序）
        assertEquals(
            listOf(
                HealthCapability.HEART_RATE,
                HealthCapability.BATTERY,
                HealthCapability.DEVICE_INFO,
                HealthCapability.STEPS,
            ),
            result,
        )
    }

    @Test
    fun `UNKNOWN 不进可用指标`() {
        val result = resolveAvailableCapabilities(
            declared = setOf(HealthCapability.UNKNOWN),
            verified = emptySet(),
            observed = emptySet(),
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun `什么都没读到时可用指标是空集而不是「没有指标」`() {
        val result = resolveAvailableCapabilities(
            declared = emptySet(),
            verified = emptySet(),
            observed = emptySet(),
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun `只收到过样本的能力也算可用`() {
        // ⚠ 契约层首次连接时会把能力清空 ⇒ 「我们真的收到过样本」是最后一道兜底
        val result = resolveAvailableCapabilities(
            declared = emptySet(),
            verified = emptySet(),
            observed = setOf(HealthCapability.HEART_RATE, HealthCapability.SPO2),
        )
        assertEquals(listOf(HealthCapability.HEART_RATE, HealthCapability.SPO2), result)
    }

    @Test
    fun `真机那一轮的七项能力都在列`() {
        // ⚠ 真机 2026-11-19 15:16:46 日志：驱动验证到的能力 =
        //   [DEVICE_INFO, BATTERY, STEPS, DISTANCE, CALORIES, HEART_RATE, SPO2]
        val result = resolveAvailableCapabilities(
            declared = emptySet(),
            verified = setOf(
                HealthCapability.DEVICE_INFO,
                HealthCapability.BATTERY,
                HealthCapability.STEPS,
                HealthCapability.DISTANCE,
                HealthCapability.CALORIES,
                HealthCapability.HEART_RATE,
                HealthCapability.SPO2,
            ),
            observed = emptySet(),
        )
        assertEquals(7, result.size)
        assertEquals(HealthCapability.HEART_RATE, result.first())
        assertEquals(HealthCapability.CALORIES, result.last())
    }
}
