// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.core.map.route

import android.content.Context
import com.amap.api.maps.model.LatLng
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.route.RouteSearch
import com.amap.api.services.route.RouteSearchV2
import com.amap.api.services.route.WalkPath
import com.amap.api.services.route.WalkRouteResult
import com.amap.api.services.route.WalkRouteResultV2
import com.gohiking.core.common.result.GhError
import com.gohiking.core.common.result.GhResult
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import timber.log.Timber

/** 规划出的单条步行线路（任务 #19/#20 消费；本批先落可用封装） */
data class PlannedPath(
    /** 总距离（米） */
    val distanceM: Float,
    /** 预计耗时（秒） */
    val durationS: Long,
    /** 全程折线：各 step 的 polyline 顺序拼接（GCJ-02，坐标不转换） */
    val points: List<LatLng>,
)

/**
 * 步行路径「请求参数规格」——纯数据，不依赖高德 SDK。
 * 把「是否只要 1 条」的决策抽出来，便于 JVM 单测断言参数（SDK 回调本身不易测）。
 *
 * @param requestAlternativeRoutes V2 是否设置 `ALTERNATIVE_ROUTE_THREE`（要 3 备选）
 * @param useV1MultiPath           V1 是否用 `WALK_MULTI_PATH`（多路径）
 */
internal data class WalkRouteRequestSpec(
    val requestAlternativeRoutes: Boolean,
    val useV1MultiPath: Boolean,
)

/** 纯函数：singleOnly=true → 只请求 1 条（两个开关都不设置）；false → 3 备选 / 多路径。 */
internal fun walkRouteRequestSpec(singleOnly: Boolean): WalkRouteRequestSpec =
    WalkRouteRequestSpec(
        requestAlternativeRoutes = !singleOnly,
        useV1MultiPath = !singleOnly,
    )

/** 中性英文 code：core:map 无 core:resources 依赖，面向用户文案由 UI 层按现有映射显示。 */
internal const val ERR_ROUTE_TIMEOUT = "route_timeout"
internal const val ERR_ROUTE_FAILED = "route_failed"
internal const val ERR_ROUTE_NO_PATH = "route_no_path"

/**
 * 纯函数：把路径请求抛出的异常归类（不依赖 SDK / Context / 协程运行时，可 JVM 单测）。
 *
 * 入参用两个布尔而非 Throwable 实例，是因为 core:map 的 test 只挂了 JUnit4、
 * 不引 coroutines-test / mock 框架；判定逻辑本身仍需完整可测。
 *
 * @param isTimeout       是否为 `TimeoutCancellationException`
 * @param isCancellation  是否为 `CancellationException`（超时是其子类）
 * @return 非 null → 降级为可读 `GhError.Network`（超时**绝不**当取消上抛，F-BLIND-04）；
 *         null     → 这是真正的协程取消，调用方必须原样 throw（N-08）。
 */
internal fun routeThrowableToNetworkError(
    isTimeout: Boolean,
    isCancellation: Boolean,
): GhError.Network? = when {
    // 超时优先：即便它是 CancellationException 子类，也必须降级为失败，不能中断 generate()
    isTimeout -> GhError.Network(ERR_ROUTE_TIMEOUT)
    isCancellation -> null
    else -> GhError.Network(ERR_ROUTE_FAILED)
}

private fun <T> GhResult<T>.valueOrNull(): T? = when (this) {
    is GhResult.Ok -> value
    is GhResult.Err -> null
}

private fun GhResult<*>.errorOrNull(): GhError? = when (this) {
    is GhResult.Ok -> null
    is GhResult.Err -> error
}

/**
 * 高德步行路径规划封装（F-PLAN-10 / F-BLIND-03，DEV §4.8/§4.8.1）。
 * - [walkRoutes]：V2 三条备选 → V1 多路径回退（计划向导）；
 * - [walkRoute]：同上取首条（签名 / 行为不变）；
 * - [walkRouteSingle]：盲步可达性校验专用，**只请求 1 条**、返回 `GhResult`，省配额、串行（F-BLIND-03）；
 * - 8s 超时一律降级为可读 `GhError.Network`，不再把 `TimeoutCancellationException`
 *   当「取消」原样上抛（否则会中断盲步 `generate()` 并绕过 POI 兜底，F-BLIND-04）；
 * - 真正的 `CancellationException`（父协程取消）仍原样上抛（N-08）；
 * - rCode==1000 才算成功；坐标全程 GCJ-02，不做任何转换。
 */
class RouteSearchClient(context: Context) {

    // N-27：原样保存传入的 Context 会把 Activity 泄漏进常驻 ViewModel。
    private val appContext = context.applicationContext

    /** 计划向导：3 备选 → V1 回退；整体失败 / 超时返回空列表（上层兜底手动打点 F-PLAN-20）。 */
    suspend fun walkRoutes(from: LatLng, to: LatLng): List<PlannedPath> {
        val spec = walkRouteRequestSpec(singleOnly = false)
        val byV2 = guard("V2") { requestByV2(from, to, spec) }
        val v2Paths = byV2.valueOrNull().orEmpty()
        if (v2Paths.isNotEmpty()) return v2Paths
        val byV1 = guard("V1") { requestByV1(from, to, spec) }
        return byV1.valueOrNull().orEmpty()
    }

    /** 单条（签名 / 行为不变）：仍走 3 备选请求链取首条。 */
    suspend fun walkRoute(from: LatLng, to: LatLng): PlannedPath? {
        val spec = walkRouteRequestSpec(singleOnly = false)
        val byV2 = guard("V2-single") { requestByV2(from, to, spec) }
        val first = byV2.valueOrNull()?.firstOrNull()
        if (first != null) return first
        val byV1 = guard("V1-single") { requestByV1(from, to, spec) }
        return byV1.valueOrNull()?.firstOrNull()
    }

    /**
     * 盲步可达性校验（F-BLIND-03/04）：只请求 **1 条** 步行路径，返回 `GhResult<PlannedPath>`。
     * - 不设置 `ALTERNATIVE_ROUTE_THREE` / `WALK_MULTI_PATH`（[walkRouteRequestSpec(true)]）；
     * - V2 无有效路径 → 回退 V1，两条口径一致；
     * - 超时 / 请求失败 / 确实算不出路径 → `GhResult.Err(GhError.Network(...))`（可读、绝不抛取消异常），
     *   调用方据此继续串行重试 / 落到 POI 兜底。
     */
    suspend fun walkRouteSingle(from: LatLng, to: LatLng): GhResult<PlannedPath> {
        val spec = walkRouteRequestSpec(singleOnly = true)
        val byV2 = guard("V2-one") { requestByV2(from, to, spec) }
        val p2 = byV2.valueOrNull()?.firstOrNull()
        if (p2 != null) return GhResult.Ok(p2)
        val byV1 = guard("V1-one") { requestByV1(from, to, spec) }
        val p1 = byV1.valueOrNull()?.firstOrNull()
        if (p1 != null) return GhResult.Ok(p1)
        // 都无路径：透传可读错误（超时 / 异常优先），否则给「算不出路径」中性错误
        val err: GhError = byV1.errorOrNull()
            ?: byV2.errorOrNull()
            ?: GhError.Network(ERR_ROUTE_NO_PATH)
        return GhResult.Err(err)
    }

    /**
     * 统一请求包装：所有路径（V2 / V1、单条 / 多路径）都经过它，保证超时语义一致。
     * - Ok(value)：正常拿到路径列表（可能为空 = 确实不可达）；
     * - Err(error)：超时 / 其它异常降级为可读失败；
     * - 真正的 `CancellationException`（非超时）原样上抛（N-08，不能用 runCatching 吞掉取消）。
     */
    private suspend fun guard(
        tag: String,
        block: suspend () -> List<PlannedPath>,
    ): GhResult<List<PlannedPath>> =
        try {
            GhResult.Ok(block())
        } catch (t: Throwable) {
            val err = routeThrowableToNetworkError(
                isTimeout = t is TimeoutCancellationException,
                isCancellation = t is CancellationException,
            )
            if (err == null) throw t
            Timber.w("高德步行规划 $tag 请求失败或超时", t)
            GhResult.Err(err)
        }

    private suspend fun requestByV2(from: LatLng, to: LatLng, spec: WalkRouteRequestSpec): List<PlannedPath> =
        withTimeout(ROUTE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val search = RouteSearchV2(appContext)
                val query = RouteSearchV2.WalkRouteQuery(
                    RouteSearchV2.FromAndTo(
                        LatLonPoint(from.latitude, from.longitude),
                        LatLonPoint(to.latitude, to.longitude),
                    ),
                )
                // 单条：不设置备选（默认只返回首条）；多路径：要 3 备选
                if (spec.requestAlternativeRoutes) {
                    query.alternativeRoute = RouteSearchV2.AlternativeRoute.ALTERNATIVE_ROUTE_THREE
                }
                // V2 关键：不设置 ShowFields 时 steps/polyline/distance 全为空（日志实锤「原始备选=3 有效=0」）
                query.showFields = RouteSearchV2.ShowFields.POLINE or RouteSearchV2.ShowFields.COST
                search.setRouteSearchListener(object : RouteSearchV2.OnRouteSearchListener {
                    override fun onWalkRouteSearched(result: WalkRouteResultV2?, rCode: Int): Unit {
                        if (rCode != RCODE_OK) Timber.w("高德步行规划 V2 rCode=$rCode")
                        if (cont.isActive) {
                            cont.resume(
                                if (rCode == RCODE_OK && result != null) {
                                    // 部分路线（过短 / 不可步行）会返回 distance 有值但 steps/polyline 为空——
                                    // 必须剔除，否则「假成功」一路走到 chips / 保存 / 详情
                                    result.paths.map { it.toPlannedPath() }.filter { it.points.size >= 2 }
                                        .also {
                                            Timber.i(
                                                "高德步行规划 V2 原始备选=${result.paths.size} " +
                                                    "有效=${it.size} dist=${it.firstOrNull()?.distanceM}",
                                            )
                                        }
                                } else {
                                    Timber.w("高德步行规划 V2 失败 rCode=$rCode")
                                    emptyList()
                                },
                            )
                        }
                    }

                    override fun onDriveRouteSearched(
                        result: com.amap.api.services.route.DriveRouteResultV2?,
                        rCode: Int,
                    ) = Unit

                    override fun onBusRouteSearched(
                        result: com.amap.api.services.route.BusRouteResultV2?,
                        rCode: Int,
                    ) = Unit

                    override fun onRideRouteSearched(
                        result: com.amap.api.services.route.RideRouteResultV2?,
                        rCode: Int,
                    ) = Unit
                })
                search.calculateWalkRouteAsyn(query)
                // 取消 / 超时后摘掉监听，避免闭包继续持有 continuation（S-03）
                cont.invokeOnCancellation { search.setRouteSearchListener(null) }
            }
        }

    private suspend fun requestByV1(from: LatLng, to: LatLng, spec: WalkRouteRequestSpec): List<PlannedPath> =
        withTimeout(ROUTE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val search = RouteSearch(appContext)
                val fromAndTo = RouteSearch.FromAndTo(
                    LatLonPoint(from.latitude, from.longitude),
                    LatLonPoint(to.latitude, to.longitude),
                )
                // 单条：单参数构造（默认单条，不设置 WALK_MULTI_PATH）；多路径：WALK_MULTI_PATH
                val query = if (spec.useV1MultiPath) {
                    RouteSearch.WalkRouteQuery(fromAndTo, RouteSearch.WALK_MULTI_PATH)
                } else {
                    RouteSearch.WalkRouteQuery(fromAndTo)
                }
                search.setRouteSearchListener(object : RouteSearch.OnRouteSearchListener {
                    override fun onWalkRouteSearched(result: WalkRouteResult?, rCode: Int): Unit {
                        if (rCode != RCODE_OK) Timber.w("高德步行规划 V1 rCode=$rCode")
                        if (cont.isActive) {
                            cont.resume(
                                if (rCode == RCODE_OK && result != null) {
                                    result.paths.map { it.toPlannedPath() }.filter { it.points.size >= 2 }
                                        // V1 分支使用正确的 V1 日志文案
                                        .also {
                                            Timber.i(
                                                "高德步行规划 V1 原始备选=${result.paths.size} " +
                                                    "有效=${it.size} dist=${it.firstOrNull()?.distanceM}",
                                            )
                                        }
                                } else {
                                    Timber.w("高德步行规划 V1 失败 rCode=$rCode")
                                    emptyList()
                                },
                            )
                        }
                    }

                    override fun onDriveRouteSearched(
                        result: com.amap.api.services.route.DriveRouteResult?,
                        rCode: Int,
                    ) = Unit

                    override fun onBusRouteSearched(
                        result: com.amap.api.services.route.BusRouteResult?,
                        rCode: Int,
                    ) = Unit

                    override fun onRideRouteSearched(
                        result: com.amap.api.services.route.RideRouteResult?,
                        rCode: Int,
                    ) = Unit
                })
                search.calculateWalkRouteAsyn(query)
                cont.invokeOnCancellation { search.setRouteSearchListener(null) }
            }
        }

    private fun WalkPath.toPlannedPath(): PlannedPath = PlannedPath(
        distanceM = distance,
        durationS = duration,
        points = steps.orEmpty().flatMap { step -> step.polyline.orEmpty() }
            .map { LatLng(it.latitude, it.longitude) },
    )

    private companion object {
        /** rCode==1000 才算成功（DEV §4.8） */
        const val RCODE_OK = 1000
        const val ROUTE_TIMEOUT_MS = 8_000L
    }
}
