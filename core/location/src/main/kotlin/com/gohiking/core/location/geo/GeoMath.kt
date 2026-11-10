package com.gohiking.core.location.geo

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 距离与速度计算（DEV §4.2）。输入必须同坐标系；GCJ-02 差分距离误差实测 ≤ 1% */
object GeoMath {
    private const val EARTH_R = 6371008.8   // WGS-84 平均半径（米）

    /** Haversine。输入必须同坐标系 */
    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lng2 - lng1)
        val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * EARTH_R * asin(minOf(1.0, sqrt(h)))
    }

    /** 差分速度；优先用定位 SDK 返回的 speed，为 0 或缺失时才用本函数（DEV §4.2） */
    fun speedMps(distanceM: Double, durationMs: Long): Double =
        if (durationMs <= 0) 0.0 else distanceM / (durationMs / 1000.0)

    /**
     * 目标点相对**正北**的方位角（度，0–360）。
     *
     * 球面公式，与 [distanceMeters] 的 Haversine 口径保持一致（同一近似等级）。
     * 输入必须同坐标系（本项目内部统一 GCJ-02）。
     *
     * 用法：盲步的方向指引（F-BLIND-06）。
     */
    fun bearingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lng2 - lng1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        val deg = Math.toDegrees(atan2(y, x))
        return (deg + 360.0) % 360.0
    }

    /**
     * 从起点按方位角与距离推算目标点（球面公式）。
     *
     * @param bearingDeg 方位角（度，0 = 正北，顺时针增大）
     * @param distanceM 距离（米）
     * @return (纬度, 经度)
     *
     * 用法：盲步的圆环采样（F-BLIND-02）——在起点周围按随机方位与距离取候选点。
     */
    fun destinationPoint(
        lat: Double,
        lng: Double,
        bearingDeg: Double,
        distanceM: Double,
    ): Pair<Double, Double> {
        val delta = distanceM / EARTH_R
        val theta = Math.toRadians(bearingDeg)
        val phi1 = Math.toRadians(lat)
        val lambda1 = Math.toRadians(lng)

        val sinPhi2 = sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta)
        val phi2 = asin(sinPhi2.coerceIn(-1.0, 1.0))
        val lambda2 = lambda1 + atan2(
            sin(theta) * sin(delta) * cos(phi1),
            cos(delta) - sin(phi1) * sinPhi2,
        )
        val outLat = Math.toDegrees(phi2)
        val outLng = (Math.toDegrees(lambda2) + 540.0) % 360.0 - 180.0
        return outLat to outLng
    }

    /**
     * 角度归一化到 (-180, 180]。
     * 0 = 正前方，+ = 顺时针向右（相对角语义）。
     *
     * ⚠ 用「两次取模」而不是 `(deg + 540) % 360 - 180`：Kotlin 的 `%` 对负数返回**负余数**，
     * `(deg + 540) % 360` 在 deg < -540 时仍为负，归一化结果会跑出 (-180, 180]。
     * 这里先归到 [0, 360) 再折到 (-180, 180]，对任意输入都成立。
     */
    fun normalizeBearingDeg(deg: Double): Double {
        val positive = ((deg % 360.0) + 360.0) % 360.0
        return if (positive >= 180.0) positive - 360.0 else positive
    }
}
