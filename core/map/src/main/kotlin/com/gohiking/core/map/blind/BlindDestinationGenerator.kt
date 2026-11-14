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

/** 按运动方式调整后的采样参数（纯数据，可 JVM 单测）。 */
internal data class BlindSamplingParams(
    val distanceRangeM: IntRange,
    val seed: Long,
)

/** BIKE 距离档位缩放系数与上限（设计稿 §5.1.1 长途档上限 6000 m）。 */
internal const val BIKE_DISTANCE_SCALE = 1.5
internal const val BIKE_MAX_DISTANCE_M = 6000

/** 中性英文 code：core:map 无 core:resources 依赖，UI 层按 CoreR.string.blind_generate_failed 映射。 */
internal const val ERR_BLIND_NO_DESTINATION = "blind_generate_failed"

/**
 * 纯函数（不依赖 SDK / Context，可 JVM 单测）：让 `mode` **真正参与生成**。
 *
 * - WALK：原档位区间 + 原种子，行为与旧版一致；
 * - BIKE：同档位距离 ×[BIKE_DISTANCE_SCALE] 且上限 clamp 到 [BIKE_MAX_DISTANCE_M]
 *   （骑行更远，但不越过设计稿长途档上限），并把 mode 混入种子 —— 因此同一 seed 下
 *   WALK 与 BIKE 的距离区间与随机序列都不同，生成的目标必然不同。
 *
 * 注意：[BlindTarget.seed] 仍写回**调用方传入的原始 seed**（协议 / 崩溃恢复字段，不可变），
 * 这里调整出的 seed 只用于本次采样。
 */
internal fun blindSamplingParams(
    distanceRangeM: IntRange,
    mode: BlindMoveMode,
    seed: Long,
): BlindSamplingParams = when (mode) {
    BlindMoveMode.WALK -> BlindSamplingParams(distanceRangeM, seed)
    BlindMoveMode.BIKE -> BlindSamplingParams(
        distanceRangeM = scaleRangeForBike(distanceRangeM),
        seed = seed * 31 + mode.ordinal.toLong() + 1,
    )
}

private fun scaleRangeForBike(range: IntRange): IntRange {
    val first = (range.first * BIKE_DISTANCE_SCALE).toInt().coerceAtMost(BIKE_MAX_DISTANCE_M)
    val last = (range.last * BIKE_DISTANCE_SCALE).toInt().coerceAtMost(BIKE_MAX_DISTANCE_M)
    return first..last
}

/** 纯函数：路径 / 直线比值与最短点数口径（盲步设计文档 §5.1.3），集中便于单测。 */
internal fun isReachable(
    pathPointsCount: Int,
    pathDistanceM: Float,
    straightDistanceM: Double,
): Boolean =
    pathPointsCount >= BlindDestinationGenerator.MIN_PATH_POINTS &&
        pathDistanceM <= straightDistanceM * BlindDestinationGenerator.PATH_RATIO_MAX

/**
 * 纯函数：是否落到 POI 兜底（F-BLIND-04）。
 * 仅当串行 [BlindDestinationGenerator.MAX_ATTEMPTS] 次可达性校验**全部失败**时才兜底；
 * 把「触发条件」显式化，便于单测覆盖（高德 SDK 回调本身不易测）。
 */
internal fun shouldFallbackToPoi(reachabilityResults: List<Boolean>): Boolean =
    reachabilityResults.size >= BlindDestinationGenerator.MAX_ATTEMPTS &&
        reachabilityResults.none { it }

/** 纯函数：POI 兜底也不可用时的可读结果（中性 code，绝不硬编码中文文案）。 */
internal fun blindNoDestinationResult(): GhResult<BlindTarget> =
    GhResult.Err(GhError.Network(ERR_BLIND_NO_DESTINATION))

/**
 * 盲步目标生成（盲步 F-BLIND-02/03/04）。
 *
 * ## 设计要点
 * 1. 候选点在**圆环**上采样（min ≤ d ≤ max），不是圆盘 —— 盘内采样会让目标过于集中。
 * 2. 每个候选点都要过一次**步行路径规划**做可达性校验。这是盲步区别于「随机撒点」的核心：
 *    随机撒点可能落在水库中央、绝壁另一侧、封闭大院里；而高德步行规划**只返回可行走的路**。
 * 3. 校验失败重试，最多 [MAX_ATTEMPTS] 次；全部失败 → POI 兜底 → 再失败 → 明确报错。
 * 4. `mode` 真正参与生成：BIKE 用放大并封顶的距离区间 + 混入 mode 的种子（[blindSamplingParams]）。
 *
 * ## 与既有规划链路的一致性约定
 * - 路径规划请求**串行**（高德个人 Key 有 QPS 限制，DEV §4.8「请求方式：串行」）；
 * - 只请求**一条**路径（[RouteSearchClient.walkRouteSingle]），不用 3 备选，节省配额（F-BLIND-03）；
 * - 超时 / 失败以 `GhResult.Err` 返回而非抛取消异常，保证能继续重试并落到 POI 兜底（F-BLIND-04）；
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
        val params = blindSamplingParams(distanceRangeM, mode, seed)
        val random = Random(params.seed)
        val reachabilityResults = mutableListOf<Boolean>()

        repeat(MAX_ATTEMPTS) {
            val d = random.nextDouble() * (params.distanceRangeM.last - params.distanceRangeM.first) +
                params.distanceRangeM.first
            val theta = random.nextDouble() * 360.0
            val (lat, lng) = GeoMath.destinationPoint(originLat, originLng, theta, d)

            // 改走 walkRouteSingle：只取 1 条；超时 / 失败返回 GhResult.Err（不抛取消异常），
            // 因此不会中断 generate()，重试耗尽后能确实落到 POI 兜底（F-BLIND-04）
            val routeResult = routeSearch.walkRouteSingle(
                LatLng(originLat, originLng),
                LatLng(lat, lng),
            )
            val path: PlannedPath? = when (routeResult) {
                is GhResult.Ok -> routeResult.value
                is GhResult.Err -> null
            }
            val reachable = path != null && isReachable(path.points.size, path.distanceM, d)
            reachabilityResults += reachable
            if (reachable && path != null) {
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
                        seed = seed, // 原始 seed（协议 / 崩溃恢复字段，不用采样调整后的 seed）
                        mode = mode,
                        // 规划折线随目标一起冻结：行走页箭头指引、已走距离累计、崩溃恢复、存为计划线路
                        pathPoints = path.points.map { LatLngValue(it.latitude, it.longitude) },
                    ),
                )
            }
        }

        // POI 兜底（盲步 F-BLIND-04）：路径规划超时 / 失败 / 不可达全部耗尽 → 类目词兜底。
        // shouldFallbackToPoi 把「仅全部尝试失败才兜底」的触发条件显式化（可单测）。
        if (shouldFallbackToPoi(reachabilityResults)) {
            val fallback = pickFallbackPoi(originLat, originLng, params.distanceRangeM, random, seed, mode)
            if (fallback != null) return GhResult.Ok(fallback)
        }
        // POI 也不可用：可读失败（中性 code，UI 层按 blind_generate_failed 映射），不空转
        return blindNoDestinationResult()
    }

    /**
     * POI 兜底：用固定类目词轮询周边检索，取落在距离区间内的候选。
     *
     * 高德 `poiSearch` **必须给 keyword**（空 keyword 大概率返回空结果），
     * 所以用一组覆盖率高的通用类目词逐个试。[distanceRangeM] 为按 mode 调整后的区间。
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
