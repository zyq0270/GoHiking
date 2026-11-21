// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * feature:plan 纯计算函数的 JVM 单测（无 Android / 高德 / Room 依赖）：
 * 候选标签映射、缩略图归一化、耗时求和、source 判定、偏航阈值。
 */
class PlanCalcTest {

    // ── 1. 候选标签映射（F-PLAN-10~16）─────────────────────────────────────

    @Test
    fun `assignCandidateTags 三条候选按距离与爬升打标`() {
        val items = listOf(
            CandidateRankInfo(10_000.0, 500.0),  // 首条（默认排序）= BEST
            CandidateRankInfo(8_000.0, 900.0),   // 距离最短 = SHORTEST
            CandidateRankInfo(12_000.0, 200.0),  // 剩余里爬升最低 = GENTLE
        )
        assertEquals(
            listOf(CandidateTag.BEST, CandidateTag.SHORTEST, CandidateTag.GENTLE),
            assignCandidateTags(items),
        )
    }

    @Test
    fun `assignCandidateTags 四条候选剩余打 ALT`() {
        val items = listOf(
            CandidateRankInfo(10_000.0, 500.0), // BEST
            CandidateRankInfo(9_000.0, 400.0),  // 剩余里爬升最低 = GENTLE
            CandidateRankInfo(8_000.0, 300.0),  // 距离最短 = SHORTEST
            CandidateRankInfo(11_000.0, 800.0), // ALT
        )
        val tags = assignCandidateTags(items)
        assertEquals(CandidateTag.BEST, tags[0])
        assertEquals(CandidateTag.GENTLE, tags[1])
        assertEquals(CandidateTag.SHORTEST, tags[2])
        assertEquals(CandidateTag.ALT, tags[3])
    }

    @Test
    fun `assignCandidateTags 爬升未知不打缓坡且单条空列表正确`() {
        assertEquals(emptyList<CandidateTag>(), assignCandidateTags(emptyList()))
        assertEquals(
            listOf(CandidateTag.BEST),
            assignCandidateTags(listOf(CandidateRankInfo(1.0, null))),
        )
        val tags = assignCandidateTags(
            listOf(
                CandidateRankInfo(10_000.0, null),
                CandidateRankInfo(8_000.0, null),
                CandidateRankInfo(12_000.0, null),
            ),
        )
        assertEquals(CandidateTag.BEST, tags[0])
        assertEquals(CandidateTag.SHORTEST, tags[1])
        assertEquals(CandidateTag.ALT, tags[2]) // 爬升为 null → 不打 GENTLE
    }

    // ── 2. 缩略图包围盒归一化 ─────────────────────────────────────────────

    @Test
    fun `normalizePolylines 按包围盒归一化并翻转 y`() {
        val out = normalizePolylines(
            lines = listOf(listOf(0.0 to 0.0, 1.0 to 1.0)), // (lng, lat)
            width = 100f,
            height = 100f,
            pad = 0f,
        )
        assertEquals(1, out.size)
        assertEquals(2, out[0].size)
        assertEquals(0f, out[0][0].x, 1e-4f)   // lng 最小 → 左
        assertEquals(100f, out[0][0].y, 1e-4f) // lat 最小 → 底部（y 翻转）
        assertEquals(100f, out[0][1].x, 1e-4f)
        assertEquals(0f, out[0][1].y, 1e-4f)   // lat 最大 → 顶部
    }

    @Test
    fun `normalizePolylines 多线共享统一包围盒`() {
        val a = listOf(0.0 to 0.0, 2.0 to 2.0)
        val b = listOf(1.0 to 1.0, 2.0 to 0.0)
        val out = normalizePolylines(listOf(a, b), 100f, 100f, pad = 0f)
        assertEquals(2, out.size)
        assertEquals(50f, out[1][0].x, 1e-4f) // b 首点 lng=1 → 归一化 50
        assertEquals(50f, out[1][0].y, 1e-4f) // b 首点 lat=1 → 归一化 50
    }

    @Test
    fun `normalizePolylines 无点或全部重合不画假曲线`() {
        val empty = normalizePolylines(listOf(emptyList()), 100f, 100f)
        assertEquals(1, empty.size)
        assertTrue(empty[0].isEmpty())
        val same = normalizePolylines(listOf(listOf(1.0 to 1.0, 1.0 to 1.0)), 100f, 100f)
        assertTrue(same[0].isEmpty())
        assertTrue(normalizePolylines(listOf(listOf(0.0 to 0.0)), 0f, 100f)[0].isEmpty())
    }

    // ── 3. 耗时求和（F-PLAN 假数据清零）──────────────────────────────────

    @Test
    fun `sumDurationSec 正常求和`() {
        assertEquals(7_200L, sumDurationSec(listOf(3600L, 3600L)))
        assertEquals(60L, sumDurationSec(listOf(60L)))
    }

    @Test
    fun `sumDurationSec 空或含未知返回 null 不编造`() {
        assertNull(sumDurationSec(emptyList()))
        assertNull(sumDurationSec(listOf(3600L, null)))
        assertNull(sumDurationSec(listOf(null)))
    }

    // ── 4. source 判定（实体注释口径 AUTO/MANUAL/MIXED）──────────────────

    @Test
    fun `sourceOf 纯自动手动混合及兜底`() {
        assertEquals("AUTO", sourceOf(usedAuto = true, usedManual = false))
        assertEquals("MANUAL", sourceOf(usedAuto = false, usedManual = true))
        assertEquals("MIXED", sourceOf(usedAuto = true, usedManual = true))
        assertEquals("MANUAL", sourceOf(usedAuto = false, usedManual = false))
    }

    // ── 5. 偏航阈值（F-PLAN-45）─────────────────────────────────────────

    @Test
    fun `isOffRoute 严格大于 200m`() {
        assertFalse(OffRouteCalc.isOffRoute(199.9))
        assertFalse(OffRouteCalc.isOffRoute(200.0))
        assertTrue(OffRouteCalc.isOffRoute(200.1))
        assertEquals(200.0, OffRouteCalc.THRESHOLD_M, 1e-9)
    }

    @Test
    fun `crossTrackDistanceM 点到直线偏离与空折线`() {
        val line = listOf(0.0 to 0.0, 0.001 to 0.0) // 约 111m 的纬线段
        val d = OffRouteCalc.crossTrackDistanceM(0.0005 to 0.002, line) // 向北偏 0.002° ≈ 221m
        assertNotNull(d)
        val distance = requireNotNull(d) { "非空折线的横向偏离不应为 null" }
        assertTrue("偏离应约 221m，实际 $distance", distance > 200.0 && distance < 240.0)
        assertTrue(OffRouteCalc.isOffRoute(distance))
        assertNull(OffRouteCalc.crossTrackDistanceM(0.0 to 0.0, emptyList()))
    }

    @Test
    fun `crossTrackDistanceM 在线上时接近 0 不判偏航`() {
        val line = listOf(0.0 to 0.0, 0.001 to 0.0)
        val d = OffRouteCalc.crossTrackDistanceM(0.0005 to 0.0, line)
        assertNotNull(d)
        val distance = requireNotNull(d) { "非空折线的横向偏离不应为 null" }
        assertTrue(distance < 1.0)
        assertFalse(OffRouteCalc.isOffRoute(distance))
    }
}
