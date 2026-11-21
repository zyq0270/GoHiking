// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.map.blind

import com.gohiking.core.model.LatLngValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盲步解算器单测（盲步设计文档 §8.1）。
 *
 * 全部是纯几何 / 纯函数，不依赖任何 SDK，可完整覆盖。
 */
class BlindTargetResolverTest {

    // ---- relativeBearingDeg（相对设备朝向的相对角）----

    @Test
    fun relativeBearingDeg_正前方(): Unit {
        val bearing = requireNotNull(BlindTargetResolver.relativeBearingDeg(30.0, 30.0)) { "同向时应有相对角" }
        assertEquals(0.0, bearing, 1e-6)
    }

    @Test
    fun relativeBearingDeg_右侧(): Unit {
        // 目标在北偏东 30°，设备朝正北 → 目标在右侧 30°
        val bearing = requireNotNull(BlindTargetResolver.relativeBearingDeg(30.0, 0.0)) { "右侧目标应有相对角" }
        assertEquals(30.0, bearing, 1e-6)
    }

    @Test
    fun relativeBearingDeg_左侧(): Unit {
        val bearing = requireNotNull(BlindTargetResolver.relativeBearingDeg(30.0, 60.0)) { "左侧目标应有相对角" }
        assertEquals(-30.0, bearing, 1e-6)
    }

    @Test
    fun relativeBearingDeg_跨界(): Unit {
        // 目标 10°、设备朝 350° → 相对角 +20°（不能出现 -340°）
        val bearing = requireNotNull(BlindTargetResolver.relativeBearingDeg(10.0, 350.0)) { "跨界时应有相对角" }
        assertEquals(20.0, bearing, 1e-6)
    }

    @Test
    fun relativeBearingDeg_无罗盘(): Unit {
        // heading=null → 返回 null（**不返回 0**：0 会被当成「目标在正前方」而给出错误指引）
        assertNull(BlindTargetResolver.relativeBearingDeg(30.0, null))
    }

    // ---- isArrived（到达判定）----

    @Test
    fun isArrived_圈内但精度更好未到达(): Unit {
        // 距离 15 m、精度 8 m → 阈值收紧到 8 m → 未到达
        assertTrue(!BlindTargetResolver.isArrived(15.0, 8.0))
    }

    @Test
    fun isArrived_圈内精度差(): Unit {
        // 距离 15 m、精度 50 m → 阈值 20 m → 到达
        assertTrue(BlindTargetResolver.isArrived(15.0, 50.0))
    }

    @Test
    fun isArrived_圈外(): Unit {
        // 距离 30 m、精度 10 m → 阈值 10 m → 未到达
        assertTrue(!BlindTargetResolver.isArrived(30.0, 10.0))
    }

    @Test
    fun isArrived_精度差不放大阈值(): Unit {
        // 精度极差（100 m）也不放大到 100 m —— 否则还没到就揭晓
        assertTrue(!BlindTargetResolver.isArrived(30.0, 100.0))
    }

    // ---- 距离与绝对方位角 ----

    @Test
    fun remainingDistanceM_与GeoMath一致(): Unit {
        val d = BlindTargetResolver.remainingDistanceM(39.9, 116.4, 39.91, 116.4)
        // 0.01° 纬度 ≈ 1112 m
        assertTrue("距离应约 1112 m，实际=$d", d in 1100.0..1125.0)
    }

    @Test
    fun absoluteBearingDeg_正北为0(): Unit {
        assertEquals(0.0, BlindTargetResolver.absoluteBearingDeg(39.9, 116.4, 39.91, 116.4), 0.5)
    }

    // ---- projectOnPath（折线投影）----

    @Test
    fun projectOnPath_直线段中部(): Unit {
        // 沿赤道走 1000 m 的折线；当前点在正中
        val path = listOf(
            LatLngValue(0.0, 0.0),
            LatLngValue(0.0, 0.01),
        )
        val p = BlindTargetResolver.projectOnPath(LatLngValue(0.0, 0.005), path)
        assertNotNull(p)
        // 到终点约 556 m
        val proj = requireNotNull(p) { "直线段中部应能投影到折线" }
        assertTrue("剩余长度应约 556 m，实际=${proj.remainingM}", proj.remainingM in 540.0..575.0)
        assertTrue("横向偏离应≈0，实际=${p.lateralOffsetM}", p.lateralOffsetM < 1.0)
    }

    @Test
    fun projectOnPath_垂直偏离(): Unit {
        val path = listOf(
            LatLngValue(0.0, 0.0),
            LatLngValue(0.0, 0.01),
        )
        // 正北偏 0.0003° ≈ 33 m
        val p = BlindTargetResolver.projectOnPath(LatLngValue(0.0003, 0.005), path)
        assertNotNull(p)
        val proj = requireNotNull(p) { "垂直偏离时仍应能投影到折线" }
        assertTrue("横向偏离应≈33 m，实际=${proj.lateralOffsetM}", proj.lateralOffsetM in 25.0..40.0)
        // 剩余长度不变（与直线段中部相同）
        assertTrue(proj.remainingM in 540.0..575.0)
    }

    @Test
    fun projectOnPath_超界截断到端点(): Unit {
        val path = listOf(
            LatLngValue(0.0, 0.0),
            LatLngValue(0.0, 0.01),
        )
        // 在折线延长线之外（起点之前）
        val p = BlindTargetResolver.projectOnPath(LatLngValue(0.0, -0.005), path)
        assertNotNull(p)
        val proj = requireNotNull(p) { "延长线上也应能投影到折线" }
        assertEquals(0, proj.segmentIndex)
        // 参数截断到端点 → 剩余长度为整条折线长度
        assertTrue("剩余长度应≈1113 m，实际=${proj.remainingM}", proj.remainingM in 1090.0..1130.0)
    }

    @Test
    fun projectOnPath_点数不足返回null(): Unit {
        assertNull(BlindTargetResolver.projectOnPath(LatLngValue(0.0, 0.0), emptyList()))
        assertNull(BlindTargetResolver.projectOnPath(LatLngValue(0.0, 0.0), listOf(LatLngValue(0.0, 0.0))))
    }

    // ---- dailySeed（每日种子）----

    @Test
    fun dailySeed_同日同址同序号(): Unit {
        val a = BlindTargetResolver.dailySeed(39.9, 116.4, 20_000L, 0)
        val b = BlindTargetResolver.dailySeed(39.9, 116.4, 20_000L, 0)
        assertEquals(a, b)
    }

    @Test
    fun dailySeed_序号不同(): Unit {
        val a = BlindTargetResolver.dailySeed(39.9, 116.4, 20_000L, 0)
        val b = BlindTargetResolver.dailySeed(39.9, 116.4, 20_000L, 1)
        assertNotEquals(a, b)
    }

    @Test
    fun dailySeed_跨日不同(): Unit {
        val a = BlindTargetResolver.dailySeed(39.9, 116.4, 20_000L, 0)
        val b = BlindTargetResolver.dailySeed(39.9, 116.4, 20_001L, 0)
        assertNotEquals(a, b)
    }

    @Test
    fun dailySeed_跨位置分块不同(): Unit {
        // 约 1.1 km 见方的分块 → 跨块种子不同
        val a = BlindTargetResolver.dailySeed(39.90, 116.40, 20_000L, 0)
        val b = BlindTargetResolver.dailySeed(39.92, 116.40, 20_000L, 0)
        assertNotEquals(a, b)
    }
}
