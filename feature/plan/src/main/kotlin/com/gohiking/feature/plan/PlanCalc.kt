package com.gohiking.feature.plan

import kotlin.math.cos
import kotlin.math.hypot

/**
 * feature:plan 的纯计算函数集（F-PLAN-10~16 / 45 / 47 相关）。
 * 刻意不依赖 Android / 高德 / Room / Compose：UI 与 ViewModel 只负责把领域对象转成
 * 这里的入参，再由这里给出可判定、可 JVM 单测的结果。文案一律由调用方走 stringResource。
 */

// ── 1. 候选标签映射（F-PLAN-10~16）───────────────────────────────────────

/** 候选排序用的最小信息（distanceM 米；ascentM 为 DEM 估算，不可用时为 null）。 */
data class CandidateRankInfo(
    val distanceM: Double,
    val ascentM: Double?,
)

/** 语义标签：调用方用 when 映射到 plan_candidate_best/shortest/gentle/alt 资源键。 */
enum class CandidateTag { BEST, SHORTEST, GENTLE, ALT }

/**
 * 按候选数与距离/爬升排序打标（纯函数，便于单测）：
 * - 首条（高德默认排序）= 最优 BEST；
 * - 其余里距离最短 = SHORTEST；
 * - 剩下里爬升已知且最低 = GENTLE（爬升不可用不打缓坡标签）；
 * - 其余 = ALT。
 * 返回与输入等长、按下标一一对应的标签序列。
 */
fun assignCandidateTags(items: List<CandidateRankInfo>): List<CandidateTag> {
    val n = items.size
    if (n == 0) return emptyList()
    val tags = MutableList(n) { CandidateTag.ALT }
    tags[0] = CandidateTag.BEST
    if (n > 1) {
        val assigned = BooleanArray(n).also { it[0] = true }
        (1 until n).minByOrNull { items[it].distanceM }?.let {
            tags[it] = CandidateTag.SHORTEST
            assigned[it] = true
        }
        (1 until n).filter { !assigned[it] && items[it].ascentM != null }
            .minByOrNull { items[it].ascentM ?: Double.MAX_VALUE }?.let {
                tags[it] = CandidateTag.GENTLE
                assigned[it] = true
            }
        (1 until n).filter { !assigned[it] }.forEach { tags[it] = CandidateTag.ALT }
    }
    return tags
}

// ── 2. 缩略图包围盒归一化（F-PLAN 假数据清零）────────────────────────────

/** 归一化后的画布坐标（单位与传入 width/height 一致，通常为 px）。 */
data class NormPoint(val x: Float, val y: Float)

/**
 * 多条折线按**统一包围盒**归一化到 [pad, width-pad] × [pad, height-pad]；
 * y 轴翻转（纬度越大越靠上）。入参每项是 (lng, lat) 序列。
 * 无点 / 画布非正 / 全部点重合时返回与 lines 等长的空列表（不编造曲线）。
 */
fun normalizePolylines(
    lines: List<List<Pair<Double, Double>>>,
    width: Float,
    height: Float,
    pad: Float = 0.08f,
): List<List<NormPoint>> {
    val all = lines.flatten()
    if (all.isEmpty() || width <= 0f || height <= 0f) return lines.map { emptyList() }
    var minLng = Double.POSITIVE_INFINITY
    var maxLng = Double.NEGATIVE_INFINITY
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    for ((lng, lat) in all) {
        if (lng < minLng) minLng = lng
        if (lng > maxLng) maxLng = lng
        if (lat < minLat) minLat = lat
        if (lat > maxLat) maxLat = lat
    }
    // 全部点重合：无法定包围盒，返回空，不画假示意曲线
    if (maxLng - minLng < 1e-9 && maxLat - minLat < 1e-9) return lines.map { emptyList() }
    val spanLng = (maxLng - minLng).coerceAtLeast(1e-9)
    val spanLat = (maxLat - minLat).coerceAtLeast(1e-9)
    val usableW = (width - 2 * pad).coerceAtLeast(0f)
    val usableH = (height - 2 * pad).coerceAtLeast(0f)
    return lines.map { line ->
        line.map { (lng, lat) ->
            val nx = pad + ((lng - minLng) / spanLng * usableW).toFloat()
            val ny = pad + ((1.0 - (lat - minLat) / spanLat) * usableH).toFloat()
            NormPoint(nx, ny)
        }
    }
}

// ── 3. 预计耗时求和（F-PLAN 假数据清零）──────────────────────────────────

/**
 * 各段预计耗时（秒）求和。列表为空、或任一段耗时未知(null) → null
 * （算不出显示「—」/ plan_est_unknown，绝不把未知当 0 编造）。
 */
fun sumDurationSec(legDurationSec: List<Long?>): Long? {
    if (legDurationSec.isEmpty()) return null
    if (legDurationSec.any { it == null }) return null
    return legDurationSec.sumOf { it ?: 0L }
}

// ── 4. 计划来源判定（F-PLAN 假数据清零，实体注释口径 AUTO/MANUAL/MIXED）──

/** 智能推荐成功=AUTO、手动打点=MANUAL、两者兼有=MIXED；纯选点兜底=MANUAL。 */
fun sourceOf(usedAuto: Boolean, usedManual: Boolean): String = when {
    usedAuto && usedManual -> "MIXED"
    usedAuto -> "AUTO"
    else -> "MANUAL"
}

// ── 5. 偏航阈值（F-PLAN-45）─────────────────────────────────────────────

object OffRouteCalc {
    /** 横向偏离阈值：> 200m 显示 plan_off_route（PRD 6.2 口径）。 */
    const val THRESHOLD_M = 200.0

    /** 是否偏航（严格大于阈值）。 */
    fun isOffRoute(distanceM: Double, thresholdM: Double = THRESHOLD_M): Boolean =
        distanceM > thresholdM

    /**
     * 点到折线的最短距离（米，局部等距投影近似，足够 200m 判定）：
     * 以首点纬度把 (lng, lat) 投影到局部平面（x = Δlng·111320·cos(lat0), y = Δlat·110540），
     * 再求点到各线段的最近距离。折线为空返回 null（无计划线可判）。
     */
    fun crossTrackDistanceM(
        point: Pair<Double, Double>,
        polyline: List<Pair<Double, Double>>,
    ): Double? {
        if (polyline.isEmpty()) return null
        val kx = 111_320.0 * cos(Math.toRadians(polyline[0].second))
        val ky = 110_540.0
        fun xy(p: Pair<Double, Double>) = (p.first * kx) to (p.second * ky)
        val px = xy(point)
        if (polyline.size == 1) {
            val q = xy(polyline[0])
            return hypot(px.first - q.first, px.second - q.second)
        }
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until polyline.size - 1) {
            val a = xy(polyline[i])
            val b = xy(polyline[i + 1])
            val dx = b.first - a.first
            val dy = b.second - a.second
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0
            else (((px.first - a.first) * dx + (px.second - a.second) * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(px.first - (a.first + t * dx), px.second - (a.second + t * dy))
            if (d < best) best = d
        }
        return best
    }
}
