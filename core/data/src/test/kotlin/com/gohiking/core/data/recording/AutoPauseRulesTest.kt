package com.gohiking.core.data.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-REC-10 自动暂停判据（PRD：连续 60 秒累计位移 < 5 m 且瞬时速度 < 0.5 m/s）。
 *
 * 这组用例锁的是「什么时候**不能**暂停」：
 * - 刚开始记录、窗口还没攒满 60 秒 → 不能暂停（那是「还没动」，不是「静止」）；
 * - 原地绕小圈（首尾距离≈0 但累计位移大）→ 不能暂停，否则每绕一圈就把轨迹截断一次；
 * - 正常徒步速度 → 不能暂停。
 */
class AutoPauseRulesTest {

    /** 1e-5 度纬度 ≈ 1.11 m，用固定点做位移构造，避免依赖随机 */
    private fun p(tsMs: Long, dLat: Double = 0.0, dLng: Double = 0.0) =
        RecordingRules.MotionPoint(tsMs, 30.0 + dLat, 120.0 + dLng)

    private fun stillWindow(nowMs: Long, stepMs: Long = 5_000L): List<RecordingRules.MotionPoint> {
        val points = mutableListOf<RecordingRules.MotionPoint>()
        var t = nowMs - RecordingRules.AUTO_PAUSE_WINDOW_MS
        while (t <= nowMs) {
            points += p(t)
            t += stepMs
        }
        return points
    }

    @Test
    fun `静止满 60 秒判定自动暂停`() {
        val now = 1_700_000_000_000L
        assertTrue(RecordingRules.shouldAutoPause(stillWindow(now), now))
    }

    @Test
    fun `窗口未攒满时不暂停`() {
        val now = 1_700_000_000_000L
        // 只有最近 30 秒的点
        val points = (0..6).map { p(now - 30_000L + it * 5_000L) }
        assertFalse(RecordingRules.shouldAutoPause(points, now))
    }

    @Test
    fun `正常徒步速度不暂停`() {
        val now = 1_700_000_000_000L
        // 60 秒走 ~80 m（约 1.3 m/s）
        val points = (0..12).map { i -> p(now - 60_000L + i * 5_000L, dLat = i * 6e-5) }
        assertFalse(RecordingRules.shouldAutoPause(points, now))
    }

    @Test
    fun `原地绕小圈（累计位移大但首尾相近）不暂停`() {
        val now = 1_700_000_000_000L
        // 四个方向来回绕，每段 ~11 m，累计 > 5 m
        val offsets = listOf(0.0 to 0.0, 1e-4 to 0.0, 1e-4 to 1e-4, 0.0 to 0.0, 1e-4 to 0.0)
        val points = offsets.mapIndexed { i, (dLat, dLng) ->
            p(now - 60_000L + i * 15_000L, dLat, dLng)
        }
        assertFalse(RecordingRules.shouldAutoPause(points, now))
    }

    @Test
    fun `点不足或时间差为零时不判定`() {
        val now = 1_700_000_000_000L
        assertFalse(RecordingRules.shouldAutoPause(emptyList(), now))
        assertFalse(RecordingRules.shouldAutoPause(listOf(p(now)), now))
        // 两个点同一时刻 → 速度算不出 → 不暂停
        assertFalse(RecordingRules.shouldAutoPause(listOf(p(now), p(now)), now))
    }

    @Test
    fun `自动恢复看位移阈值`() {
        // 静止锚点 → 移动 3 m：不恢复
        assertFalse(RecordingRules.shouldAutoResume(30.0, 120.0, 30.0 + 2.7e-5, 120.0))
        // 移动约 11 m：恢复
        assertTrue(RecordingRules.shouldAutoResume(30.0, 120.0, 30.0 + 1e-4, 120.0))
        // 阈值可调
        assertTrue(RecordingRules.shouldAutoResume(30.0, 120.0, 30.0 + 2.7e-5, 120.0, moveThresholdM = 2.0))
    }
}
