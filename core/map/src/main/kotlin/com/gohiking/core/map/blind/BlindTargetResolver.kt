package com.gohiking.core.map.blind

import com.gohiking.core.location.geo.GeoMath
import com.gohiking.core.model.LatLngValue
import kotlin.math.cos

/**
 * 盲步方向与距离解算（盲步 F-BLIND-05/06/10）。
 *
 * 纯几何 + 纯函数，**不依赖任何 SDK**，可完整单测。
 */
object BlindTargetResolver {

    /** 到达基础半径（米；盲步 F-BLIND-10） */
    const val ARRIVE_RADIUS_M = 20.0

    /** 定位精度优于该值时按实际精度收紧阈值（米） */
    const val ARRIVE_MIN_RADIUS_M = 10.0

    /**
     * 到目标的直线剩余距离（米）。
     */
    fun remainingDistanceM(
        currentLat: Double,
        currentLng: Double,
        targetLat: Double,
        targetLng: Double,
    ): Double = GeoMath.distanceMeters(currentLat, currentLng, targetLat, targetLng)

    /**
     * 目标相对**正北**的方位角（度，0–360）。
     */
    fun absoluteBearingDeg(
        currentLat: Double,
        currentLng: Double,
        targetLat: Double,
        targetLng: Double,
    ): Double = GeoMath.bearingDeg(currentLat, currentLng, targetLat, targetLng)

    /**
     * 目标相对**设备朝向**的角度（度，-180 ~ +180，0 = 正前方，+ = 顺时针向右）。
     *
     * @param deviceHeadingDeg 设备罗盘朝向（正北为 0，顺时针增大）；null → 无法算相对角
     * @return null 表示罗盘不可用，调用方应降级为绝对方位角
     */
    fun relativeBearingDeg(
        absoluteBearingDeg: Double,
        deviceHeadingDeg: Double?,
    ): Double? {
        if (deviceHeadingDeg == null) return null
        return GeoMath.normalizeBearingDeg(absoluteBearingDeg - deviceHeadingDeg)
    }

    /**
     * 到达判定。
     *
     * 阈值规则：基础半径 [ARRIVE_RADIUS_M]；**定位精度比阈值还小时收紧到实际精度**。
     * 精度差（> 20 m）时**不放大**阈值 —— 放大只会导致还没到就揭晓，
     * 且揭晓地点与实际位置严重不符。收紧是唯一安全的选择。
     */
    fun isArrived(remainingDistanceM: Double, accuracyM: Double): Boolean {
        val threshold = if (accuracyM < ARRIVE_MIN_RADIUS_M) {
            accuracyM
        } else {
            ARRIVE_RADIUS_M
        }
        return remainingDistanceM <= threshold
    }

    /**
     * 当前点到规划折线的投影结果。
     */
    data class PathProjection(
        /** 投影所在线段的序号 */
        val segmentIndex: Int,
        /** 投影点（折线上的点） */
        val pointOnPath: LatLngValue,
        /** 沿折线到终点的剩余长度（米） */
        val remainingM: Double,
        /** 当前位置到折线的横向偏离（米） */
        val lateralOffsetM: Double,
    )

    /**
     * 把当前点投影到规划折线上，求沿路径的剩余长度与横向偏离。
     *
     * 纯几何（局部等距投影，与 `PolylineSimplifier` 的近似口径一致）：
     * 以折线首点为原点建局部平面 → 逐段求垂足（参数 t 截断到 [0,1]）→ 取垂足距离最小的段。
     *
     * @return 折线为空或点数 < 2 时返回 null
     */
    fun projectOnPath(
        current: LatLngValue,
        path: List<LatLngValue>,
    ): PathProjection? {
        if (path.size < 2) return null
        val lat0 = Math.toRadians(path.first().latitude)
        val kx = 111_320.0 * cos(lat0) // 每度经度的米数（局部近似）
        val ky = 110_540.0 // 每度纬度的米数

        // 局部平面坐标（以首点为原点）
        val px = DoubleArray(path.size) { (path[it].longitude - path.first().longitude) * kx }
        val py = DoubleArray(path.size) { (path[it].latitude - path.first().latitude) * ky }
        val cx = (current.longitude - path.first().longitude) * kx
        val cy = (current.latitude - path.first().latitude) * ky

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
            latitude = path.first().latitude + projY / ky,
            longitude = path.first().longitude + projX / kx,
        )

        // 剩余长度 = 投影点到本段终点的长度 + 其后所有段的长度
        var remaining = 0.0
        for (i in bestIndex until path.size - 1) {
            val sx = px[i]; val sy = py[i]
            val ex = px[i + 1]; val ey = py[i + 1]
            val segLen = kotlin.math.hypot(ex - sx, ey - sy)
            if (i == bestIndex) {
                remaining += segLen * (1 - bestT)
            } else {
                remaining += segLen
            }
        }

        return PathProjection(
            segmentIndex = bestIndex,
            pointOnPath = projected,
            remainingM = remaining,
            lateralOffsetM = kotlin.math.sqrt(bestDist2),
        )
    }

    /**
     * 每日种子（盲步设计文档 §5.2）：日期 + 位置分块 + 用户操作序号。
     *
     * - 同一天、同一位置分块、同一序号 → 同一种子 → 目标完全相同
     * - 位置分块约 1.1 km 见方 → 同一街区当天重复进入得到同一目标
     * - 序号 +1（「再走一个」）→ 得到新目标
     */
    fun dailySeed(originLat: Double, originLng: Double, epochDay: Long, index: Int): Long {
        val latCell = kotlin.math.floor(originLat / 0.01).toLong()
        val lngCell = kotlin.math.floor(originLng / 0.01).toLong()
        var h = epochDay * 31 + latCell * 1000 + lngCell
        h = h * 31 + index
        return h
    }
}
