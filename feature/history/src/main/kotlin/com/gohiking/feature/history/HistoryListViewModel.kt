package com.gohiking.feature.history

import timber.log.Timber

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.repository.TripRepository
import com.gohiking.core.database.dao.TrackPointDao
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.database.entity.TripSummaryRow
import com.gohiking.core.model.WalkType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** epoch millis → 本地时区格式化（DateTimeFormatter 线程安全） */
private fun formatEpoch(ms: Long, fmt: DateTimeFormatter): String =
    fmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/**
 * P-10 记录列表（DEV §5.2）。
 * - 列表 / 汇总 / 按月分组 / 名称搜索 / 删除（级联）；
 * - v0.7 补齐：真轨迹缩略图（TrackPointDao 抽稀后 ≤40 点）、多选批量导出（F-IO-02 / F-HIS-09）；
 * - `Open` 事件由空壳改为真实的一次性导航事件（SharedFlow），不再留 `-> Unit` 占位。
 */
data class TripRowUi(
    val id: String,
    val name: String,
    val dateText: String, // yyyy-MM-dd HH:mm（数字中立格式，M4 i18n 校对）
    val monthKey: String, // yyyy-MM，groupByMonth 时的分组键
    val distanceText: String,
    val durationText: String,
    /** 爬升文案；**null = 无可信数据**（UI 显示「—」，绝不渲染成 0 m）。 */
    val ascentText: String?,
    val paceText: String?, // null → 「—」（F-HIS-34）
    val isBlind: Boolean = false, // 盲步记录（列表角标，盲步 F-BLIND-18）
    /** 真实轨迹抽稀后的缩略图折线（lat,lng 交替）；空 = 无轨迹，UI 画占位灰线而不伪装 */
    val thumbPoints: List<Double> = emptyList(),
)

data class ListSummaryUi(
    val count: Int,
    val totalDistanceText: String,
    val totalDurationText: String,
    /** 合计爬升文案；**null = 无可信数据**（UI 显示「—」）。 */
    val totalAscentText: String?,
)

data class HistoryUiState(
    val trips: List<TripRowUi> = emptyList(),
    val summary: ListSummaryUi? = null,
    val groupByMonth: Boolean = true,
    val query: String = "",
    val empty: Boolean = true,
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    val swipedId: String? = null,
    /** 记录类型筛选（盲步 F-BLIND-18）：null = 全部；当前只提供「全部 / 盲步」 */
    val walkTypeFilter: WalkType? = null,
    /** 多选模式（F-HIS-09 / F-IO-02 批量导出） */
    val selectionMode: Boolean = false,
    /** 已选中的 tripId 集合 */
    val selectedIds: Set<String> = emptySet(),
)

sealed interface HistoryListEvent {
    /** 打开详情：VM 发一次性导航事件，Screen 收集后调 onOpenTrip（不再是空壳） */
    data class Open(val id: String) : HistoryListEvent

    data class Delete(val id: String) : HistoryListEvent
    data class Search(val q: String) : HistoryListEvent
    data object ToggleGroupByMonth : HistoryListEvent

    /** 切换记录类型筛选（null = 全部） */
    data class SetWalkTypeFilter(val type: WalkType?) : HistoryListEvent

    /** 进入多选模式；长按某行时顺带选中它（id 非空），顶部按钮进入则不带 id */
    data class EnterSelection(val id: String? = null) : HistoryListEvent

    /** 退出多选模式并清空选择 */
    data object CancelSelection : HistoryListEvent

    /** 切换单条选中状态 */
    data class ToggleSelect(val id: String) : HistoryListEvent

    /** 全选当前可见（过滤后）记录 */
    data object SelectAll : HistoryListEvent

    data object RetryLoad : HistoryListEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryListViewModel(
    private val repo: TripRepository,
    /** 只读 DAO（可选注入）：不传时 thumbPoints 为空，UI 显示占位灰线 */
    private val trackPointDao: TrackPointDao? = null,
) : ViewModel() {

    // N-07：缓存**原始 entity** 而不是已格式化的 TripRowUi。此前把 distanceText 等文案
    // 在 init 里一次性算好存进 StateFlow，单位设置变更后没有任何东西触发重算。
    private val rawTrips = MutableStateFlow<List<TripEntity>>(emptyList())
    private val rawSummary = MutableStateFlow<TripSummaryRow?>(null)
    private val query = MutableStateFlow("")
    /** 记录类型筛选（盲步 F-BLIND-18）：null = 全部 */
    private val walkTypeFilter = MutableStateFlow<WalkType?>(null)
    private val _state = MutableStateFlow(HistoryUiState())
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()

    /** 真缩略图缓存：tripId → 抽稀后 lat,lng 交替点（只取一次，重命名/单位变化不重复查库） */
    private val thumbCache = MutableStateFlow<Map<String, List<Double>>>(emptyMap())

    /** 一次性导航事件（无 replay，复用 VM 不重放历史） */
    private val _openTripEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openTripEvent: SharedFlow<String> = _openTripEvent.asSharedFlow()
    private val _deleteFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val deleteFailures: SharedFlow<Unit> = _deleteFailures.asSharedFlow()

    private var loadJob: kotlinx.coroutines.Job? = null

    private fun loadHistory() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            rawSummary.value = null
            _state.update { it.copy(loading = true, loadFailed = false, summary = null) }
            try {
                walkTypeFilter.flatMapLatest { type ->
                    val wire = type?.wire()
                    combine(
                        repo.observeFinishedByType(wire),
                        repo.observeSummaryByType(wire),
                    ) { trips, summary -> trips to summary }
                }.collect { (trips, summary) ->
                    rawTrips.value = trips
                    rawSummary.value = summary
                    _state.update { it.copy(loading = false) }
                    recompute()
                }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.w(t, "读取行程列表失败")
                _state.update { it.copy(loading = false, loadFailed = true) }
            }
        }
    }

    init {
        loadHistory()
        // N-07：订阅单位变化并重算全部文案。本 VM 挂在 Activity 的 ViewModelStore 上被复用，
        // 单位变更不会 recreate（只有语言变更才会），DB 也不会重新发射——不订阅就永远停在旧单位。
        viewModelScope.launch {
            DisplayUnitProvider.unitsFlow.collect { recompute() }
        }
        viewModelScope.launch {
            query.collect { q ->
                _state.update { it.copy(query = q) }
                recompute()
            }
        }
        // v0.7：真缩略图 —— 按 tripId 取原始点，抽稀后写入缓存并触发行重算。
        // 全取几千点只在 IO 线程做一次，UI 侧只拿到 ≤40 个点，避免列表卡顿。
        if (trackPointDao != null) {
            viewModelScope.launch {
                rawTrips.collect { trips ->
                    val todo = trips.filter { it.id !in thumbCache.value }
                    if (todo.isEmpty()) return@collect
                    val built: Map<String, List<Double>> = withContext(Dispatchers.IO) {
                        val map = LinkedHashMap<String, List<Double>>(todo.size)
                        for (t in todo) {
                            // suspend 调用直接位于 withContext 的 suspend block 内（避免嵌套 inline lambda）
                            val pts = runCatching { trackPointDao.allOf(t.id) }
                                .onFailure { Timber.w(it, "缩略图轨迹点读取失败 tripId=%s", t.id) }
                                .getOrDefault(emptyList())
                            map[t.id] = buildThumbPoints(
                                pts.map { p -> p.latitude to p.longitude },
                                THUMB_MAX_POINTS,
                            )
                        }
                        map
                    }
                    thumbCache.update { it + built }
                    recompute()
                }
            }
        }
    }

    fun onEvent(event: HistoryListEvent) {
        when (event) {
            is HistoryListEvent.Open -> _openTripEvent.tryEmit(event.id) // 真实导航事件
            is HistoryListEvent.Delete -> viewModelScope.launch {
                try {
                    repo.delete(event.id)
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    Timber.w(t, "删除行程失败 tripId=%s", event.id)
                    _deleteFailures.tryEmit(Unit)
                } finally {
                    _state.update { it.copy(swipedId = null) }
                }
            }
            is HistoryListEvent.Search -> query.value = event.q
            HistoryListEvent.ToggleGroupByMonth ->
                _state.update { it.copy(groupByMonth = !it.groupByMonth) }
            is HistoryListEvent.SetWalkTypeFilter -> {
                walkTypeFilter.value = event.type
                _state.update { it.copy(walkTypeFilter = event.type) }
            }
            is HistoryListEvent.EnterSelection -> _state.update {
                it.copy(
                    selectionMode = true,
                    selectedIds = event.id?.let { id -> setOf(id) } ?: emptySet(),
                )
            }
            HistoryListEvent.CancelSelection -> _state.update {
                it.copy(selectionMode = false, selectedIds = emptySet())
            }
            is HistoryListEvent.ToggleSelect -> _state.update {
                it.copy(selectedIds = toggleSelection(it.selectedIds, event.id))
            }
            HistoryListEvent.SelectAll -> _state.update {
                it.copy(selectedIds = selectAllIds(visibleTrips().map { t -> t.id }))
            }
            HistoryListEvent.RetryLoad -> loadHistory()
        }
    }

    /** 当前可见（名称搜索后）的原始行程，供列表与「全选」共用同一口径 */
    private fun visibleTrips(): List<TripEntity> {
        val q = query.value.trim()
        return if (q.isEmpty()) {
            rawTrips.value
        } else {
            rawTrips.value.filter { it.name.contains(q, ignoreCase = true) }
        }
    }

    /** 名称包含（不区分大小写）；分组与否不影响 trips 顺序（startTime DESC，UI 渲染时分组） */
    private fun recompute() {
        val rows = visibleTrips().map { it.toRowUi() }
        val summary = rawSummary.value?.toUi()
        _state.update {
            it.copy(
                trips = rows,
                empty = rows.isEmpty(),
                summary = summary,
            )
        }
    }

    private fun TripEntity.toRowUi(): TripRowUi = TripRowUi(
        id = id,
        name = name,
        dateText = formatEpoch(startTime, DATE_FORMAT),
        monthKey = formatEpoch(startTime, MONTH_FORMAT),
        distanceText = Formatters.distanceText(distanceM),
        durationText = Formatters.durationText(durationSec),
        ascentText = Formatters.metersText(totalAscentM),
        paceText = Formatters.paceText(avgPaceSecPerKm),
        isBlind = WalkType.fromWire(walkType) == WalkType.BLIND,
        thumbPoints = thumbCache.value[id].orEmpty(),
    )

    private fun TripSummaryRow.toUi(): ListSummaryUi = ListSummaryUi(
        count = c,
        totalDistanceText = Formatters.distanceText(d),
        totalDurationText = Formatters.durationText(t),
        totalAscentText = Formatters.metersText(a),
    )

    private companion object {
        // DateTimeFormatter 线程安全且不可变，无需 ThreadLocal（K2 起 SimpleDateFormat?.get() 可空告警）
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
        val MONTH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT)
    }
}
