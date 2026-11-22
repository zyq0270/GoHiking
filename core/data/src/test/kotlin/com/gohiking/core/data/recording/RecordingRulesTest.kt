package com.gohiking.core.data.recording

import com.gohiking.core.data.blind.BlindSpokenMarks
import com.gohiking.core.model.LatLngValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记录 / 恢复纯逻辑单测（零 Android framework 依赖）。
 *
 * 覆盖：采样间隔判定、速度/配速 null 边界、恢复态保留（revealed / 沿路线已走量）、
 * discard 护栏。这些逻辑被 RecordingSession 调用，抽成 RecordingRules 便于 JVM 直接测。
 */
class RecordingRulesTest {

    @Test
    fun 采样间隔_低电量或省电才_3000ms() {
        assertEquals(1_000L, RecordingRules.sampleIntervalMs(lowBattery = false, powerSaveEnabled = false))
        assertEquals(3_000L, RecordingRules.sampleIntervalMs(lowBattery = true, powerSaveEnabled = false))
        assertEquals(3_000L, RecordingRules.sampleIntervalMs(lowBattery = false, powerSaveEnabled = true))
        assertEquals(3_000L, RecordingRules.sampleIntervalMs(lowBattery = true, powerSaveEnabled = true))
    }

    @Test
    fun 当前速度_时间差非法或位移非有限值给_null() {
        assertNull(RecordingRules.currentSpeedMps(100.0, 0L))
        assertNull(RecordingRules.currentSpeedMps(100.0, -5L))
        assertNull(RecordingRules.currentSpeedMps(Double.NaN, 1_000L))
        assertNull(RecordingRules.currentSpeedMps(Double.POSITIVE_INFINITY, 1_000L))
        assertEquals(50.0, requireNotNull(RecordingRules.currentSpeedMps(50.0, 1_000L)), 1e-9)
    }

    @Test
    fun 平均配速_距离小于50m或运动时长非正给_null() {
        assertNull(RecordingRules.avgPaceSecPerKm(49.0, 100))
        assertNull(RecordingRules.avgPaceSecPerKm(100.0, 0))
        assertNull(RecordingRules.avgPaceSecPerKm(100.0, -1))
        assertEquals(600.0, requireNotNull(RecordingRules.avgPaceSecPerKm(1_000.0, 600)), 1e-9)
    }

    @Test
    fun 恢复态保留_revealed_从_marks_读回且兼容旧快照() {
        assertFalse(RecordingRules.revealedFromMarks(BlindSpokenMarks()))
        assertTrue(RecordingRules.revealedFromMarks(BlindSpokenMarks(revealed = true)))
        // 旧快照没有 revealed 字段，spokenArrived 兜底
        assertTrue(RecordingRules.revealedFromMarks(BlindSpokenMarks(spokenArrived = true)))
    }

    @Test
    fun 恢复态保留_沿路线已走量重算不归零() {
        val path = listOf(LatLngValue(30.0, 120.0), LatLngValue(30.01, 120.0))
        val points = listOf(
            LatLngValue(30.0, 120.0),
            LatLngValue(30.005, 120.0),
            LatLngValue(30.01, 120.0),
        )
        val walked = RecordingRules.recomputeWalkedAlongRouteM(path, points)
        assertNotNull(walked)
        assertTrue("恢复后沿路线已走量必须 > 0（不归零）", requireNotNull(walked) > 0.0)
    }

    @Test
    fun 恢复态保留_折线不足或轨迹点为空时重算不出给_null() {
        assertNull(RecordingRules.recomputeWalkedAlongRouteM(emptyList(), listOf(LatLngValue(30.0, 120.0))))
        assertNull(
            RecordingRules.recomputeWalkedAlongRouteM(
                listOf(LatLngValue(30.0, 120.0), LatLngValue(30.01, 120.0)),
                emptyList(),
            ),
        )
    }

    @Test
    fun discard_护栏_服务自恢复且采集中默认拒绝() {
        assertFalse(RecordingRules.discardGuardAllows(recoveredByService = true, isCollecting = true, force = false))
        assertTrue(RecordingRules.discardGuardAllows(recoveredByService = true, isCollecting = true, force = true))
        assertTrue(RecordingRules.discardGuardAllows(recoveredByService = false, isCollecting = true, force = false))
        assertTrue(RecordingRules.discardGuardAllows(recoveredByService = true, isCollecting = false, force = false))
    }

    @Test
    fun 提醒总开关_设置与会话都开才激活() {
        assertTrue(RecordingRules.alertsActive(settingMasterEnabled = true, sessionSwitch = true))
        assertFalse(RecordingRules.alertsActive(settingMasterEnabled = true, sessionSwitch = false))
        assertFalse(RecordingRules.alertsActive(settingMasterEnabled = false, sessionSwitch = true))
        assertFalse(RecordingRules.alertsActive(settingMasterEnabled = false, sessionSwitch = false))
    }

    @Test
    fun 提醒总开关_会话默认开时等价于设置总开关() {
        // start() / 崩溃恢复把 sessionSwitch 重置为 true：effective 必须完全跟随 masterEnabled
        assertTrue(RecordingRules.alertsActive(settingMasterEnabled = true, sessionSwitch = true))
        assertFalse(RecordingRules.alertsActive(settingMasterEnabled = false, sessionSwitch = true))
    }

    @Test
    fun 省电判定_设置省电或低电量任一即激活() {
        assertFalse(RecordingRules.powerSavingActive(settingPowerSaving = false, lowBattery = false))
        assertTrue(RecordingRules.powerSavingActive(settingPowerSaving = true, lowBattery = false))
        assertTrue(RecordingRules.powerSavingActive(settingPowerSaving = false, lowBattery = true))
        assertTrue(RecordingRules.powerSavingActive(settingPowerSaving = true, lowBattery = true))
    }

    @Test
    fun 省电判定_与采样间隔派生一致_激活给3000ms否则1000ms() {
        for (sp in listOf(false, true)) {
            for (lb in listOf(false, true)) {
                val expected = if (RecordingRules.powerSavingActive(sp, lb)) 3_000L else 1_000L
                assertEquals(expected, RecordingRules.sampleIntervalMs(lowBattery = lb, powerSaveEnabled = sp))
            }
        }
    }
}
