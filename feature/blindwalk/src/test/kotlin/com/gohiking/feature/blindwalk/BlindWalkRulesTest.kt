// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.blindwalk

import com.gohiking.core.common.format.DistanceUnit
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.DisplayUnits
import com.gohiking.core.location.compass.CompassAvailability
import com.gohiking.core.model.LatLngValue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 盲步纯逻辑单测（零 Android / 零 Compose 依赖，覆盖 dev-contract 要求的 6 类主题）：
 * 夜间判定、走不到判定、三级罗盘分支、直线副行格式化、存线路折线选择、mode 提示。
 */
class BlindWalkRulesTest {

    @Before
    fun setUp(): Unit {
        // 直线副行格式化走 DisplayUnitProvider，统一从公制起测
        DisplayUnitProvider.resetToMetric()
    }

    @After
    fun tearDown(): Unit {
        DisplayUnitProvider.resetToMetric()
    }

    // ---- 夜间判定（F-BLIND-23）----

    @Test
    fun `夜间起点22点整为夜间`() {
        assertTrue(isNight(22, 0))
    }

    @Test
    fun `夜间终点6点整不算夜间`() {
        assertFalse(isNight(6, 0))
    }

    @Test
    fun `凌晨属于夜间`() {
        assertTrue(isNight(0, 0))
        assertTrue(isNight(3, 30))
        assertTrue(isNight(5, 59))
        assertTrue(isNight(23, 59))
    }

    @Test
    fun `白天不属于夜间`() {
        assertFalse(isNight(6, 1))
        assertFalse(isNight(12, 0))
        assertFalse(isNight(21, 59))
    }

    // ---- 走不到判定（F-BLIND-27）----

    @Test
    fun `运动时长不足不提示`() {
        assertFalse(shouldSuggestChangeTarget(19 * 60, 800.0, 795.0, 0))
    }

    @Test
    fun `长时间无明显改善提示换目标`() {
        // 20 分钟+、最小历史 800m、当前 795m → 仅改善 5m < 50m
        assertTrue(shouldSuggestChangeTarget(20 * 60 + 1, 800.0, 795.0, 0))
        // 甚至走远了（当前比历史最小还大）也应提示
        assertTrue(shouldSuggestChangeTarget(30 * 60, 800.0, 900.0, 0))
    }

    @Test
    fun `长时间明显改善不提示`() {
        assertFalse(shouldSuggestChangeTarget(25 * 60, 800.0, 700.0, 0)) // 改善 100m
    }

    @Test
    fun `持续偏离超过2分钟直接提示`() {
        assertTrue(shouldSuggestChangeTarget(60, 800.0, 200.0, 120))
        assertFalse(shouldSuggestChangeTarget(60, 800.0, 200.0, 119))
    }

    @Test
    fun `缺直线剩余数据不误报`() {
        assertFalse(shouldSuggestChangeTarget(30 * 60, null, null, 0))
        assertFalse(shouldSuggestChangeTarget(30 * 60, 800.0, null, 0))
        assertFalse(shouldSuggestChangeTarget(30 * 60, null, 795.0, 0))
    }

    @Test
    fun `阈值可配置`() {
        assertTrue(shouldSuggestChangeTarget(61, 100.0, 100.0, 0, minElapsedSec = 60, minImprovementM = 10.0))
        assertFalse(shouldSuggestChangeTarget(60, 100.0, 100.0, 0, minElapsedSec = 60, minImprovementM = 10.0))
        assertTrue(shouldSuggestChangeTarget(10, 800.0, 200.0, 30, offRouteTriggerSec = 30))
    }

    // ---- 三级罗盘分支（F-BLIND-06）----

    @Test
    fun `罗盘不可用只显示距离`() {
        assertEquals(
            CompassRenderMode.DISTANCE_ONLY,
            compassRenderMode(CompassAvailability.UNAVAILABLE, 45.0),
        )
        assertEquals(
            CompassRenderMode.DISTANCE_ONLY,
            compassRenderMode(CompassAvailability.UNAVAILABLE, null),
        )
    }

    @Test
    fun `绝对方位角分支`() {
        assertEquals(
            CompassRenderMode.ABSOLUTE_BEARING,
            compassRenderMode(CompassAvailability.ABSOLUTE_BEARING, null),
        )
        assertEquals(
            CompassRenderMode.ABSOLUTE_BEARING,
            compassRenderMode(CompassAvailability.ABSOLUTE_BEARING, 90.0),
        )
    }

    @Test
    fun `相对朝向用相对箭头`() {
        assertEquals(
            CompassRenderMode.RELATIVE_ARROW,
            compassRenderMode(CompassAvailability.RELATIVE_HEADING, 30.0),
        )
    }

    @Test
    fun `相对朝向但尚无角度时安全降级为绝对方位角`() {
        assertEquals(
            CompassRenderMode.ABSOLUTE_BEARING,
            compassRenderMode(CompassAvailability.RELATIVE_HEADING, null),
        )
    }

    // ---- 直线副行格式化（F-BLIND-05）----

    @Test
    fun `直线剩余按公制格式化`() {
        assertEquals("832 m", straightDistanceText(832.0))
        assertEquals("1.25 km", straightDistanceText(1250.0))
    }

    @Test
    fun `直线剩余为空显示占位符`() {
        assertEquals("—", straightDistanceText(null))
        assertEquals("--", straightDistanceText(null, "--"))
    }

    @Test
    fun `直线剩余单位跟随英制设置`() {
        DisplayUnitProvider.update(DisplayUnits(distance = DistanceUnit.IMPERIAL))
        assertEquals("1.00 mi", straightDistanceText(1609.344))
        assertEquals("909 yd", straightDistanceText(832.0))
    }

    // ---- 存线路折线选择（F-BLIND-14）----

    @Test
    fun `有规划折线时拼起点与目标点`() {
        val plan = listOf(LatLngValue(1.0, 1.0), LatLngValue(2.0, 2.0), LatLngValue(3.0, 3.0))
        val walked = listOf(LatLngValue(9.0, 9.0), LatLngValue(9.1, 9.1))
        val result = buildSavedRoutePolyline(0.5, 0.5, 4.0, 4.0, plan, walked)
        assertEquals(5, result.size)
        assertEquals(LatLngValue(0.5, 0.5), result.first())
        assertEquals(LatLngValue(4.0, 4.0), result.last())
        assertEquals(plan[1], result[2])
    }

    @Test
    fun `规划折线首末点重合时去相邻重复`() {
        val plan = listOf(LatLngValue(1.0, 1.0), LatLngValue(2.0, 2.0))
        val result = buildSavedRoutePolyline(1.0, 1.0, 2.0, 2.0, plan, emptyList())
        // 起点==plan[0]、目标点==plan[last] → 各去掉 1 个重复
        assertEquals(2, result.size)
    }

    @Test
    fun `无规划折线时退回已走轨迹`() {
        val walked = listOf(LatLngValue(9.0, 9.0), LatLngValue(9.1, 9.1))
        val single = listOf(LatLngValue(1.0, 1.0))
        assertEquals(walked, buildSavedRoutePolyline(0.0, 0.0, 5.0, 5.0, single, walked))
        assertEquals(walked, buildSavedRoutePolyline(0.0, 0.0, 5.0, 5.0, emptyList(), walked))
    }

    // ---- mode 提示（F-BLIND-14 / core:map mode 真实生效）----

    @Test
    fun `BIKE模式显示骑行提示`() {
        assertTrue(isBikeMode("BIKE"))
        assertTrue(isBikeMode("bike"))
        assertFalse(isBikeMode("WALK"))
        assertFalse(isBikeMode(null))
        assertFalse(isBikeMode(""))
    }
}
