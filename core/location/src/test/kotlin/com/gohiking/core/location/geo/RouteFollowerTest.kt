// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.geo

import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.RouteTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盲步沿路线跟随（盲步设计文档 §8.1 增补）。
 *
 * 全部是纯几何断言，不依赖任何 SDK。「已走」必须与定位质量无关 ——
 * 这正是真机上「已走 0 m / 轨迹不画 / 箭头不跟路」的根因所在。
 */
class RouteFollowerTest {

    /** 沿赤道向东 0.01°（≈ 1113 m） */
    private val straight = listOf(
        LatLngValue(0.0, 0.0),
        LatLngValue(0.0, 0.01),
    )

    /** 先向北 ≈ 99 m，再向东 ≈ 100 m 的 L 形 */
    private val lShape = listOf(
        LatLngValue(0.0, 0.0),
        LatLngValue(0.0009, 0.0),
        LatLngValue(0.0009, 0.0009),
    )

    // ---- 直线折线 ----

    @Test
    fun 直线_中途读数(): Unit {
        val f = RouteFollower(straight)
        val r = f.update(LatLngValue(0.0, 0.005))
        assertNotNull(r)
        val reading = requireNotNull(r) { "直线中途应给出读数" }
        assertTrue("剩余应约 556 m，实际=${reading.remainingM}", reading.remainingM in 540.0..575.0)
        assertTrue("横向偏离应≈0，实际=${r.lateralOffsetM}", r.lateralOffsetM < 1.0)
        assertEquals(90.0, r.lookaheadBearingDeg, 1.0)
        assertEquals(RouteTurn.STRAIGHT, r.turn)
        assertEquals(0.0, r.distanceToTurnM, 1e-9)
    }

    @Test
    fun 直线_前方无转弯(): Unit {
        val f = RouteFollower(straight)
        val r = requireNotNull(f.update(LatLngValue(0.0, 0.001))) { "直线上应给出读数" }
        assertEquals(RouteTurn.STRAIGHT, r.turn)
        assertNull(RouteGeometry.nextTurn(straight, r.segmentIndex))
    }

    @Test
    fun 直线_引导点在前方而不在终点(): Unit {
        val f = RouteFollower(straight, lookaheadM = 25.0)
        val r = requireNotNull(f.update(LatLngValue(0.0, 0.001))) { "直线上应给出读数" }
        // 引导点应在当前位置之后约 25 m，而不是终点（终点还差 1000+ m）
        assertEquals(0.001 * 111_320.0 + 25.0, r.lookahead.longitude * 111_320.0, 1.0)
    }

    // ---- 转向 ----

    @Test
    fun L形_第一条腿前方是右转(): Unit {
        val f = RouteFollower(lShape)
        val r = requireNotNull(f.update(LatLngValue(0.0002, 0.0))) { "L 形第一条腿上应给出读数" }
        assertEquals(RouteTurn.RIGHT, r.turn)
        // 到拐点约 77 m（拐点 99.5 m − 当前 22 m）
        assertTrue("到拐点应约 77 m，实际=${r.distanceToTurnM}", r.distanceToTurnM in 65.0..90.0)
    }

    @Test
    fun 反向L_前方是左转(): Unit {
        val reverse = listOf(
            LatLngValue(0.0, 0.0),
            LatLngValue(0.0009, 0.0),
            LatLngValue(0.0009, -0.0009),
        )
        val f = RouteFollower(reverse)
        val r = requireNotNull(f.update(LatLngValue(0.0002, 0.0))) { "反向 L 形上应给出读数" }
        assertEquals(RouteTurn.LEFT, r.turn)
    }

    @Test
    fun turnBetween_阈值分级(): Unit {
        assertEquals(RouteTurn.STRAIGHT, RouteGeometry.turnBetween(0.0, 10.0))
        assertEquals(RouteTurn.SLIGHT_RIGHT, RouteGeometry.turnBetween(0.0, 40.0))
        assertEquals(RouteTurn.SLIGHT_LEFT, RouteGeometry.turnBetween(0.0, 320.0))
        assertEquals(RouteTurn.RIGHT, RouteGeometry.turnBetween(0.0, 90.0))
        assertEquals(RouteTurn.LEFT, RouteGeometry.turnBetween(0.0, 270.0))
        assertEquals(RouteTurn.SHARP_RIGHT, RouteGeometry.turnBetween(0.0, 140.0))
        assertEquals(RouteTurn.UTURN, RouteGeometry.turnBetween(0.0, 180.0))
    }

    // ---- 偏航 ----

    @Test
    fun 偏离路线_超阈值判为偏航(): Unit {
        val f = RouteFollower(straight)
        // 正北偏 0.0005° ≈ 55 m
        val r = requireNotNull(f.update(LatLngValue(0.0005, 0.005))) { "偏离路线时仍应给出读数" }
        assertTrue("应判为偏航", r.offRoute)
        assertTrue("横向偏离应≈55 m，实际=${r.lateralOffsetM}", r.lateralOffsetM in 45.0..65.0)
    }

    // ---- 累计已走（含折返）----

    @Test
    fun 已走_前进后折返也计入(): Unit {
        val f = RouteFollower(straight)
        f.update(LatLngValue(0.0, 0.0))
        val r1 = requireNotNull(f.update(LatLngValue(0.0, 0.0009))) { "前进后应给出读数" } // 前进 ≈ 100 m
        assertTrue("前进后应≈100 m，实际=${r1.alongRouteM}", r1.alongRouteM in 95.0..105.0)
        val r2 = requireNotNull(f.update(LatLngValue(0.0, 0.00036))) { "折返后应给出读数" } // 退回 ≈ 60 m
        assertTrue("折返后应≈160 m，实际=${r2.alongRouteM}", r2.alongRouteM in 150.0..175.0)
    }

    @Test
    fun 已走_抖动小于1米不计(): Unit {
        val f = RouteFollower(straight)
        f.update(LatLngValue(0.0, 0.005))
        // 抖动 ≈ 0.3 m（0.0000027° 经度）
        val r = requireNotNull(f.update(LatLngValue(0.0, 0.0050000027))) { "抖动后仍应给出读数" }
        assertEquals(0.0, r.alongRouteM, 1e-9)
    }

    // ---- 边界 ----

    @Test
    fun 点数不足_返回null(): Unit {
        assertNull(RouteFollower(emptyList()).update(LatLngValue(0.0, 0.0)))
        assertNull(RouteFollower(listOf(LatLngValue(0.0, 0.0))).update(LatLngValue(0.0, 0.0)))
    }

    @Test
    fun pointAt_超界钳制到端点(): Unit {
        assertEquals(straight.first(), RouteGeometry.pointAt(straight, -100.0))
        assertEquals(straight.last(), RouteGeometry.pointAt(straight, 99_999.0))
        // 中点 ≈ (0, 0.005)
        val mid = RouteGeometry.pointAt(straight, 556.6)
        assertEquals(0.005, mid.longitude, 0.0005)
    }

    @Test
    fun distanceAt_顶点累计长度(): Unit {
        assertEquals(0.0, RouteGeometry.distanceAt(straight, 0), 1e-9)
        assertEquals(1113.2, RouteGeometry.distanceAt(straight, 1), 2.0)
        // 越界钳制
        assertEquals(1113.2, RouteGeometry.distanceAt(straight, 99), 2.0)
    }
}