package com.gohiking.core.location.geo

import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.RouteTurn
import kotlin.math.abs

/**
 * 一次路线跟随读数。
 *
 * **与定位质量无关**：只要拿到一个坐标就更新（盲步户外一段完整步行可能整段
 * `TrackSampler` 都判为 quality=1，用 quality 门控会让距离/轨迹/箭头同时失效）。
 */
data class RouteReading(
    val projected: LatLngValue,
    val segmentIndex: Int,
    val distanceFromStartM: Double,
    /** 沿路线累计已走（含折返，按 |Δs| 累加，抖动 < 1 m 不计） */
    val alongRouteM: Double,
    /** 沿路线剩余到终点 */
    val remainingM: Double,
    /** 偏离路线横向距离 */
    val lateralOffsetM: Double,
    /** lateralOffsetM > offRouteThresholdM */
    val offRoute: Boolean,
    /** 前方引导点（箭头指向它，而不是指向终点） */
    val lookahead: LatLngValue,
    /** 当前位置 → 引导点，正北 0..360 */
    val lookaheadBearingDeg: Double,
    /** 前方第一个转弯；无转弯 = STRAIGHT */
    val turn: RouteTurn,
    /** 到该转弯点还有多远（无转弯 = 0） */
    val distanceToTurnM: Double,
)

/**
 * 盲步沿规划路线的跟随器（盲步 F-BLIND-05 增补）。
 *
 * 纯逻辑、不依赖 SDK：把每个定位点投影到折线，产出「沿路线已走 / 剩余 / 横向偏离 /
 * 前方引导点与转向」。箭头指向**引导点**而非终点，因此箭头会跟着路拐弯。
 *
 * @param path 规划折线（GCJ-02，按行进方向）
 * @param lookaheadM 引导点取前方多远（米）
 * @param offRouteThresholdM 横向偏离超过该值判为偏航（米）
 * @param minProgressM 累计前进量的抖动下限（米；小于该值的变化不计入已走）
 */
class RouteFollower(
    private val path: List<LatLngValue>,
    private val lookaheadM: Double = 25.0,
    private val offRouteThresholdM: Double = 35.0,
    private val minProgressM: Double = 1.0,
) {

    /** 上一个投影点的沿折线累计长度（null = 还没有过有效读数） */
    private var prevS: Double? = null

    /** 沿路线累计已走（含折返） */
    private var walkedM: Double = 0.0

    /** @return null = 折线不足 2 点 */
    fun update(current: LatLngValue): RouteReading? {
        val p = RouteGeometry.project(current, path) ?: return null

        val prev = prevS
        if (prev != null) {
            val delta = abs(p.distanceFromStartM - prev)
            if (delta >= minProgressM) walkedM += delta
        }
        prevS = p.distanceFromStartM

        val ahead = RouteGeometry.pointAt(path, p.distanceFromStartM + lookaheadM)
        val turnInfo = RouteGeometry.nextTurn(path, p.segmentIndex)

        return RouteReading(
            projected = p.pointOnPath,
            segmentIndex = p.segmentIndex,
            distanceFromStartM = p.distanceFromStartM,
            alongRouteM = walkedM,
            remainingM = p.remainingM,
            lateralOffsetM = p.lateralOffsetM,
            offRoute = p.lateralOffsetM > offRouteThresholdM,
            lookahead = ahead,
            lookaheadBearingDeg = GeoMath.bearingDeg(
                current.latitude, current.longitude,
                ahead.latitude, ahead.longitude,
            ),
            turn = turnInfo?.turn ?: RouteTurn.STRAIGHT,
            distanceToTurnM = turnInfo?.let {
                (it.distanceFromStartM - p.distanceFromStartM).coerceAtLeast(0.0)
            } ?: 0.0,
        )
    }
}