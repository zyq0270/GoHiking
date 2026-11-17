package com.gohiking.core.wearable.session

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MeasurementArmingPolicy]（WEARABLE §6.2「开测量」）。
 *
 * 这条策略存在的理由：**能力位图只说明「声称支持」，不代表已经在测量**。
 * 漏开 ⇒ 设备一条数据都不推，界面永远「—」，而所有门禁都是绿的。
 */
class MeasurementArmingPolicyTest {

    @Test
    fun `全能力设备同时开心率与血氧`() {
        val targets = MeasurementArmingPolicy.targets(
            setOf(HealthCapability.HEART_RATE, HealthCapability.SPO2, HealthCapability.BATTERY),
        )

        assertEquals(listOf(HealthCapability.HEART_RATE, HealthCapability.SPO2), targets)
    }

    @Test
    fun `只有心率能力时只开心率`() {
        val targets = MeasurementArmingPolicy.targets(setOf(HealthCapability.HEART_RATE))

        assertEquals(listOf(HealthCapability.HEART_RATE), targets)
    }

    @Test
    fun `只有血氧能力时只开血氧`() {
        val targets = MeasurementArmingPolicy.targets(setOf(HealthCapability.SPO2))

        assertEquals(listOf(HealthCapability.SPO2), targets)
    }

    @Test
    fun `能力位图为空时仍然尝试开心率`() {
        // 位图没回（老固件 / 解析失败）≠ 不支持：宁可多发一条命令，也不要整段采不到
        val targets = MeasurementArmingPolicy.targets(emptySet())

        assertEquals(listOf(HealthCapability.HEART_RATE), targets)
    }

    @Test
    fun `设备只支持电量时不瞎开心率`() {
        val targets = MeasurementArmingPolicy.targets(setOf(HealthCapability.BATTERY))

        assertTrue(targets.isEmpty())
    }

    @Test
    fun `电量能力决定是否刷新电量`() {
        assertTrue(MeasurementArmingPolicy.shouldRefreshBattery(setOf(HealthCapability.BATTERY)))
        assertTrue(MeasurementArmingPolicy.shouldRefreshBattery(emptySet()))
        assertFalse(MeasurementArmingPolicy.shouldRefreshBattery(setOf(HealthCapability.HEART_RATE)))
    }

    @Test
    fun `窗口能力不含电量与设备信息`() {
        assertFalse(MeasurementArmingPolicy.WINDOWED.contains(HealthCapability.BATTERY))
        assertFalse(MeasurementArmingPolicy.WINDOWED.contains(HealthCapability.DEVICE_INFO))
    }
}
