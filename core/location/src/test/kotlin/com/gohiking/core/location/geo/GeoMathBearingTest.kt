// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.location.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GeoMath 的方位角与目标点推算（盲步设计文档 §8.1）。
 *
 * 这两个函数是盲步方向箭头的数学基础：方位角算错 → 箭头指错方向；
 * 目标点推算算错 → 目标生成落在别处。全部用解析值断言，不依赖任何 SDK。
 */
class GeoMathBearingTest {

    @Test
    fun bearingDeg_目标在正东(): Unit {
        // (0,0) → (0,1)：目标在正东 → 方位角 90°
        assertEquals(90.0, GeoMath.bearingDeg(0.0, 0.0, 0.0, 1.0), 0.5)
    }

    @Test
    fun bearingDeg_目标在正北(): Unit {
        // (0,0) → (1,0)：目标在正北 → 方位角 0°
        assertEquals(0.0, GeoMath.bearingDeg(0.0, 0.0, 1.0, 0.0), 0.5)
    }

    @Test
    fun bearingDeg_目标在正南(): Unit {
        // (0,0) → (-1,0)：目标在正南 → 方位角 180°
        assertEquals(180.0, GeoMath.bearingDeg(0.0, 0.0, -1.0, 0.0), 0.5)
    }

    @Test
    fun bearingDeg_目标在正西(): Unit {
        // (0,0) → (0,-1)：目标在正西 → 方位角 270°
        assertEquals(270.0, GeoMath.bearingDeg(0.0, 0.0, 0.0, -1.0), 0.5)
    }

    @Test
    fun bearingDeg_目标在西南(): Unit {
        // (0,0) → (-1,-1)：目标在西南 → 方位角 225°
        assertEquals(225.0, GeoMath.bearingDeg(0.0, 0.0, -1.0, -1.0), 1.0)
    }

    @Test
    fun bearingDeg_同点(): Unit {
        assertEquals(0.0, GeoMath.bearingDeg(39.9, 116.4, 39.9, 116.4), 0.001)
    }

    @Test
    fun bearingDeg_实际坐标_目标在正北偏西(): Unit {
        // 北京天安门 → 奥森公园：纬度显著增大、经度略减小 → 方位角贴近正北（略偏西）
        val b = GeoMath.bearingDeg(39.9087, 116.3975, 40.0025, 116.3972)
        assertTrue("实际方位角应贴近正北（0 或 360 附近），实际=$b", b < 5.0 || b > 355.0)
    }

    @Test
    fun destinationPoint_往返一致(): Unit {
        val (qLat, qLng) = GeoMath.destinationPoint(39.9, 116.4, 45.0, 1000.0)
        // 从 Q 反算 P 的方位角应为 θ + 180°（相差 ≤ 1°）
        val back = GeoMath.bearingDeg(qLat, qLng, 39.9, 116.4)
        assertEquals(225.0, back, 1.0)
    }

    @Test
    fun destinationPoint_距离守恒(): Unit {
        val d = 1500.0
        val (qLat, qLng) = GeoMath.destinationPoint(39.9, 116.4, 123.0, d)
        val actual = GeoMath.distanceMeters(39.9, 116.4, qLat, qLng)
        // 相对误差 ≤ 0.5%
        assertTrue("距离应守恒：期望≈$d，实际=$actual", kotlin.math.abs(actual - d) / d <= 0.005)
    }

    @Test
    fun destinationPoint_正北(): Unit {
        // (39.9, 116.4) 沿 0° 走 1000 m → 纬度增加 ≈ 0.00899°
        val (lat, _) = GeoMath.destinationPoint(39.9, 116.4, 0.0, 1000.0)
        assertEquals(0.00899, lat - 39.9, 1e-4)
    }

    @Test
    fun normalizeBearingDeg_跨界(): Unit {
        // 10 - 350 = -340 → 归一到 +20（不能出现 -340）
        assertEquals(20.0, GeoMath.normalizeBearingDeg(10.0 - 350.0), 1e-6)
        assertEquals(-20.0, GeoMath.normalizeBearingDeg(350.0 - 10.0), 1e-6)
    }
}
