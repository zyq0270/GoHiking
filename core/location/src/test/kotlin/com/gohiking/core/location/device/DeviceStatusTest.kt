// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DeviceStatus 纯函数 / 纯组装逻辑的 JVM 单测。
 *
 * snapshot / observe 依赖 Android Context（ConnectivityManager 等），需 instrumented
 * 测试或 Robolectric；此处把所有可判定的逻辑（低电量、stale fix、兜底组装）抽成纯函数覆盖，
 * 其中 aggregate 专门验证「无网络 / 电量读取异常 / 从未出点」等兜底语义。
 */
class DeviceStatusTest {

    private companion object {
        const val NOW = 1_000_000L
    }

    // ---- isLowBattery 低电量边界 ----

    @Test
    fun `未充电_阈值20含等号_判低电量`() {
        assertTrue(DeviceStatus.isLowBattery(20, false))
    }

    @Test
    fun `未充电_阈值21不判低电量`() {
        assertFalse(DeviceStatus.isLowBattery(21, false))
    }

    @Test
    fun `未充电_0电量判低电量`() {
        assertTrue(DeviceStatus.isLowBattery(0, false))
        assertTrue(DeviceStatus.isLowBattery(10, false))
    }

    @Test
    fun `充电中_即使极低电量也不告警`() {
        assertFalse(DeviceStatus.isLowBattery(1, true))
        assertFalse(DeviceStatus.isLowBattery(20, true))
    }

    @Test
    fun `未知负值与越界电量_不误报低电量`() {
        assertFalse(DeviceStatus.isLowBattery(DeviceStatus.UNKNOWN_BATTERY_PCT, false))
        assertFalse(DeviceStatus.isLowBattery(101, false))
        assertFalse(DeviceStatus.isLowBattery(Int.MIN_VALUE, false))
    }

    // ---- hasStaleFix stale 边界 ----

    @Test
    fun `从未出点_null_恒为stale`() {
        assertTrue(DeviceStatus.hasStaleFix(null, NOW))
    }

    @Test
    fun `恰好等于默认阈值15s_不算stale`() {
        assertFalse(DeviceStatus.hasStaleFix(NOW - 15_000L, NOW))
    }

    @Test
    fun `超过默认阈值1ms_判stale`() {
        assertTrue(DeviceStatus.hasStaleFix(NOW - 15_001L, NOW))
    }

    @Test
    fun `刚出点不算stale`() {
        assertFalse(DeviceStatus.hasStaleFix(NOW, NOW))
        assertFalse(DeviceStatus.hasStaleFix(NOW - 1_000L, NOW))
    }

    @Test
    fun `未来时间戳_时钟回拨_不误报stale`() {
        assertFalse(DeviceStatus.hasStaleFix(NOW + 5_000L, NOW))
    }

    @Test
    fun `自定义阈值生效`() {
        assertTrue(DeviceStatus.hasStaleFix(NOW - 2_000L, NOW, thresholdMs = 1_000L))
        assertFalse(DeviceStatus.hasStaleFix(NOW - 2_000L, NOW, thresholdMs = 3_000L))
    }

    @Test
    fun `阈值0或负值_相等不stale_过期1ms即stale`() {
        assertFalse(DeviceStatus.hasStaleFix(NOW, NOW, thresholdMs = 0L))
        assertTrue(DeviceStatus.hasStaleFix(NOW - 1L, NOW, thresholdMs = 0L))
        assertFalse(DeviceStatus.hasStaleFix(NOW, NOW, thresholdMs = -100L))
    }

    // ---- aggregate 无网络 / 异常兜底 ----

    @Test
    fun `全兜底输入_无网络_电量未知_无fix_给安全快照`() {
        val s = DeviceStatus.aggregate(
            networkAvailable = false,
            batteryPct = DeviceStatus.UNKNOWN_BATTERY_PCT,
            charging = false,
            ignoringBatteryOptimizations = false,
            lastFixAtMs = null,
            nowMs = NOW,
        )
        assertFalse(s.networkAvailable)
        assertEquals(DeviceStatus.UNKNOWN_BATTERY_PCT, s.batteryPct)
        assertFalse(s.isLowBattery)
        assertFalse(s.ignoringBatteryOptimizations)
        assertNull(s.lastFixAtMs)
        assertTrue(s.noFix)
    }

    @Test
    fun `异常电量值负值_组装后不误报低电量`() {
        val s = DeviceStatus.aggregate(
            networkAvailable = false,
            batteryPct = -7,
            charging = false,
            ignoringBatteryOptimizations = false,
            lastFixAtMs = NOW - 100L,
            nowMs = NOW,
        )
        assertFalse(s.isLowBattery)
        assertFalse(s.noFix)
    }

    @Test
    fun `近期有效fix_noFix为false`() {
        val s = DeviceStatus.aggregate(
            networkAvailable = true,
            batteryPct = 80,
            charging = false,
            ignoringBatteryOptimizations = true,
            lastFixAtMs = NOW - 1_000L,
            nowMs = NOW,
        )
        assertTrue(s.networkAvailable)
        assertEquals(NOW - 1_000L, requireNotNull(s.lastFixAtMs) { "近期有效 fix 应有定位时间戳" })
        assertFalse(s.noFix)
        assertTrue(s.ignoringBatteryOptimizations)
    }

    @Test
    fun `过期fix_noFix为true`() {
        val s = DeviceStatus.aggregate(
            networkAvailable = true,
            batteryPct = 80,
            charging = false,
            ignoringBatteryOptimizations = false,
            lastFixAtMs = NOW - 20_000L,
            nowMs = NOW,
        )
        assertTrue(s.noFix)
    }

    @Test
    fun `低电量与充电状态_正确派生到快照`() {
        val low = DeviceStatus.aggregate(true, 15, false, false, NOW - 1L, NOW)
        assertTrue(low.isLowBattery)
        val charging = DeviceStatus.aggregate(true, 15, true, false, NOW - 1L, NOW)
        assertFalse(charging.isLowBattery)
    }
}
