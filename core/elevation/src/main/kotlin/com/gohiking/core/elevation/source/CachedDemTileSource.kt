package com.gohiking.core.elevation.source

import com.gohiking.core.database.dao.ElevationCacheDao
import com.gohiking.core.model.LatLngValue
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一个已缓存的高程样本：坐标恒为 **WGS-84**（与 `elevation_cache` 表键同口径）。 */
data class DemSample(
    val lat: Double,
    val lng: Double,
    val altitudeM: Double,
)

/**
 * 纯 JVM 插值（不依赖 Android / Room）：反距离加权 IDW（p=2）。
 *
 * 降级链第②层的硬约束（PRD 6.1 / DEV §4.7「绝不编造、绝不沿用上一个点」）：
 * - 只用距目标点 [RADIUS_M] 内、按 5 位小数格网去重后的 **不同坐标** 样本；
 * - 不同坐标样本数 < [MIN_DISTINCT_SAMPLES] → 返回 `null`（由 [failureReason] 给出可读原因）；
 * - 坐标系由调用方保证一致：本对象**不做**任何 GCJ-02 ↔ WGS-84 转换，避免混算。
 */
object ElevationInterpolator {

    /** 采样半径（米），需求下限 300m；同时用作 DAO 格网探测范围。 */
    const val RADIUS_M = 300.0

    /** 周边至少这么多个不同坐标点才允许插值。 */
    const val MIN_DISTINCT_SAMPLES = 3

    /** 距离小于此值视为同一格网点，直接采用（避免 `1/d²` 除零/爆炸）。 */
    private const val COINCIDENT_M = 1.0

    /**
     * **每轴最多枚举多少个格网 key**（防高纬爆炸）。
     *
     * 取值依据：北纬 60 度以内 nLng <= 540；512 足以覆盖国内全部徒步场景，
     * 而高纬/极区本来就没有 DEM 覆盖 => 跳过本地缓存、走远程更合理。
     */
    private const val MAX_GRID_KEYS_PER_AXIS = 512L
    private const val EARTH_RADIUS_M = 6371000.0

    const val REASON_NO_CACHE = "本地无缓存"
    const val REASON_INSUFFICIENT = "样本不足"

    /** 5 位小数格网键（与 `ElevationCacheMatcher.key` / 表主键同口径），用于去重。 */
    private fun gridKey(lat: Double, lng: Double): String =
        "${(lat * 1e5).roundToLong()},${(lng * 1e5).roundToLong()}"

    /** 半径内、按格网去重后的样本（同坐标多海拔只保留首个，不虚增样本数）。 */
    private fun usableDistinct(samples: List<DemSample>, lat: Double, lng: Double): List<DemSample> {
        val seen = HashSet<String>()
        val out = ArrayList<DemSample>(samples.size)
        for (s in samples) {
            if (distanceM(lat, lng, s.lat, s.lng) > RADIUS_M) continue
            if (seen.add(gridKey(s.lat, s.lng))) out.add(s)
        }
        return out
    }

    /**
     * 纯函数：对 `(lat, lng)`（WGS-84）做 IDW 插值。
     * @return 插值海拔；样本不足（半径内不同坐标 < [MIN_DISTINCT_SAMPLES]）返回 `null`。
     */
    fun interpolate(samples: List<DemSample>, lat: Double, lng: Double): Double? {
        val usable = usableDistinct(samples, lat, lng)
        if (usable.size < MIN_DISTINCT_SAMPLES) return null
        var wSum = 0.0
        var vSum = 0.0
        for (s in usable) {
            val d = distanceM(lat, lng, s.lat, s.lng)
            if (d <= COINCIDENT_M) return s.altitudeM // 目标点恰有缓存点：采用（仍满足 ≥3 前提）
            val w = 1.0 / (d * d)
            wSum += w
            vSum += w * s.altitudeM
        }
        return if (wSum > 0.0) vSum / wSum else null
    }

    /** 纯函数：插值不可用时的可读原因；可用时返回 `null`。 */
    fun failureReason(samples: List<DemSample>, lat: Double, lng: Double): String? = when {
        samples.isEmpty() -> REASON_NO_CACHE
        usableDistinct(samples, lat, lng).size < MIN_DISTINCT_SAMPLES -> REASON_INSUFFICIENT
        else -> null
    }

    /**
     * 目标点 ±[RADIUS_M] 框内、按 5 位小数离散的 lat/lng 候选值（与缓存键同口径）。
     * 现有 DAO 只有 `IN(latKeys) AND IN(lngKeys)` 精确匹配、没有范围查询，靠枚举格网值 +
     * 笛卡尔积语义把「框内所有已缓存行」取回；调用方按 `DAO_IN_CHUNK` 切块规避 SQLite 变量上限。
     */
    fun gridKeysAround(lat: Double, lng: Double): Pair<List<Double>, List<Double>> {
        val lat5 = (lat * 1e5).roundToLong()
        val lng5 = (lng * 1e5).roundToLong()
        val metersPerDegLat = 110_540.0
        // ⚠ `coerceAtLeast(1e-3)` 是防「cos ≈ 0 时除零」的兜底，但它的副作用是
        //   极区每度经线只剩 111 m ⇒ nLng 会膨胀到数十万（见下面的上限说明）。
        val metersPerDegLng = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(1e-3)
        // ⚠⚠ 审查修复：**每轴格网数必须设上限**。
        //   `nLng ∝ 1/cos(lat)`：北纬 30° 时约 312（625 个 key，可接受）；
        //   但极区（cos 被兜到 1e-3 ⇒ 111 m/度）时 nLng ≈ 270 000
        //   ⇒ **单点就构造 54 万个 Double**，再切出上千个 chunk、发起上千次 SQL
        //   ⇒ OOM / ANR。触发条件只是「轨迹或 POI 落在高纬」（出境 GPX、极地记录）。
        //   ⇒ 钳制到 [MAX_GRID_KEYS_PER_AXIS]；超出时返回**空列表**（调用方按
        //     「本地缓存没有可用格网」处理 ⇒ 走远程 / 降级，而不是把内存打爆）。
        val nLat = ceil(RADIUS_M / metersPerDegLat * 1e5).toLong()
        val nLng = ceil(RADIUS_M / metersPerDegLng * 1e5).toLong()
        if (nLat > MAX_GRID_KEYS_PER_AXIS || nLng > MAX_GRID_KEYS_PER_AXIS) {
            // ⚠ 这里**不打日志**（core:elevation 不依赖 timber）；「为什么本地缓存没命中」
            //   由调用方通过 `lastLookupReason()` 渠道对外说明（本类既有机制）。
            return emptyList<Double>() to emptyList()
        }
        val latKeys = ((lat5 - nLat)..(lat5 + nLat)).map { it.toDouble() / 1e5 }
        val lngKeys = ((lng5 - nLng)..(lng5 + nLng)).map { it.toDouble() / 1e5 }
        return latKeys to lngKeys
    }

    /** 大圆距离（米），R=6371000，与 `RouteEvaluator.haversineM` 同口径。 */
    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val la1 = Math.toRadians(lat1)
        val la2 = Math.toRadians(lat2)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(la1) * cos(la2) * sin(dLng / 2) * sin(dLng / 2)
        return EARTH_RADIUS_M * 2 * atan2(sqrt(h), sqrt(max(0.0, 1.0 - h)))
    }
}

/**
 * 降级链第②层：从本地 `elevation_cache` 已缓存点做 IDW 插值（替代恒 null 的 EmptyDemTileSource）。
 *
 * 坐标系：`ElevationRepository` 把输入 GCJ-02 统一转成 WGS-84 后传入，缓存表键也是 WGS-84，
 * 因此本类**不做任何坐标转换**，直接用同一坐标系查表 / 插值（绝不混算）。
 *
 * DAO 只读：`ElevationCacheDao.query` 是 `IN(lat) AND IN(lng)` 笛卡尔积语义，且契约禁止改 DAO、
 * 禁止新增迁移/依赖；故用 [count][ElevationCacheDao.count] 快速判空避免空转，再按 450 切块调用
 * `query` 取回框内所有缓存行。插值结果只进内存缓存、不写回精确缓存（避免把估算伪装成实测）。
 */
@Singleton
class CachedDemTileSource @Inject constructor(
    private val cacheDao: ElevationCacheDao,
) : DemTileSource {

    @Volatile
    private var reason: String? = null

    override fun lastLookupReason(): String? = reason

    override suspend fun lookupWgs84(points: List<LatLngValue>): List<Double?>? =
        withContext(Dispatchers.IO) {
            if (points.isEmpty()) {
                reason = null
                return@withContext emptyList()
            }
            // 缓存表为空 → 明确「本地无缓存」，不空转格网探测，直接降级到远程
            if (cacheDao.count() == 0) {
                reason = ElevationInterpolator.REASON_NO_CACHE
                return@withContext null
            }
            val out = arrayOfNulls<Double>(points.size)
            var anyHit = false
            for ((i, p) in points.withIndex()) {
                val samples = loadNeighborhood(p.latitude, p.longitude)
                val v = ElevationInterpolator.interpolate(samples, p.latitude, p.longitude)
                out[i] = v
                if (v != null) anyHit = true
            }
            reason = if (anyHit) null else ElevationInterpolator.REASON_INSUFFICIENT
            // 至少一点命中 → 与输入等长（缺的点为 null，绝不沿用邻点）；
            // 全部未命中 → null（接口约定「完全未覆盖」→ 降级远程）
            if (anyHit) out.toList() else null
        }

    /** 用现有 DAO.query 的 IN 笛卡尔语义读取 ±RADIUS_M 框内已缓存行；按 450 切块规避 999 变量上限。 */
    private suspend fun loadNeighborhood(lat: Double, lng: Double): List<DemSample> {
        val (latKeys, lngKeys) = ElevationInterpolator.gridKeysAround(lat, lng)
        val seen = HashSet<String>()
        val out = ArrayList<DemSample>()
        for (latChunk in latKeys.chunked(DAO_IN_CHUNK)) {
            for (lngChunk in lngKeys.chunked(DAO_IN_CHUNK)) {
                for (row in cacheDao.query(latChunk, lngChunk)) {
                    val k = "${(row.latKey * 1e5).roundToLong()},${(row.lngKey * 1e5).roundToLong()}"
                    if (seen.add(k)) out += DemSample(row.latKey, row.lngKey, row.altitudeM)
                }
            }
        }
        return out
    }

    private companion object {
        /** 单个 IN 列表上限；两个 IN 相加须 < 999（N-39），450+450=900 留余量。 */
        const val DAO_IN_CHUNK = 450
    }
}
