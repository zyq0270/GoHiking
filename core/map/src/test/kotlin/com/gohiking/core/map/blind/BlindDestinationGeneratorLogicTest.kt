// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.map.blind

import com.gohiking.core.common.result.GhError
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.model.BlindMoveMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BlindDestinationGenerator 的可测判定逻辑（纯函数，不依赖高德 SDK / Context）。
 * 覆盖：mode 真正参与生成、POI 兜底触发、失败可读、可达性口径 ≤1.8。
 */
class BlindDestinationGeneratorLogicTest {

    private val midRange: IntRange = 1200..3000

    // ---- mode 真正参与生成 ----

    @Test
    fun WALK保持原区间与原种子(): Unit {
        val p = blindSamplingParams(midRange, BlindMoveMode.WALK, 12345L)
        assertEquals(midRange, p.distanceRangeM)
        assertTrue("WALK 应保持原种子", p.seed == 12345L)
    }

    @Test
    fun BIKE距离区间放大且上限不超过6000(): Unit {
        val longRange: IntRange = 3000..6000
        val p = blindSamplingParams(longRange, BlindMoveMode.BIKE, 999L)
        assertTrue("3000×1.5=4500", p.distanceRangeM.first == 4500)
        assertTrue("9000 应被 clamp 到 6000", p.distanceRangeM.last == BIKE_MAX_DISTANCE_M)
        assertTrue("上限不得超过 ${BIKE_MAX_DISTANCE_M}m", p.distanceRangeM.last <= BIKE_MAX_DISTANCE_M)
        assertTrue("区间必须合法（first ≤ last）", p.distanceRangeM.first <= p.distanceRangeM.last)
    }

    @Test
    fun 同种子下WALK与BIKE采样参数不同(): Unit {
        val walk = blindSamplingParams(midRange, BlindMoveMode.WALK, 42L)
        val bike = blindSamplingParams(midRange, BlindMoveMode.BIKE, 42L)
        assertTrue("距离区间必须不同", walk.distanceRangeM != bike.distanceRangeM)
        assertTrue("采样种子必须不同", walk.seed != bike.seed)
    }

    // ---- 可达性口径（路径 / 直线 ≤ 1.8、点数 ≥ 2）----

    @Test
    fun 可达性口径_路径直线比不超过1_8(): Unit {
        assertTrue(isReachable(pathPointsCount = 3, pathDistanceM = 1800f, straightDistanceM = 1000.0))
        assertFalse(isReachable(pathPointsCount = 3, pathDistanceM = 1801f, straightDistanceM = 1000.0))
    }

    @Test
    fun 可达性口径_点数少于2视为不可达(): Unit {
        assertFalse(isReachable(pathPointsCount = 1, pathDistanceM = 100f, straightDistanceM = 100.0))
    }

    // ---- POI 兜底触发 ----

    @Test
    fun 全部尝试失败触发POI兜底(): Unit {
        assertTrue(shouldFallbackToPoi(List(BlindDestinationGenerator.MAX_ATTEMPTS) { false }))
    }

    @Test
    fun 有候选可达则不触发POI兜底(): Unit {
        val results = MutableList(BlindDestinationGenerator.MAX_ATTEMPTS) { false }
        results[3] = true
        assertFalse(shouldFallbackToPoi(results))
    }

    // ---- 失败可读 ----

    @Test
    fun 失败可读_返回Network中性code而非中文硬编码(): Unit {
        val r = blindNoDestinationResult()
        assertTrue(r is GhResult.Err)
        val err = (r as GhResult.Err).error
        assertTrue(err is GhError.Network)
        val reason = (err as GhError.Network).reason
        assertEquals(ERR_BLIND_NO_DESTINATION, reason)
        assertTrue("不得硬编码中文文案：$reason", reason.all { it.code < 128 })
        assertTrue(reason.isNotBlank())
    }
}
