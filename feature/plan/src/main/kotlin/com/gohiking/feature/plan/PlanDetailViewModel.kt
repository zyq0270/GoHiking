// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amap.api.maps.model.LatLng
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.common.geo.PolylineSimplifier
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.PlannedLegEntity
import com.gohiking.core.database.entity.PlannedRouteEntity
import com.gohiking.core.database.entity.PlannedRouteWithLegs
import com.gohiking.core.database.entity.PlannedWaypointEntity
import com.gohiking.core.elevation.RouteEvaluator
import com.gohiking.core.elevation.RouteMetrics
import com.gohiking.core.map.route.PlannedPath
import com.gohiking.core.map.route.RouteSearchClient
import com.gohiking.core.model.LatLngValue
import java.util.UUID
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 计划详情编辑（P-07→详情，需求③）：在地图上查看/调整已存计划——
 * 拖动起终点、重新规划去程/返程（高德步行，多段：起点→途经点们→终点）、
 * 手动加行程中间点、原路返回；保存时同事务替换 legs 并重算汇总（H-06：爬升
 * 不可用落 null，绝不编造；difficulty 由距离+爬升重评）。
 */
data class PlanDetailUiState(
    val loading: Boolean = true,
    val notFound: Boolean = false,
    val routeName: String = "",
    val outboundPoints: List<LatLng> = emptyList(),
    val returnPoints: List<LatLng> = emptyList(),
    val start: LatLng? = null,
    val end: LatLng? = null,
    val waypoints: List<LatLng> = emptyList(),
    val outboundDistM: Double = 0.0,
    val outboundDurS: Long = 0,
    val returnDistM: Double = 0.0,
    val returnDurS: Long = 0,
    val planning: Boolean = false,
    val planFailed: Boolean = false,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
    val dirty: Boolean = false,
    // 段概要：RouteEvaluator 评估（DEM 估算，H-06 不可用为 null，绝不编造）
    val estimatedAscentM: Double? = null,      // 累计爬升（估算）
    val maxAltitudeM: Double? = null,           // 最高海拔（估算）
    val difficulty: String? = null,             // Difficulty.name；爬升不可用为 null
    val durationSec: Long? = null,              // 预计耗时（估算），秒
    val elevationUnavailable: Boolean = false,  // 高程不可用 → plan_no_elevation / —
) {
    val hasReturn: Boolean get() = returnPoints.isNotEmpty()
}

class PlanDetailViewModel internal constructor(
    private val routeId: String,
    private val routeDao: PlannedRouteDao,
    private val walkRoutes: suspend (LatLng, LatLng) -> List<PlannedPath>,
    private val queryElevation: suspend (List<LatLngValue>) -> GhResult<List<Double?>>,
) : ViewModel() {

    constructor(
        routeId: String,
        routeDao: PlannedRouteDao,
        routeClient: RouteSearchClient,
        queryElevation: suspend (List<LatLngValue>) -> GhResult<List<Double?>>,
    ) : this(routeId, routeDao, routeClient::walkRoutes, queryElevation)

    private var original: PlannedRouteEntity? = null
    private var originalLegs: List<PlannedLegEntity> = emptyList()
    private var originalWaypoints: List<PlannedWaypointEntity> = emptyList()
    private var originalOutboundLegId: String? = null
    private var originalReturnLegId: String? = null
    private var plannedOutboundInputs: RouteInputs? = null
    private var plannedReturnInputs: Pair<LatLng, LatLng>? = null
    private var returnFollowsOutbound: Boolean = false
    private var replanJob: Job? = null
    private var saveJob: Job? = null

    private val _state = MutableStateFlow(PlanDetailUiState())
    val state: StateFlow<PlanDetailUiState> = _state

    init {
        load()
    }

    private fun load(): Unit {
        viewModelScope.launch {
            val withLegs = routeDao.withLegs(routeId)
            if (withLegs == null) {
                _state.update { it.copy(loading = false, notFound = true) }
                return@launch
            }
            original = withLegs.route
            originalLegs = withLegs.legs
            val out = withLegs.legs.firstOrNull { it.legType == "OUTBOUND" }
            val ret = withLegs.legs.firstOrNull { it.legType == "RETURN" }
            originalOutboundLegId = out?.id
            originalReturnLegId = ret?.id
            originalWaypoints = if (withLegs.legs.isEmpty()) {
                emptyList()
            } else {
                routeDao.waypointsOfLegs(withLegs.legs.map { it.id })
            }
            val outPts = out?.let { runCatching { PolylineJson.decode(it.polylineJson) }.getOrNull() }
                .orEmpty()
                .map { LatLng(it.latitude, it.longitude) }
            val retPts = ret?.let { runCatching { PolylineJson.decode(it.polylineJson) }.getOrNull() }
                .orEmpty()
                .map { LatLng(it.latitude, it.longitude) }
            val outboundWaypoints = originalWaypoints
                .filter { it.legId == originalOutboundLegId }
                .sortedWith(compareBy<PlannedWaypointEntity> { it.orderIndex }.thenBy { it.id })
                .map { LatLng(it.latitude, it.longitude) }
            _state.value = PlanDetailUiState(
                loading = false,
                routeName = withLegs.route.name,
                outboundPoints = outPts,
                returnPoints = retPts,
                start = outPts.firstOrNull(),
                end = outPts.lastOrNull(),
                waypoints = outboundWaypoints,
                outboundDistM = out?.distanceM ?: 0.0,
                outboundDurS = (out?.estimatedMin ?: 0) * 60L,
                returnDistM = ret?.distanceM ?: 0.0,
                returnDurS = (ret?.estimatedMin ?: 0) * 60L,
            )
            plannedOutboundInputs = RouteInputs(
                start = _state.value.start,
                end = _state.value.end,
                waypoints = outboundWaypoints,
            )
            plannedReturnInputs = if (retPts.size >= 2) retPts.first() to retPts.last() else null
            returnFollowsOutbound = retPts.size >= 2 && retPts == outPts.reversed()
            // 段概要：后台重评 DEM 爬升/最高海拔/耗时/难度（实体未存 maxAltitude，故需评估）
            evaluateSummary(outPts, retPts)
        }
    }

    /** 段概要评估：对去程/返程折线跑 RouteEvaluator，把结果暴露到 UiState（不编造，不可用为 null）。 */
    private fun evaluateSummary(outPts: List<LatLng>, retPts: List<LatLng>): Unit {
        viewModelScope.launch {
            val out = if (outPts.size >= 2) {
                evaluateOrNull(outPts.map { LatLngValue(it.latitude, it.longitude) })
            } else null
            val ret = if (retPts.size >= 2) {
                evaluateOrNull(retPts.map { LatLngValue(it.latitude, it.longitude) })
            } else null
            applyMetrics(out, ret)
        }
    }

    /** 合并两段 RouteMetrics → UiState（load 与 save 共用口径，避免编造 0）。 */
    private fun applyMetrics(out: RouteMetrics?, ret: RouteMetrics?): Unit {
        val a = out?.estimatedAscentM
        val b = ret?.estimatedAscentM
        val ascent = if (a == null && b == null) null else (a ?: 0.0) + (b ?: 0.0)
        val maxAlt = listOfNotNull(out?.maxAltitudeM, ret?.maxAltitudeM).maxOrNull()
        val difficulty = (out?.difficulty ?: ret?.difficulty)?.name
        val duration = sumDurationSec(listOfNotNull(out?.durationSec, ret?.durationSec))
        _state.update {
            it.copy(
                estimatedAscentM = ascent,
                maxAltitudeM = maxAlt,
                difficulty = difficulty,
                durationSec = duration,
                elevationUnavailable = ascent == null,
            )
        }
    }

    /** 拖动起点/终点（F-PLAN-06 同款交互） */
    fun moveStart(latLng: LatLng) = moveEndpoint { it.copy(start = latLng, dirty = true) }
    fun moveEnd(latLng: LatLng) = moveEndpoint { it.copy(end = latLng, dirty = true) }

    private inline fun moveEndpoint(update: (PlanDetailUiState) -> PlanDetailUiState): Unit {
        if (_state.value.planning || _state.value.saving) return
        _state.update(update)
    }

    /** 需求③：地图点击加行程中间点（waypointMode 由 UI 控制） */
    fun addWaypoint(latLng: LatLng): Unit {
        val s = _state.value
        if (s.planning || s.saving || s.start == null || s.end == null) return
        if (s.waypoints.size >= MAX_WAYPOINTS) return
        _state.update { it.copy(waypoints = it.waypoints + latLng, dirty = true) }
    }

    fun undoWaypoint(): Unit {
        if (_state.value.saving || _state.value.waypoints.isEmpty()) return
        _state.update { it.copy(waypoints = it.waypoints.dropLast(1), dirty = true) }
    }

    fun clearWaypoints(): Unit {
        if (_state.value.saving) return
        replanJob?.cancel()
        replanJob = null
        _state.update { it.copy(planning = false, waypoints = emptyList(), dirty = true) }
    }

    /** 起终点 → 途经点链的步行规划；任一段无有效路径即整体失败。 */
    private suspend fun planOutbound(chain: List<LatLng>): RouteGeometry? {
        if (chain.size < 2) return null
        var points = listOf(chain.first())
        var dist = 0.0
        var dur = 0L
        for (i in 0 until chain.size - 1) {
            val path = walkRoutes(chain[i], chain[i + 1]).firstOrNull() ?: return null
            points = points + path.points
            dist += path.distanceM
            dur += path.durationS
        }
        return RouteGeometry(points, dist, dur)
    }

    /** 重新规划去程：起点 →(各途经点)→ 终点 串行多段（高德 QPS 限制，DEV §4.8） */
    fun replanOutbound(): Unit {
        val s = _state.value
        val chain = listOfNotNull(s.start) + s.waypoints + listOfNotNull(s.end)
        if (chain.size < 2 || s.planning || s.saving) return
        replanJob?.cancel()
        replanJob = viewModelScope.launch {
            _state.update { it.copy(planning = true, planFailed = false) }
            val geometry = planOutbound(chain)
            if (geometry == null) {
                _state.update { it.copy(planning = false, planFailed = true) }
                return@launch
            }
            plannedOutboundInputs = RouteInputs(chain.first(), chain.last(), chain.drop(1).dropLast(1))
            _state.update {
                it.copy(
                    planning = false,
                    outboundPoints = geometry.points,
                    outboundDistM = geometry.distanceM,
                    outboundDurS = geometry.durationS,
                    dirty = true,
                )
            }
        }
    }

    /** 原路返回：去程反向（PRD 6.2 语义） */
    fun returnBack(): Unit {
        val s = _state.value
        if (s.outboundPoints.size < 2 || s.planning || s.saving) return
        returnFollowsOutbound = true
        if (s.start != null && s.end != null) plannedReturnInputs = s.end to s.start
        _state.update {
            it.copy(
                returnPoints = s.outboundPoints.reversed(),
                returnDistM = s.outboundDistM,
                returnDurS = s.outboundDurS,
                dirty = true,
            )
        }
    }

    /** 重新规划返程：终点 → 起点（不经过中间点） */
    fun replanReturn(): Unit {
        val s = _state.value
        val a = s.end ?: return
        val b = s.start ?: return
        if (s.planning || s.saving) return
        replanJob?.cancel()
        replanJob = viewModelScope.launch {
            _state.update { it.copy(planning = true, planFailed = false) }
            val path = walkRoutes(a, b).firstOrNull()
            if (path == null) {
                _state.update { it.copy(planning = false, planFailed = true) }
                return@launch
            }
            returnFollowsOutbound = false
            plannedReturnInputs = a to b
            _state.update {
                it.copy(
                    planning = false,
                    returnPoints = path.points,
                    returnDistM = path.distanceM.toDouble(),
                    returnDurS = path.durationS,
                    dirty = true,
                )
            }
        }
    }

    /** 保存：必要时先按当前起终点/途经点重规划，再原子写入 legs + waypoints。 */
    fun save(): Unit {
        val s = _state.value
        val route = original ?: return
        if (s.saving || s.planning || !s.dirty || s.outboundPoints.size < 2) return
        saveJob?.cancel()
        // 必须在 launch 前同步置位，避免连点或“先启动记录”副作用抢在保存前面。
        _state.update { it.copy(saving = true, saveFailed = false, planFailed = false) }
        saveJob = viewModelScope.launch {
            try {
                performSave(s, route)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update { it.copy(saveFailed = true) }
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    private suspend fun performSave(snapshot: PlanDetailUiState, route: PlannedRouteEntity): Unit {
        var current = snapshot
        val outboundInputs = RouteInputs(snapshot.start, snapshot.end, snapshot.waypoints)
        if (plannedOutboundInputs != outboundInputs) {
            val chain = listOfNotNull(snapshot.start) + snapshot.waypoints + listOfNotNull(snapshot.end)
            _state.update { it.copy(planning = true) }
            val geometry = try {
                planOutbound(chain)
            } finally {
                _state.update { it.copy(planning = false) }
            }
            if (geometry == null) {
                _state.update { it.copy(planFailed = true) }
                return
            }
            current = current.copy(
                outboundPoints = geometry.points,
                outboundDistM = geometry.distanceM,
                outboundDurS = geometry.durationS,
            )
            plannedOutboundInputs = outboundInputs
        }

        // “重新规划去程”可能已先更新折线；原路返回始终跟随当前去程，保存时再同步一次。
        if (returnFollowsOutbound && current.returnPoints.isNotEmpty() &&
            current.returnPoints != current.outboundPoints.reversed()
        ) {
            current = current.copy(
                returnPoints = current.outboundPoints.reversed(),
                returnDistM = current.outboundDistM,
                returnDurS = current.outboundDurS,
            )
            if (current.start != null && current.end != null) {
                plannedReturnInputs = current.end to current.start
            }
            publishGeometry(current)
        }

        val returnStart = current.end
        val returnEnd = current.start
        if (current.returnPoints.size >= 2 && returnStart != null && returnEnd != null &&
            plannedReturnInputs != (returnStart to returnEnd)
        ) {
            _state.update { it.copy(planning = true) }
            val path = try {
                walkRoutes(returnStart, returnEnd).firstOrNull()
            } finally {
                _state.update { it.copy(planning = false) }
            }
            if (path == null) {
                _state.update { it.copy(planFailed = true) }
                return
            }
            current = current.copy(
                returnPoints = path.points,
                returnDistM = path.distanceM.toDouble(),
                returnDurS = path.durationS,
            )
            returnFollowsOutbound = false
            plannedReturnInputs = returnStart to returnEnd
            publishGeometry(current)
        }

        val outPts = current.outboundPoints.map { LatLngValue(it.latitude, it.longitude) }
        val retPts = current.returnPoints.map { LatLngValue(it.latitude, it.longitude) }
        val outMetrics = evaluateOrNull(outPts)
        val retMetrics = if (retPts.size >= 2) evaluateOrNull(retPts) else null
        val outLeg = legOf(
            type = "OUTBOUND",
            points = current.outboundPoints,
            dist = current.outboundDistM,
            dur = current.outboundDurS,
            metrics = outMetrics,
            route = route,
        )
        val retLeg = if (retPts.size >= 2) {
            legOf(
                type = "RETURN",
                points = current.returnPoints,
                dist = current.returnDistM,
                dur = current.returnDurS,
                metrics = retMetrics,
                route = route,
            )
        } else {
            null
        }
        val legs = listOfNotNull(outLeg, retLeg) + originalLegs.filter {
            it.id != originalOutboundLegId && it.id != originalReturnLegId
        }
        val waypoints = waypointsForSave(current.waypoints, outLeg.id, retLeg?.id)
        fun sumOrNull(values: List<Double?>): Double? {
            val available = values.filterNotNull()
            return if (available.isEmpty()) null else available.sum()
        }
        val updated = route.copy(
            totalDistanceM = legs.sumOf { it.distanceM },
            totalAscentM = sumOrNull(legs.map { it.ascentM }),
            totalDescentM = sumOrNull(legs.map { it.descentM }),
        )
        routeDao.replaceLegsWaypointsAndSave(updated, legs, waypoints)
        original = updated
        originalLegs = legs
        originalOutboundLegId = outLeg.id
        originalReturnLegId = retLeg?.id
        originalWaypoints = waypoints
        // 保存时的评估结果同步暴露到 UiState（与段概要同一口径）
        applyMetrics(outMetrics, retMetrics)
        _state.update { it.copy(dirty = false) }
    }

    private fun publishGeometry(s: PlanDetailUiState): Unit {
        _state.update {
            it.copy(
                outboundPoints = s.outboundPoints,
                outboundDistM = s.outboundDistM,
                outboundDurS = s.outboundDurS,
                returnPoints = s.returnPoints,
                returnDistM = s.returnDistM,
                returnDurS = s.returnDurS,
            )
        }
    }

    private fun legOf(
        type: String,
        points: List<LatLng>,
        dist: Double,
        dur: Long,
        metrics: RouteMetrics?,
        route: PlannedRouteEntity,
    ): PlannedLegEntity {
        val simplified = PolylineSimplifier.simplify(
            points.map { LatLngValue(it.latitude, it.longitude) },
            POLYLINE_EPSILON_M,
        )
        return PlannedLegEntity(
            id = UUID.randomUUID().toString(),
            plannedRouteId = route.id,
            legType = type,
            distanceM = dist,
            // H-06：高程不可用落 null，绝不编造；difficulty 由距离+爬升重评
            ascentM = metrics?.ascentM,
            descentM = metrics?.descentM,
            estimatedMin = ceil(dur / 60.0).toInt(),
            difficulty = metrics?.let { mm ->
                mm.ascentM?.let { asc -> RouteEvaluator.difficultyOf(mm.distanceM, asc).name }
            },
            polylineJson = PolylineJson.encode(simplified),
        )
    }

    /** 编辑后的去程途经点按新 outbound legId 重挂；返程途经点按明确旧 legId 映射保留。 */
    private fun waypointsForSave(
        points: List<LatLng>,
        outboundLegId: String,
        returnLegId: String?,
    ): List<PlannedWaypointEntity> {
        val previousOutbound = originalWaypoints
            .filter { it.legId == originalOutboundLegId }
            .sortedWith(compareBy<PlannedWaypointEntity> { it.orderIndex }.thenBy { it.id })
        val usedWaypointIds = mutableSetOf<String>()
        val editedOutbound = points.mapIndexed { index, point ->
            val previous = previousOutbound.firstOrNull {
                it.id !in usedWaypointIds && it.latitude == point.latitude && it.longitude == point.longitude
            }?.also { usedWaypointIds += it.id }
            PlannedWaypointEntity(
                id = previous?.id ?: UUID.randomUUID().toString(),
                legId = outboundLegId,
                orderIndex = index,
                latitude = point.latitude,
                longitude = point.longitude,
                name = previous?.name,
                source = previous?.source ?: "MANUAL",
            )
        }
        val preservedReturn = if (returnLegId == null || originalReturnLegId == null) {
            emptyList()
        } else {
            originalWaypoints
                .filter { it.legId == originalReturnLegId }
                .map { it.copy(legId = returnLegId) }
        }
        val unmanagedLegIds = originalLegs
            .filter { it.id != originalOutboundLegId && it.id != originalReturnLegId }
            .map { it.id }
            .toSet()
        val preservedUnmanaged = originalWaypoints.filter { it.legId in unmanagedLegIds }
        return editedOutbound + preservedReturn + preservedUnmanaged
    }

    private suspend fun evaluateOrNull(points: List<LatLngValue>): RouteMetrics? = try {
        RouteEvaluator.evaluate(points, queryElevation)
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        null
    }

    private data class RouteInputs(
        val start: LatLng?,
        val end: LatLng?,
        val waypoints: List<LatLng>,
    )

    private data class RouteGeometry(
        val points: List<LatLng>,
        val distanceM: Double,
        val durationS: Long,
    )

    companion object {
        /** 与 PlanViewModel 同参：途经点上限 50（F-PLAN-28）、抽稀 ε（DEV §4.5） */
        const val MAX_WAYPOINTS = 50
        const val POLYLINE_EPSILON_M = 8.0
    }
}