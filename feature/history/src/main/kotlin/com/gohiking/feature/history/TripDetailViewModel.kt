package com.gohiking.feature.history

import timber.log.Timber

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.common.geo.PolylineSimplifier
import com.gohiking.core.data.media.MediaRepository
import com.gohiking.core.data.media.MediaTripMatcher
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.data.stats.GainSplit
import com.gohiking.core.data.stats.KmSplit
import com.gohiking.core.data.stats.Legs
import com.gohiking.core.database.dao.BlindWalkDao
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.MediaIndexEntity
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.data.repository.HealthSummaryBySource
import com.gohiking.core.wearable.domain.HealthSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

/**
 * 行程详情（P-11 的 M1 最小切片，F-HIS-20~22/26/27/30）。
 * - trip 订阅 Flow：重命名 / 编辑备注后自动刷新（F-HIS-20 名称可编辑）；
 * - 点 / 标记 / 上下山切分一次拉取：渲染层抽稀（DEV 决策 11，数据库永远原始点）；
 * - legs 无登顶点为 null（F-REC-37），界面显示「没有登顶标记」。
 *
 * v0.7 补齐：关联计划（名称 + 蓝线）、盲步目标信息、盲步低精度点补绘、GPX 开关。
 * DAO / Settings 全部由可选参数注入（默认 null → 对应能力优雅降级，绝不崩溃）。
 */
data class TripDetailUiState(
    val trip: TripEntity? = null,
    val loading: Boolean = true,
    /** 渲染用轨迹：每 segment 一条折线（普通记录 quality==0；盲步含 quality==1，抽稀后），跨段绝不连线 */
    val segments: List<List<LatLngValue>> = emptyList(),
    val markers: List<MarkerEntity> = emptyList(),
    val legs: Legs? = null,
    /** F-HIS-23 海拔曲线（累计距离 m, 海拔 m），抽稀降采样后 ≤600 点 */
    val altitudeSeries: List<Pair<Double, Double>> = emptyList(),
    /** F-HIS-25 分段表 */
    val kmSplits: List<KmSplit> = emptyList(),
    val gainSplits: List<GainSplit> = emptyList(),
    /**
     * F-HIS-28 / F-MEDIA-40 照片缩略图条。
     * null = 无媒体权限（整段隐藏，不打扰）；非 null = 权限已授（可能为空列表 = 无关联照片）。
     */
    val photos: List<MediaIndexEntity>? = null,
    /** N-33：行程不存在（tripId 无效 / 已被导入 OVERWRITE 替换）。此前缺这个终态，
     *  页面会永远停在「加载中…」或标题栏下方一片空白。 */
    val notFound: Boolean = false,
    /** 关联计划名（hist_plan_linked）；null = 未关联计划或计划已删除 */
    val plannedRouteName: String? = null,
    /** 关联计划蓝线：每个 leg 一条折线（解码 polylineJson），与红色轨迹同屏 */
    val plannedSegments: List<List<LatLngValue>> = emptyList(),
    /** 是否存在盲步记录（blind_walk 行） */
    val hasBlindWalk: Boolean = false,
    /** 盲步目标地点名；null / 空白 → 界面用 hist_blind_unknown */
    val blindTargetLabel: String? = null,
    /** 盲步目标坐标（GCJ-02） */
    val blindTargetLat: Double? = null,
    val blindTargetLng: Double? = null,
    /** GPX 导出入口开关：设置 ioExtraFormats 含 GPX；读不到设置时保持默认 true（默认显示） */
    val gpxEnabled: Boolean = true,
    /**
     * 健康数据汇总（WEARABLE §9.5）。
     *
     * **null = 该行程没有健康样本 ⇒ 界面整块不画**（不留空壳、不显示「—」）。
     */
    val healthSummary: HealthSummary? = null,
    /**
     * **按来源分组**的健康统计（PRD `F-WEAR-25`「按来源分组统计」—— **权威口径**）。
     *
     * ⚠⚠ **审查修复：SPC-7-04** —— 此前这个分组数据**只在数据层存在、界面零消费**
     *   ⇒ ⇒ 界面只能拿**扁平汇总**（`healthSummary`）⇒ ⇒ 多源并存时
     *   详情页显示的是「**当前生效源**」那一份（⚠ 另一份来源被整个藏起来）。
     *
     * ⚠⚠ **空列表 = 读不到分组数据**（⚠ 或该行程没有样本）⇒ ⇒ 界面**退回扁平汇总**
     *   （⚠ **不编造**分组数据 ⇒ 拿不到就退化，不是填一份假的）。
     */
    val healthSummaryBySource: List<HealthSummaryBySource> = emptyList(),
)

class TripDetailViewModel(
    private val repo: TripRepository,
    private val mediaRepository: MediaRepository,
    private val tripId: String,
    /** 应用级 context 由壳层传入（media 权限与 MediaStore 访问用）；history 模块不引 Hilt */
    private val appContext: android.content.Context,
    /** 只读 DAO / 设置，由接线层注入；不传则对应能力降级（计划/盲步信息省略、缩略图占位） */
    private val blindWalkDao: BlindWalkDao? = null,
    private val plannedRouteDao: PlannedRouteDao? = null,
    private val settingsRepository: SettingsRepository? = null,
    /** 健康数据（WEARABLE §9.5）：取不到 / 没有样本 ⇒ 概览 Tab 不显示该区块。 */
    private val healthRepository: HealthRepository? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(TripDetailUiState())
    val state: StateFlow<TripDetailUiState> = _state.asStateFlow()

    /**
     * N-56：删除完成的导航事件（F-HIS-30 删除后回列表）。
     *
     * 此前它是 state 里的一个**粘性布尔** `deleted`。本 VM 以 `tripId` 为 key 常驻
     * Activity 的 ViewModelStore，于是：打开行程 A → 删除 → `deleted=true` → 回列表，
     * 但 VM(A) 留在 store 里没被清除；下次再打开同一个 tripId（通知深链、导入覆盖后重进）
     * 会命中**同一个实例**，`init` 不会重跑，而 `deleted` 仍是 true ——
     * 组合体一挂上就立刻触发 `onDeleted()`，页面**秒退**，用户根本看不到内容。
     *
     * 改成一次性事件流：SharedFlow 无 replay，复用 VM 时不会重放历史事件。
     */
    private val _deletedEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val deletedEvent: SharedFlow<Unit> = _deletedEvent.asSharedFlow()

    /**
     * N-25：详情页 init 里的 DB 读取、重命名 / 备注 / 删除的写入，此前全都是裸
     * `viewModelScope.launch`，Room 抛一次（磁盘满、外键、IO 错误）就会打到全局
     * CoroutineExceptionHandler → 未捕获异常 → 崩溃。统一兜底。
     */
    private fun safeLaunch(tag: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.e(t, "详情页操作失败：%s", tag)
            }
        }
    }

    init {
        viewModelScope.launch {
            // N-33：`loading = loading && t == null` 意味着行程不存在时 loading 永远为 true
            // → 页面永远显示「加载中…」，没有超时、没有「记录不存在」、没有返回引导。
            // Room 的可空查询首帧一定会到达（null 或实体），因此首帧后即可给出终态。
            // N-25：订阅流本身也要兜底，否则一次 DB 错误会让整个 VM scope 失效
            try {
                repo.observeById(tripId).collect { t ->
                    _state.update { it.copy(trip = t, loading = false, notFound = t == null) }
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.e(t, "行程订阅失败 tripId=%s", tripId)
                _state.update { it.copy(loading = false) }
            }
        }
        // GPX 入口开关随设置变化（F-IO-04）；未注入 SettingsRepository 时保持默认 true（默认显示）。
        if (settingsRepository != null) {
            viewModelScope.launch {
                try {
                    settingsRepository.settings.collect { s ->
                        _state.update { it.copy(gpxEnabled = isGpxExportEnabled(s.ioExtraFormats)) }
                    }
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    Timber.w(t, "设置订阅失败（GPX 入口保持默认显示）")
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // N-25：整段 DB 读取此前无任何兜底，Room 一次抛错就是崩溃
            try {
                loadDetailBody()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.e(t, "详情页数据加载失败 tripId=%s", tripId)
            }
        }
    }

    private suspend fun loadDetailBody() {
        val trip = repo.byId(tripId)
        val walkType = trip?.walkType ?: "NORMAL"
        val allPts = repo.pointsOf(tripId)
        // 统计 / 照片匹配口径不变：只取 quality==0（chartSeries、kmSplits 走仓库同一口径）
        val basePts = allPts.filter { it.quality == 0 }
        // 绘制口径：盲步纳入 quality==1 低精度点（只影响地图，不改任何数字）
        val drawPts = allPts.filter { includeTrackPointForDraw(it.quality, walkType) }
        val segs = ArrayList<List<LatLngValue>>()
        var i = 0
        while (i < drawPts.size) {
            var j = i
            while (j < drawPts.size && drawPts[j].segmentIndex == drawPts[i].segmentIndex) j++
            val simplified = PolylineSimplifier.simplify(
                drawPts.subList(i, j).map { LatLngValue(it.latitude, it.longitude) },
                RENDER_EPSILON_M, // 详情页静态渲染固定容差；按缩放联动抽稀属 M4（DEV §4.5）
            )
            if (simplified.size >= 2) segs.add(simplified)
            i = j
        }
        val markers = repo.markersOf(tripId)
        val legs = repo.legs(tripId)
        val altitudeSeries = repo.chartSeries(tripId)
            .mapNotNull { row ->
                val alt = row.altitude
                val dist = row.distanceM
                if (alt != null && dist != null) dist to alt else null
            }
            .downsample(MAX_CHART_POINTS)
        val km = repo.kmSplits(tripId)
        val gain = repo.gainSplits(tripId)

        // 关联计划名 + 计划蓝线（plannedRouteDao 只读；未注入或读取失败时优雅降级为不显示）
        var planName: String? = null
        var planSegs: List<List<LatLngValue>> = emptyList()
        val routeId = trip?.plannedRouteId
        if (routeId != null && plannedRouteDao != null) {
            val withLegs = runCatching { plannedRouteDao?.withLegs(routeId) }
                .onFailure { Timber.w(it, "计划线路读取失败 routeId=%s", routeId) }
                .getOrNull()
            if (withLegs != null) {
                planName = withLegs.route.name
                planSegs = withLegs.legs.mapNotNull { leg ->
                    runCatching { PolylineJson.decode(leg.polylineJson) }
                        .onFailure { Timber.w(it, "计划 leg 折线解码失败") }
                        .getOrNull()
                        ?.takeIf { it.size >= 2 }
                }
            }
        }

        // 盲步目标（blindWalkDao 只读；未注入或读取失败时优雅降级为不显示）
        var hasBlind = false
        var blindLabel: String? = null
        var blindLat: Double? = null
        var blindLng: Double? = null
        if (blindWalkDao != null) {
            val blind = runCatching { blindWalkDao?.byTripId(tripId) }
                .onFailure { Timber.w(it, "盲步信息读取失败 tripId=%s", tripId) }
                .getOrNull()
            if (blind != null) {
                hasBlind = true
                blindLabel = blind.targetLabel
                blindLat = blind.targetLat
                blindLng = blind.targetLng
            }
        }

        // 健康数据（WEARABLE §9.5）：查询时聚合；**没有样本 ⇒ null ⇒ 整块不画**。
        // ⚠ 读失败绝不拖垮详情页（与既有 DAO 兜底同口径）。
        val healthSummary = healthRepository?.let { repo ->
            runCatching { repo.healthSummary(tripId) }
                .onFailure { Timber.w(it, "健康数据汇总读取失败 tripId=%s", tripId) }
                .getOrNull()
        }
        // ⚠⚠ **审查修复：SPC-7-04** —— **按来源分组**的统计也要读（PRD `F-WEAR-25`）
        //   ⇒ ⇒ 详情页能显示「**每个来源各自的**统计」（⚠ 绝不混算成用户没测过的平均值）。
        // ⚠ 读失败 ⇒ **空列表**（⚠ 界面退回扁平汇总 ⇒ **不编造**分组数据）。
        val healthSummaryBySource = healthRepository?.let { repo ->
            runCatching { repo.healthSummaryBySource(tripId) }
                .onFailure { Timber.w(it, "健康数据按来源分组统计读取失败 tripId=%s", tripId) }
                .getOrDefault(emptyList())
        } ?: emptyList()

        _state.update {
            it.copy(
                segments = segs,
                markers = markers,
                legs = legs,
                altitudeSeries = altitudeSeries,
                kmSplits = km,
                gainSplits = gain,
                plannedRouteName = planName,
                plannedSegments = planSegs,
                hasBlindWalk = hasBlind,
                blindTargetLabel = blindLabel,
                blindTargetLat = blindLat,
                blindTargetLng = blindLng,
                healthSummary = healthSummary,
                healthSummaryBySource = healthSummaryBySource,
            )
        }
        loadPhotos(basePts)
    }

    /**
     * F-HIS-28 / F-MEDIA-40 照片条：
     * 1) 无媒体权限 → photos = null，照片区整段隐藏（权限引导在照片地图页 P-12，详情页静默）；
     * 2) 有权限 → 先增量扫描（F-MEDIA-09，幂等），再按 F-MEDIA-41/43 判定加载关联照片。
     */
    private suspend fun loadPhotos(points: List<com.gohiking.core.database.entity.TrackPointEntity>) {
        if (!mediaRepository.hasMediaAccess(appContext)) {
            _state.update { it.copy(photos = null) }
            return
        }
        runCatching { mediaRepository.rescan(appContext) }
            .onFailure { Timber.w(it, "媒体增量扫描失败") }
        // H-13：此前直接读 _state.value.trip，而 trip 由另一个协程的 observeById 写入，
        // 两者无同步 —— IO 太快时 trip 还是 null，照片条就永久不显示且无重试。
        // 改为直接向仓库取一次（repo 已有 byId），拿不到就等 flow 的首个非空值。
        var trip = repo.byId(tripId)
        if (trip == null) {
            withTimeoutOrNull(LOAD_TRIP_TIMEOUT_MS) {
                repo.observeById(tripId).first { it != null }
            }?.let { trip = it }
        }
        val t = trip ?: return
        // ⚠ 审查修复：STD-4-03 —— `endTime` 非空 ⇒ 原来的 `?:` 两段是**不可达的死代码**
        //   （detekt UnreachableCode）⇒ 简化。
        val end = t.endTime
        // M：photosForTrip 裸调用，MediaStore 异常会直接打到全局 handler
        val photos = runCatching {
            mediaRepository.photosForTrip(
                tripId = tripId,
                tripStartMs = t.startTime,
                tripEndMs = end,
                trackPointsGcj = points.map { MediaTripMatcher.TrackPointGcj(it.latitude, it.longitude) },
            )
        }.onFailure { Timber.w(it, "照片匹配失败") }.getOrDefault(emptyList())
        _state.update { it.copy(photos = photos) }
    }

    /** F-HIS-30 重命名 */
    fun rename(name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        safeLaunch("rename") { repo.rename(tripId, n) } // N-25
    }

    /** F-HIS-30 编辑备注 */
    fun updateNote(note: String) {
        safeLaunch("updateNote") { repo.updateNote(tripId, note.trim().ifEmpty { null }) } // N-25
    }

    /** F-HIS-30 删除（仓库层级联：点/标记/媒体引用随行程删） */
    fun delete() {
        safeLaunch("delete") { // N-25
            repo.delete(tripId)
            _deletedEvent.tryEmit(Unit) // N-56：一次性事件，不留在 state 里
        }
    }

    private companion object {
        const val RENDER_EPSILON_M = 12.0

        /** 图表点数上限（DEV §3.2：抽稀/降采样交给渲染层，1 万点塞进 Compose 会卡） */
        const val MAX_CHART_POINTS = 600

        /**
         * H-13：等待 trip 落库的超时。`repo.byId()` 取不到时退化为等 flow 首个非空值，
         * 超时即放弃照片匹配（不阻塞详情页）。
         */
        const val LOAD_TRIP_TIMEOUT_MS = 5_000L
    }
}

/** 等距降采样：保留首尾点，中间隔 n 取 1（O(n)，曲线形状基本不变） */
private fun List<Pair<Double, Double>>.downsample(maxPoints: Int): List<Pair<Double, Double>> {
    if (size <= maxPoints) return this
    val step = size.toDouble() / maxPoints
    val out = ArrayList<Pair<Double, Double>>(maxPoints + 1)
    var i = 0.0
    while (i < size - 1) {
        out.add(this[i.toInt()])
        i += step
    }
    out.add(this[size - 1])
    return out
}
