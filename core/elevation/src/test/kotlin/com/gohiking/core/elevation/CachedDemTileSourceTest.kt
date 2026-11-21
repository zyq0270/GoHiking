// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.elevation

import com.gohiking.core.common.result.GhResult
import com.gohiking.core.elevation.source.DemSample
import com.gohiking.core.elevation.source.ElevationInterpolator
import com.gohiking.core.location.crs.CoordinateConverter
import com.gohiking.core.model.Difficulty
import com.gohiking.core.model.LatLngValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 降级链第②层（本地缓存 IDW 插值）与 RouteMetrics UI 输出的纯 JVM 单测。
 * 不依赖 Android / Room：只测 [ElevationInterpolator] 纯函数与 [RouteEvaluator] 纯逻辑。
 */
class CachedDemTileSourceTest {

    private fun s(lat: Double, lng: Double, alt: Double) = DemSample(lat, lng, alt)

    // ---------- 插值正确值 ----------

    @Test
    fun interpolate_等距三点_返回加权均值(): Unit {
        // 三点距 (0,0) 都 ≈111.19m，IDW 权重相等 → 算术平均 (100+200+300)/3
        val samples = listOf(
            s(-0.001, 0.0, 100.0),
            s(0.001, 0.0, 200.0),
            s(0.0, 0.001, 300.0),
        )
        val v = ElevationInterpolator.interpolate(samples, 0.0, 0.0)
        assertNotNull(v)
        val value = requireNotNull(v) { "等距三点插值不应返回 null" }
        assertEquals(200.0, value, 0.5)
    }

    @Test
    fun interpolate_近点权重更高(): Unit {
        val samples = listOf(
            s(0.0005, 0.0, 100.0), // ≈55m（近）
            s(0.002, 0.0, 200.0),  // ≈222m
            s(0.0, 0.002, 300.0),  // ≈222m
        )
        val v = ElevationInterpolator.interpolate(samples, 0.0, 0.0)
        assertNotNull(v)
        val value = requireNotNull(v) { "近点权重插值不应返回 null" }
        assertTrue("应偏向近点 100：value=$value", value in 100.0..150.0)
        assertTrue("严格小于简单均值 200：value=$value", value < 200.0)
    }

    // ---------- 样本不足 / 重复点 / 半径 ----------

    @Test
    fun interpolate_不同坐标少于三_返回null(): Unit {
        val samples = listOf(s(0.0005, 0.0, 100.0), s(0.0, 0.0005, 200.0))
        assertNull(ElevationInterpolator.interpolate(samples, 0.0, 0.0)) // 绝不编造 / 沿用
    }

    @Test
    fun interpolate_重复坐标去重_不虚增样本返回null(): Unit {
        val samples = listOf(
            s(0.0005, 0.0, 100.0),
            s(0.0005, 0.0, 200.0),
            s(0.0005, 0.0, 300.0),
        )
        assertNull(ElevationInterpolator.interpolate(samples, 0.0, 0.0))
        assertEquals(
            ElevationInterpolator.REASON_INSUFFICIENT,
            ElevationInterpolator.failureReason(samples, 0.0, 0.0),
        )
    }

    @Test
    fun interpolate_超出半径样本被过滤_返回null(): Unit {
        val samples = listOf(
            s(0.005, 0.0, 100.0),  // ≈556m > 300m
            s(-0.005, 0.0, 200.0),
            s(0.0, 0.005, 300.0),
        )
        assertNull(ElevationInterpolator.interpolate(samples, 0.0, 0.0))
    }

    @Test
    fun failureReason_本地无缓存与样本不足(): Unit {
        assertEquals(
            ElevationInterpolator.REASON_NO_CACHE,
            ElevationInterpolator.failureReason(emptyList(), 0.0, 0.0),
        )
        assertEquals(
            ElevationInterpolator.REASON_INSUFFICIENT,
            ElevationInterpolator.failureReason(listOf(s(0.0005, 0.0, 100.0)), 0.0, 0.0),
        )
        val ok = listOf(s(-0.001, 0.0, 100.0), s(0.001, 0.0, 200.0), s(0.0, 0.001, 300.0))
        assertNull(ElevationInterpolator.failureReason(ok, 0.0, 0.0))
    }

    // ---------- 坐标系一致性（GCJ-02 ↔ WGS-84 不混算） ----------

    @Test
    fun 坐标系一致性_WGS84样本命中_GCJ02偏移样本不混入(): Unit {
        val lat = 30.0
        val lng = 120.0 // 中国境内，GCJ-02 偏移显著
        val wgs = listOf(
            s(lat - 0.0009, lng, 100.0),
            s(lat + 0.0009, lng, 200.0),
            s(lat, lng + 0.0009, 300.0),
        )
        assertNotNull(
            "样本与查询点同为 WGS-84 时应命中",
            ElevationInterpolator.interpolate(wgs, lat, lng),
        )

        // 把 WGS-84 样本错当 GCJ-02 值：偏移超过采样半径，会被半径过滤，不会被误当成同坐标系命中
        val shifted = wgs.map { sample ->
            val (gLa, gLn) = CoordinateConverter.wgs84ToGcj02(sample.lat, sample.lng)
            assertTrue(
                "GCJ-02 偏移应大于采样半径（用例前提）",
                RouteEvaluator.haversineM(
                    LatLngValue(sample.lat, sample.lng),
                    LatLngValue(gLa, gLn),
                ) > ElevationInterpolator.RADIUS_M,
            )
            s(gLa, gLn, sample.altitudeM)
        }
        assertNull(
            "不同坐标系（GCJ-02）样本不应混入 WGS-84 查询",
            ElevationInterpolator.interpolate(shifted, lat, lng),
        )
    }

    // ---------- maxAltitude / UI 别名 / 耗时 ----------

    @Test
    fun RouteMetrics_maxAltitude为采样峰值_且别名可访问() = runTest {
        val pts = (0 until 20).map { i -> LatLngValue(0.0, i * 0.001) }
        val fake: suspend (List<LatLngValue>) -> GhResult<List<Double?>> = { samples ->
            val mid = samples.size / 2
            GhResult.Ok(samples.mapIndexed { i, _ -> if (i == mid) 500.0 else 100.0 })
        }
        val m = RouteEvaluator.evaluate(pts, fake)
        assertTrue(m.elevationAvailable)
        val maxAlt = requireNotNull(m.maxAltitudeM) { "高程可用时最大海拔不应为 null" }
        val minAlt = requireNotNull(m.minAltitudeM) { "高程可用时最小海拔不应为 null" }
        assertEquals(500.0, maxAlt, 0.0) // 采样点最大值
        assertEquals(100.0, minAlt, 0.0)
        assertTrue("estimatedAscentM 与 ascentM 同源", m.ascentM == m.estimatedAscentM)
        assertEquals(m.estimatedDurationSec, m.durationSec)
        assertEquals((m.distanceM / (3.5 / 3.6)).toLong(), m.durationSec) // 距离 ÷ 3.5km/h
        assertNotNull("爬升可用时便捷难度非 null", m.difficulty)
    }

    // ---------- 难度边界（PRD 6.2.3 严格不等号） ----------

    @Test
    fun difficulty_严格不等号边界(): Unit {
        // 恰好 5km/300m 不满足 EASY → MODERATE；恰好 10km/800m → HARD；恰好 15km/1500m → CHALLENGING
        assertEquals(Difficulty.MODERATE, RouteEvaluator.difficultyOf(5_000.0, 300.0))
        assertEquals(Difficulty.HARD, RouteEvaluator.difficultyOf(10_000.0, 800.0))
        assertEquals(Difficulty.CHALLENGING, RouteEvaluator.difficultyOf(15_000.0, 1_500.0))
        assertEquals(Difficulty.EASY, RouteEvaluator.difficultyOf(4_999.9, 299.9))
    }
}
