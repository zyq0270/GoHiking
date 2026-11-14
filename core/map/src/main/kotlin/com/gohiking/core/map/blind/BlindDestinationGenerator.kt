package com.gohiking.core.map.blind

import com.amap.api.maps.model.LatLng
import com.gohiking.core.common.result.GhError
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.location.geo.GeoMath
import com.gohiking.core.map.route.PlannedPath
import com.gohiking.core.map.route.RouteSearchClient
import com.gohiking.core.map.search.AmapSearchClient
import com.gohiking.core.map.search.SearchOutcome
import com.gohiking.core.map.search.Suggestion
import com.gohiking.core.model.BlindMoveMode
import com.gohiking.core.model.BlindTarget
import com.gohiking.core.model.BlindTargetKind
import com.gohiking.core.model.LatLngValue
import kotlin.random.Random

/**
 * 盲步目标生成（盲步 F-BLIND-02/03/04）。
 *
 * ## 设计要点
 * 1. 候选点在**圆环**上采样（min ≤ d ≤ max），不是圆盘 —— 盘内采样会让目标过于集中。
 * 2. 每个候选点都要过一次**步行路径规划**做可达性校验。这是盲步区别于「随机撒点」的核心：
 *    随机撒点可能落在水库中央、绝壁另一侧、封闭大院里；而高德步行规划**只返回可行走的路**，
 *    算不出路径的点基本就是不可去的点 —— 用它当可达性判据，比维护静态禁入区清单更准也省事。
 * 3. 校验失败重试，最多 [MAX_ATTEMPTS] 次；全部失败 → POI 兜底 → 再失败 → 明确报错。
 *
 * ## 与既有规划链路的一致性约定
 * - 路径规划请求**串行**（高德个人 Key 有 QPS 限制，DEV §4.8「请求方式：串行」）；
 * - 只请求**一条**路径（[RouteSearchClient.walkRoute]），不用 3 备选，节省配额；
 * - 坐标全程 GCJ-02（高德原生），不做任何转换。
 *
 * ## DI 说明
 * **不使用 Hilt 注入**：`core:map` 模块当前没有 Hilt 依赖，且高德客户端在本项目里
 * 是**由调用方构造并传入**的（MainActivity 里 `remember { RouteSearchClient(context) }`，
 * 再传给 ViewModel）。本类沿用同一范式：普通类 + 构造函数注入。
 */
class BlindDestinationGenerator(
    private val routeSearch: RouteSearchClient,
    private val searchClient: AmapSearchClient,
    /** POI 兜底关键词（从 core/resources 的 string-array 取，见盲步设计文档 §5.1.2） */
    private val poiFallbackKeywords: List<String>,
) {

    suspend fun generate(
        originLat: Double,
        originLng: Double,
        distanceRangeM: IntRange,
        mode: BlindMoveMode,
        seed: Long,
    ): GhResult<BlindTarget> {
        val random = Random(seed)
        repeat(MAX_ATTEMPTS) {
            val d = random.nextDouble() * (distanceRangeM.last - distanceRangeM.first) + distanceRangeM.first
            val theta = random.nextDouble() * 360.0
            val (lat, lng) = GeoMath.destinationPoint(originLat, originLng, theta, d)

            val path: PlannedPath? = routeSearch.walkRoute(
                LatLng(originLat, originLng),
                LatLng(lat, lng),
            )
            if (path != null && path.points.size >= MIN_PATH_POINTS &&
                path.distanceM <= d * PATH_RATIO_MAX
            ) {
                return GhResult.Ok(
                    BlindTarget(
                        lat = lat,
                        lng = lng,
                        label = null,
                        kind = BlindTargetKind.COORDINATE,
                        startLat = originLat,
                        startLng = originLng,
                        straightDistanceM = d,
                        pathDistanceM = path.distanceM.toDouble(),
                        seed = seed,
                        mode = mode,
                        // 规划折线随目标一起冻结：行走页箭头沿它指引、已走距离沿它累计
                        pathPoints = path.points.map { LatLngValue(it.latitude, it.longitude) },
                    ),
                )
            }
        }

        // POI 兜底（盲步 F-BLIND-04）
        val fallback = pickFallbackPoi(originLat, originLng, distanceRangeM, random, seed, mode)
            ?: return GhResult.Err(
                GhError.Network("附近没有找到可达的目的地"),
            )
        return GhResult.Ok(fallback)
    }

    /**
     * POI 兜底：用固定类目词轮询周边检索，取落在距离区间内的候选。
     *
     * 高德 `poiSearch` **必须给 keyword**（空 keyword 大概率返回空结果），
     * 所以用一组覆盖率高的通用类目词逐个试。
     */
    private suspend fun pickFallbackPoi(
        originLat: Double,
        originLng: Double,
        distanceRangeM: IntRange,
        random: Random,
        seed: Long,
        mode: BlindMoveMode,
    ): BlindTarget? {
        val hits = mutableListOf<Suggestion>()
        for (kw in poiFallbackKeywords) {
            val outcome = searchClient.poiSearch(
                keyword = kw,
                center = LatLng(originLat, originLng),
                radiusM = distanceRangeM.last,
            )
            if (outcome is SearchOutcome.Hits) {
                hits += outcome.items
                // 已够候选就不再继续请求，控制配额消耗
                if (hits.size >= FALLBACK_CANDIDATE_LIMIT) break
            }
        }
        val inRange = hits.filter { s ->
            val p = s.latLng
            if (p == null) {
                false
            } else {
                val d = GeoMath.distanceMeters(originLat, originLng, p.latitude, p.longitude)
                d >= distanceRangeM.first && d <= distanceRangeM.last
            }
        }
        if (inRange.isEmpty()) return null
        val pick = inRange[random.nextInt(inRange.size)]
        val p = pick.latLng ?: return null
        return BlindTarget(
            lat = p.latitude,
            lng = p.longitude,
            label = pick.name.ifBlank { null },
            kind = BlindTargetKind.POI,
            startLat = originLat,
            startLng = originLng,
            straightDistanceM = GeoMath.distanceMeters(originLat, originLng, p.latitude, p.longitude),
            pathDistanceM = null, // POI 兜底未做路径校验 → 不可用为 null（绝不写 0）
            seed = seed,
            mode = mode,
        )
    }

    companion object {
        /** 最大重试次数（盲步设计文档 §5.1.4） */
        const val MAX_ATTEMPTS = 10

        /** 路径长度 / 直线距离 的比值上限：绕路过远说明实际体验与预期距离不符 */
        const val PATH_RATIO_MAX = 1.8

        /** 最短路径点数（少于 2 点视为不可达） */
        const val MIN_PATH_POINTS = 2

        /** POI 兜底最多收集多少候选后停止请求 */
        const val FALLBACK_CANDIDATE_LIMIT = 10
    }
}
