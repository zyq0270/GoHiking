package com.gohiking.feature.blindwalk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.common.format.DisplayUnitProvider
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.data.recording.BlindContext
import com.gohiking.core.data.recording.RecordingSession
import com.gohiking.core.data.recording.SessionState
import com.gohiking.core.data.recording.TripDraft
import com.gohiking.core.data.stats.TripStatsCalculator
import com.gohiking.core.datastore.AppSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.map.search.AmapSearchClient
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.RouteTurn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 盲步行走页状态（P-19，盲步设计文档 §6.7）。
 *
 * ## 数据来源纪律（§6.7「数据来源纪律」表）
 * | 数据 | 来源 | 本类**不做**的事 |
 * | --- | --- | --- |
 * | 剩余距离 / 方位角 | `RecordingSession.state` | 不自己订阅 `LocationProvider` 算第二份 |
 * | 已走距离 / 时长 | `RecordingSession.state` | 不自己计时 |
 * | 语音开关 / 是否显示底图 | `SettingsRepository.settings` | 不存本地副本 |
 * | 目标坐标 | `RecordingSession.state` 的 `blindContext` | 不自己持有 |
 *
 * 单位切换（F-SET-02 / §8.2「单位切换」）通过订阅 [DisplayUnitProvider.unitsFlow] 触发重算，
 * 因此剩余距离在设置改为英里后**立即**变 `mi`，无需重启。
 */
data class BlindWalkUiState(
    /** 是否处于盲步行走中（会话非 Idle） */
    val active: Boolean = false,
    /** 是否已暂停 */
    val paused: Boolean = false,
    /** 剩余直线距离（已按当前单位格式化） */
    val remainingDistanceText: String = "",
    /** 目标相对**设备朝向**的角度（度，-180~+180）；null = 罗盘不可用 */
    val relativeBearingDeg: Double? = null,
    /** 目标相对**正北**的方位角（度，0–360）；罗盘不可用时的降级展示 */
    val absoluteBearingDeg: Double = 0.0,
    /** 已走距离（已按当前单位格式化）；盲步有折线时是沿路线前进量 */
    val walkedDistanceText: String = "",
    /** 是否有可用规划折线（箭头沿路线指引） */
    val routeAvailable: Boolean = false,
    /** 前方第一个转弯 */
    val routeTurn: RouteTurn = RouteTurn.STRAIGHT,
    /** 到该转弯点的距离（米） */
    val distanceToTurnM: Double = 0.0,
    /** 是否已偏离路线 */
    val offRoute: Boolean = false,
    /** 横向偏离距离（米） */
    val offRouteM: Double = 0.0,
    /** 运动时长 `h:mm:ss` */
    val elapsedText: String = "0:00:00",
    /** 累计爬升（已按当前单位格式化）；来自 `SessionState.Active.ascentM`，与落库同源同口径 */
    val ascentText: String = "",
    /** 平均配速；null = 不可用（距离 < 50 m，界面显示「--」） */
    val avgPaceText: String? = null,
    /** 语音播报开关（跟随设置项实时生效） */
    val voiceEnabled: Boolean = true,
    /** 是否显示底图（`blind_show_map`；默认**关闭** —— 底图会暴露位置，关闭时才是真盲步；
     *  关闭也不创建 MapView，省电） */
    val showMap: Boolean = false,
    /** 设备是否有方向传感器（决定「相对箭头」还是「绝对方位角 + 文字」降级） */
    val compassAvailable: Boolean = false,
    /** 是否已到达揭晓 */
    val revealed: Boolean = false,
    /** 目标坐标（GCJ-02）；仅揭晓面板使用，行走页**不得**展示 */
    val targetLat: Double? = null,
    val targetLng: Double? = null,
    /** 目标名（生成时拿到的 POI 名，可能为 null → 揭晓时走逆地理） */
    val targetLabel: String? = null,
)

/**
 * 盲步行走页 ViewModel。
 *
 * 本项目**没有** `UiEvent` / `UiEffect` 基类（DEV §5.1 描述的是设计稿形态），
 * 实际范式是「单个 `data class XxxUiState` + `StateFlow` + ViewModel 暴露普通方法」，
 * 一次性 UI 效果（Toast / 弹窗）放在 Screen 局部状态。
 */
class BlindWalkViewModel(
    private val session: RecordingSession,
    private val settingsRepository: SettingsRepository,
    /** 逆地理解析（揭晓面板的地点名）；`core:map` 无 Hilt，客户端由调用方构造传入 */
    private val searchClient: AmapSearchClient,
) : ViewModel() {

    private val _state = MutableStateFlow(BlindWalkUiState())
    val state: StateFlow<BlindWalkUiState> = _state.asStateFlow()

    /** 行走轨迹（quality==2 的异常速度点才丢；低精度点也要画 —— 户外一段路可能整段 quality=1）；揭晓面板的缩略图用 */
    private val _walkedPath = MutableStateFlow<List<LatLngValue>>(emptyList())
    val walkedPath: StateFlow<List<LatLngValue>> = _walkedPath.asStateFlow()

    /**
     * 已走轨迹的**分段**版本（底图折线用）。
     *
     * 为什么需要分段版：暂停一次后 `segmentIndex` +1，跨段的两个点**不能**用直线连起来 ——
     * 连起来等于凭空多走了一段（DEV §4.5 规则表：跨 segment 不合并）。
     * 分段规则与 `RecordingScreen` 的折线分段一致：按 `sample.segmentIndex` 分组，段内按采样顺序排列。
     *
     * 与 [walkedPath] 的分工：后者是**扁平**列表（揭晓缩略图只关心「走过的所有点」），
     * 前者是**分段**列表（底图要按段画折线）。
     */
    private val _walkedPathSegments = MutableStateFlow<List<List<LatLngValue>>>(emptyList())
    val walkedPathSegments: StateFlow<List<List<LatLngValue>>> = _walkedPathSegments.asStateFlow()

    /** 揭晓地点名（逆地理解析结果 / 目标自带 POI 名）；null → UI 显示「未知地点」 */
    private val _revealPlaceName = MutableStateFlow<String?>(null)
    val revealPlaceName: StateFlow<String?> = _revealPlaceName.asStateFlow()

    /** 当前累积轨迹所属的行程（换场时清空） */
    private var pathTripId: String? = null

    /** 段内累积点（只有最后一段还在增长；前面的段一旦封段就再也不会变） */
    private val segmentPoints = mutableListOf<MutableList<LatLngValue>>()

    /** 已发布的分段快照（只重新冻结最后一段，其余沿用旧快照 → 每秒不必全量拷贝） */
    private var segmentSnapshot: List<List<LatLngValue>> = emptyList()

    /** 当前累积到的段号（-1 = 还没有任何点） */
    private var accumulatedSegment = -1

    /** 当前会话的行程 id（换场时清空揭晓地点名） */
    private var currentTripId: String? = null

    /** 已发起过逆地理的行程（每场只解析一次） */
    private var revealTripId: String? = null

    init {
        // 会话状态 + 设置 + 单位，三者任一变化都重算（单位切换必须即时生效）
        viewModelScope.launch {
            combine(session.state, settingsRepository.settings, DisplayUnitProvider.unitsFlow) { s, settings, _ ->
                Triple(s, settings, Unit)
            }.collect { (s, settings, _) -> recompute(s, settings) }
        }
        // 轨迹累积（揭晓缩略图 + 底图折线）。samples 是无 replay 的 SharedFlow，
        // 因此只能在**页面存活期间**累积 —— 盲步行走页从开始就常驻，语义正好吻合。
        viewModelScope.launch {
            session.samples.collect { sample ->
                // 只丢异常速度点（2）；低精度点（1）也必须画 —— 否则户外整段 quality=1 时轨迹一条线都没有
                if (sample.quality == 2) return@collect
                if (pathTripId != sample.tripId) {
                    pathTripId = sample.tripId
                    resetWalkedPath()
                }
                val point = LatLngValue(sample.lat, sample.lng)
                _walkedPath.value = _walkedPath.value + point
                appendToSegment(sample.segmentIndex, point)
            }
        }
    }

    /** 换场清空：扁平轨迹与分段轨迹一起清（否则会画出上一场的路） */
    private fun resetWalkedPath() {
        _walkedPath.value = emptyList()
        _walkedPathSegments.value = emptyList()
        segmentPoints.clear()
        segmentSnapshot = emptyList()
        accumulatedSegment = -1
    }

    /**
     * 把一个采样点并入它所属的段。
     *
     * 分段规则（与 `RecordingScreen` 一致）：`segmentIndex` 变大 = 新的一段（暂停一次 +1），
     * 段内点按采样顺序追加；**跨段不连线**（DEV §4.5：跨 segment 不合并）。
     *
     * 发布策略：只把**最后一段**重新冻结成不可变列表，前面的段沿用旧快照 ——
     * 段已经封段就不会再变，没必要每秒全量拷贝一遍（长走时点位可达数千）。
     */
    private fun appendToSegment(segmentIndex: Int, point: LatLngValue) {
        if (segmentPoints.isEmpty() || segmentIndex > accumulatedSegment) {
            // 新的一段（暂停一次后 resume → segmentIndex +1）
            accumulatedSegment = segmentIndex
            segmentPoints.add(mutableListOf())
        }
        segmentPoints.last().add(point)
        val snapshot = ArrayList<List<LatLngValue>>(segmentPoints.size)
        for (i in segmentPoints.indices) {
            snapshot += if (i == segmentPoints.size - 1) {
                segmentPoints[i].toList()
            } else {
                segmentSnapshot.getOrElse(i) { segmentPoints[i].toList() }
            }
        }
        segmentSnapshot = snapshot
        _walkedPathSegments.value = snapshot
    }

    private fun recompute(s: SessionState, settings: AppSettings) {
        val active = s as? SessionState.Active
        val blind = active?.blindContext
        val routeAvailable = blind != null && blind.pathPoints.size >= 2
        // 换场（「再走一个」）时清掉上一场的揭晓地点名，否则面板会短暂显示上一个目标的名字
        if (active != null && active.tripId != currentTripId) {
            currentTripId = active.tripId
            _revealPlaceName.value = null
        }
        _state.value = BlindWalkUiState(
            active = active != null,
            paused = active != null && !active.isRecording,
            remainingDistanceText = if (active != null) {
                Formatters.distanceText(active.remainingDistanceM)
            } else {
                ""
            },
            relativeBearingDeg = active?.relativeBearingDeg,
            absoluteBearingDeg = active?.absoluteBearingDeg ?: 0.0,
            walkedDistanceText = if (active != null) {
                // 盲步有折线时用沿路线前进量（与 quality 无关），无折线退回 distanceM
                Formatters.distanceText(if (routeAvailable) active.walkedAlongRouteM else active.distanceM)
            } else {
                ""
            },
            routeAvailable = routeAvailable,
            routeTurn = active?.routeTurn ?: RouteTurn.STRAIGHT,
            distanceToTurnM = active?.distanceToTurnM ?: 0.0,
            offRoute = active?.offRoute ?: false,
            offRouteM = active?.offRouteM ?: 0.0,
            elapsedText = active?.let { Formatters.durationText(it.movingDurationSec) } ?: "0:00:00",
            // F-BLIND-11：爬升与均配速同源同口径 —— 爬升直接取 `SessionState.Active.ascentM`
            // （它就是 `statAccumulator.ascent`，与落库 `trip.totalAscentM` 同一个累加器）；
            // 配速走 `TripStatsCalculator` 的唯一实现，与记录页保存时的算法完全一致。
            ascentText = if (active != null) Formatters.metersText(active.ascentM) else "",
            avgPaceText = if (active != null) {
                Formatters.paceText(
                    TripStatsCalculator.avgPaceSecPerKm(active.distanceM, active.movingDurationSec),
                )
            } else {
                null
            },
            voiceEnabled = settings.blindVoiceEnabled,
            showMap = settings.blindShowMap,
            compassAvailable = active?.compassAvailable ?: false,
            revealed = active?.revealed ?: false,
            targetLat = blind?.targetLat,
            targetLng = blind?.targetLng,
            targetLabel = blind?.targetLabel,
        )
        // 到达揭晓：地点名解析一次（优先用生成时拿到的 POI 名，否则逆地理）
        if (active?.revealed == true && revealTripId != active.tripId) {
            revealTripId = active.tripId
            resolvePlaceName(blind)
        }
    }

    /**
     * 揭晓地点名：目标自带 POI 名优先；否则逆地理解析。
     * 解析失败返回 null → UI 显示「未知地点（坐标）」（A-7：不得留空）。
     */
    private fun resolvePlaceName(blind: BlindContext?) {
        viewModelScope.launch {
            val label = blind?.targetLabel
            if (!label.isNullOrBlank()) {
                _revealPlaceName.value = label
                return@launch
            }
            val lat = blind?.targetLat
            val lng = blind?.targetLng
            if (lat == null || lng == null) return@launch
            _revealPlaceName.value = try {
                searchClient.regeocode(lat, lng)
            } catch (t: Throwable) {
                null
            }
        }
    }

    /** 暂停 / 继续 */
    fun onTogglePause() {
        val s = session.state.value as? SessionState.Active ?: return
        if (s.isRecording) session.pause() else session.resume()
    }

    /** 语音开关（写设置项，RecordingSession 侧即时生效） */
    fun onToggleVoice() {
        val next = !_state.value.voiceEnabled
        viewModelScope.launch { settingsRepository.setBlindVoiceEnabled(next) }
    }

    /** 停止本次盲步（产出 draft，交由调用方决定保存 / 丢弃） */
    suspend fun stop(): TripDraft? = session.stop()

    /** 放弃本次盲步（丢弃已落库的轨迹点与标记） */
    suspend fun discard(draft: TripDraft) = session.discard(draft)

    /** 保存本次盲步 */
    suspend fun save(draft: TripDraft): Boolean = session.save(draft)
}
