package com.gohiking.core.location.geo

import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.RouteTurn
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 规划折线的纯几何（盲步 F-BLIND-05 增补：沿路线导航）。
 *
 * 全部是纯函数，不依赖任何 SDK / 不持有状态，可完整单测。
 * 局部等距近似与 `PolylineSimplifier` / `BlindTargetResolver` 的既有口径一致
 * （`kx = 111320 * cos(lat0)`、`ky = 110540`）——城市尺度误差远小于定位噪声。
 */
object RouteGeometry {

    /** |转角| 小于该值视为直行（度） */
    const val STRAIGHT_MAX_DEG = 25.0

    /** |转角| 小于该值视为微转（度） */
    const val SLIGHT_MAX_DEG = 50.0

    /** |转角| 小于该值视为正常转弯（度） */
    const val NORMAL_MAX_DEG = 125.0

    /** |转角| 小于该值视为急转（度），再大就是掉头 */
    const val SHARP_MAX_DEG = 160.0

    /** 判转向时前后各取 20 m 的走向，抑制密集折线的抖动（米） */
    const val TURN_WINDOW_M = 20.0

    /** 判转向最多向前扫描的顶点数 */
    const val MAX_TURN_SCAN = 40

    /** 当前点到折线的投影结果 */
    data class Projection(
        val segmentIndex: Int,
        val pointOnPath: LatLngValue,
        /** 沿折线到终点的剩余长度（米） */
        val remainingM: Double,
        /** 当前位置到折线的横向偏离（米） */
        val lateralOffsetM: Double,
        /** 投影点沿折线的累计长度（米） */
        val distanceFromStartM: Double,
    )

    /**
     * 把当前点投影到折线。null = 折线点数 < 2。
     *
     * 局部等距近似（与仓库既有 PolylineSimplifier 口径一致）：
     * 以折线首点为原点建局部平面 → 逐段求垂足（参数 t 截断到 [0,1]）→ 取垂足距离最小的段。
     */
    fun project(current: LatLngValue, path: List<LatLngValue>): Projection? {
        if (path.size < 2) return null
        val origin = path.first()
        val lat0 = Math.toRadians(origin.latitude)
        val kx = 111_320.0 * cos(lat0) // 每度经度的米数（局部近似）
        val ky = 110_540.0 // 每度纬度的米数

        // 局部平面坐标（以首点为原点）
        val px = DoubleArray(path.size) { (path[it].longitude - origin.longitude) * kx }
        val py = DoubleArray(path.size) { (path[it].latitude - origin.latitude) * ky }
        val cx = (current.longitude - origin.longitude) * kx
        val cy = (current.latitude - origin.latitude) * ky

        // 各段长度（平面近似；同一套近似 → 与投影口径自洽）
        val segLen = DoubleArray(path.size - 1) { hypot(px[it + 1] - px[it], py[it + 1] - py[it]) }

        var bestIndex = 0
        var bestT = 0.0
        var bestDist2 = Double.MAX_VALUE
        for (i in 0 until path.size - 1) {
            val ax = px[i]; val ay = py[i]
            val bx = px[i + 1]; val by = py[i + 1]
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) {
                0.0
            } else {
                (((cx - ax) * dx + (cy - ay) * dy) / len2).coerceIn(0.0, 1.0)
            }
            val ex = cx - (ax + t * dx)
            val ey = cy - (ay + t * dy)
            val d2 = ex * ex + ey * ey
            if (d2 < bestDist2) {
                bestDist2 = d2
                bestIndex = i
                bestT = t
            }
        }

        // 投影点（转回经纬度）
        val ax = px[bestIndex]; val ay = py[bestIndex]
        val bx = px[bestIndex + 1]; val by = py[bestIndex + 1]
        val projX = ax + bestT * (bx - ax)
        val projY = ay + bestT * (by - ay)
        val projected = LatLngValue(
            latitude = origin.latitude + projY / ky,
            longitude = origin.longitude + projX / kx,
        )

        // 剩余长度 = 投影点到本段终点的长度 + 其后所有段的长度
        var remaining = segLen[bestIndex] * (1 - bestT)
        for (i in bestIndex + 1 until path.size - 1) remaining += segLen[i]

        // 已走长度 = 本段之前的段长之和 + 本段占比
        var before = 0.0
        for (i in 0 until bestIndex) before += segLen[i]

        return Projection(
            segmentIndex = bestIndex,
            pointOnPath = projected,
            remainingM = remaining,
            lateralOffsetM = sqrt(bestDist2),
            distanceFromStartM = before + bestT * segLen[bestIndex],
        )
    }

    /**
     * 折线上累计长度 [sM] 处的点；[sM] 超界时钳制到首/末点。
     * 空折线返回 (0, 0)（调用方应先用点数判断，此分支只为不抛异常）。
     */
    fun pointAt(path: List<LatLngValue>, sM: Double): LatLngValue {
        if (path.isEmpty()) return LatLngValue(0.0, 0.0)
        if (path.size == 1 || sM <= 0.0) return path.first()
        val origin = path.first()
        val lat0 = Math.toRadians(origin.latitude)
        val kx = 111_320.0 * cos(lat0)
        val ky = 110_540.0
        val px = DoubleArray(path.size) { (path[it].longitude - origin.longitude) * kx }
        val py = DoubleArray(path.size) { (path[it].latitude - origin.latitude) * ky }

        var acc = 0.0
        for (i in 0 until path.size - 1) {
            val segLen = hypot(px[i + 1] - px[i], py[i + 1] - py[i])
            if (segLen <= 0.0) continue
            if (sM <= acc + segLen) {
                val t = ((sM - acc) / segLen).coerceIn(0.0, 1.0)
                return LatLngValue(
                    latitude = path[i].latitude + (path[i + 1].latitude - path[i].latitude) * t,
                    longitude = path[i].longitude + (path[i + 1].longitude - path[i].longitude) * t,
                )
            }
            acc += segLen
        }
        return path.last()
    }

    /** 折线顶点 [index] 处的累计长度（index 越界时钳制到首/末顶点）。 */
    fun distanceAt(path: List<LatLngValue>, index: Int): Double {
        if (path.size < 2) return 0.0
        val i = index.coerceIn(0, path.size - 1)
        val origin = path.first()
        val lat0 = Math.toRadians(origin.latitude)
        val kx = 111_320.0 * cos(lat0)
        val ky = 110_540.0
        var acc = 0.0
        for (k in 0 until i) {
            val ax = (path[k].longitude - origin.longitude) * kx
            val ay = (path[k].latitude - origin.latitude) * ky
            val bx = (path[k + 1].longitude - origin.longitude) * kx
            val by = (path[k + 1].latitude - origin.latitude) * ky
            acc += hypot(bx - ax, by - ay)
        }
        return acc
    }

    /**
     * 由进入/离开方位角判定转向种类（delta 归一化到 ±180，正 = 顺时针 = 右转）。
     *
     * `GeoMath.normalizeBearingDeg` 在本仓实现里已返回 (-180, 180]，正好是所需语义。
     */
    fun turnBetween(inBearingDeg: Double, outBearingDeg: Double): RouteTurn {
        val delta = GeoMath.normalizeBearingDeg(outBearingDeg - inBearingDeg)
        val d = abs(delta)
        return when {
            d < STRAIGHT_MAX_DEG -> RouteTurn.STRAIGHT
            d < SLIGHT_MAX_DEG -> if (delta > 0) RouteTurn.SLIGHT_RIGHT else RouteTurn.SLIGHT_LEFT
            d < NORMAL_MAX_DEG -> if (delta > 0) RouteTurn.RIGHT else RouteTurn.LEFT
            d < SHARP_MAX_DEG -> if (delta > 0) RouteTurn.SHARP_RIGHT else RouteTurn.SHARP_LEFT
            else -> RouteTurn.UTURN
        }
    }

    data class TurnInfo(
        val index: Int,
        val point: LatLngValue,
        val turn: RouteTurn,
        val distanceFromStartM: Double,
    )

    /**
     * 从 [segmentIndex] 之后向前找**第一个真正的转弯**（跳过 STRAIGHT），最多扫 [MAX_TURN_SCAN] 个顶点。
     *
     * 判定用「顶点前 20 m → 顶点 → 顶点后 20 m」的走向差，避免密集折线上的锯齿被误判成转弯。
     * null = 前方没有转弯（一路直行到终点）。
     */
    fun nextTurn(path: List<LatLngValue>, segmentIndex: Int): TurnInfo? {
        if (path.size < 3) return null
        val lastVertex = path.size - 2 // 末点是终点，不作为转弯
        val from = maxOf(1, segmentIndex + 1)
        if (from > lastVertex) return null
        val to = minOf(lastVertex, from + MAX_TURN_SCAN)
        for (i in from..to) {
            val s = distanceAt(path, i)
            val before = pointAt(path, s - TURN_WINDOW_M)
            val after = pointAt(path, s + TURN_WINDOW_M)
            val inBearing = GeoMath.bearingDeg(
                before.latitude, before.longitude,
                path[i].latitude, path[i].longitude,
            )
            val outBearing = GeoMath.bearingDeg(
                path[i].latitude, path[i].longitude,
                after.latitude, after.longitude,
            )
            val turn = turnBetween(inBearing, outBearing)
            if (turn != RouteTurn.STRAIGHT) {
                return TurnInfo(index = i, point = path[i], turn = turn, distanceFromStartM = s)
            }
        }
        return null
    }
}