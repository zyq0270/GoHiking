package com.gohiking.core.data.recording

import com.gohiking.core.data.blind.BlindSpokenMarks
import com.gohiking.core.data.stats.TripStatsCalculator
import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.location.geo.GeoMath
import com.gohiking.core.location.geo.RouteFollower
import com.gohiking.core.model.BlindTarget
import com.gohiking.core.model.LatLngValue
import com.gohiking.core.model.RouteTurn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 记录会话状态（DEV §6.1）。RECORDING / PAUSED / FINISHED 对应 DEV 冻结决策 13；
 * IDLE 是会话态，不落库。
 */
sealed interface SessionState {
    data object Idle : SessionState

    data class Active(
        val tripId: String,
        val name: String,
        val plannedRouteId: String?,
        val startedAtMs: Long,
        val currentSegment: Int, // 暂停一次 +1（resume 时增）
        val status: String, // RECORDING / PAUSED
        val distanceM: Double,
        val ascentM: Double,
        val descentM: Double,
        val maxAltitudeM: Double?,
        val minAltitudeM: Double?,
        val accumulatedPausedMs: Long,
        val pausedAtMs: Long?, // PAUSED 时的暂停起点
        val pointCount: Int,
        val currentAltitudeM: Double? = null, // AltitudeFuser 滤波输出；null → UI「—」
        /**
         * **海拔的来源**（wire 名：`BAROMETER_FUSED` / `GPS_ONLY` / `MANUAL_CALIBRATED`）。
         *
         * ⚠⚠ **审查修复：STD-7-08** —— 此前**界面**按「本机有没有气压计」**自己猜**来源
         *   ⇒ ⇒ **可能说谎**（气压计在、但 GPS 在用 ⇒ 界面仍写「气压融合」）
         *   ⇒ ⇒ 与本仓自订红线「**来源说谎了（比数值本身更糟）**」相悖。
         * ⇒ ⇒ 改由**数据层算出来**（`AltitudeFuser.source`）**如实发布**。
         *
         * ⚠ **null = 还没标定**（`AltitudeFuser.source` 在标定完成前是 `null` ⇒ PRD 4.4 降级链）
         *   ⇒ ⇒ 界面据此显示「来源未知」，**不猜**（⚠ 猜 = 编数据）。
         */
        val altitudeSource: String? = null,
        val stepCount: Int = -1, // 计步；-1 = 不可用（四级降级）
        // SENSOR_COUNTER / SENSOR_DETECTOR / ACCEL_ALGORITHM / WEARABLE / MANUAL / UNAVAILABLE
        val stepWire: String = "UNAVAILABLE",
        val alertsEnabled: Boolean = true, // F-ALERT-04：记录页提醒开关指示
        val markers: List<MarkerEntity> = emptyList(), // 记录中标记快照（F-ALERT-25/30 实时渲染）
        // —— 盲步（F-BLIND-15）——
        val walkType: String = "NORMAL", // NORMAL / BLIND（落库用 String，DEV §3.3）
        val blindContext: BlindContext? = null, // null = 普通记录
        val remainingDistanceM: Double = 0.0, // 沿路线剩余距离（盲步有折线时）；无折线退化为直线距离
        val relativeBearingDeg: Double? = null, // 目标相对**设备朝向**的角度；null = 罗盘不可用
        val absoluteBearingDeg: Double = 0.0, // 指向路线前方引导点的方位角（无折线时为目标点）
        val compassAvailable: Boolean = false, // 设备是否有方向传感器（盲步 F-BLIND-06 降级链）
        val revealed: Boolean = false, // 是否已到达揭晓
        // —— 盲步路线导航（F-BLIND-05 增补）——
        val routeAvailable: Boolean = false, // 盲步且有可用规划折线
        val walkedAlongRouteM: Double = 0.0, // 沿路线累计已走（与 quality 无关；页面「已走」用它）
        val offRoute: Boolean = false, // 横向偏离超过阈值
        val offRouteM: Double = 0.0, // 横向偏离距离
        val routeTurn: RouteTurn = RouteTurn.STRAIGHT, // 前方第一个转弯
        val distanceToTurnM: Double = 0.0, // 到该转弯点的距离
        // —— PRD v1.28 F-BLIND-05：主指标仍是 remainingDistanceM（沿路线剩余，导航口径），
        //    直线剩余降为副行；以下字段一律带默认值追加在末尾，不破坏任何 copy 调用点 ——
        val straightRemainingDistanceM: Double? = null, // 直线剩余（副行展示）；无目标点 → null
        val currentSpeedMps: Double? = null, // 当前速度；算不出 → null
        val avgPaceSecPerKm: Double? = null, // 平均配速；<50m 或运动时长 <=0 → null
        val deviceNoFix: Boolean = false, // 无有效定位（设备状态诊断）
        val serviceRecovering: Boolean = false, // 本次会话由 Service 自恢复启动（恢复竞态仲裁）
        val autoPaused: Boolean = false, // F-REC-10：本次暂停由「静止判定」自动触发（UI 据此换文案）
    ) : SessionState {
        val isRecording: Boolean get() = status == "RECORDING"
        val movingDurationSec: Long
            get() {
                val now = System.currentTimeMillis()
                val paused = accumulatedPausedMs + if (pausedAtMs != null) now - pausedAtMs else 0
                return ((now - startedAtMs - paused) / 1000).coerceAtLeast(0)
            }
        val totalDurationSec: Long get() = (System.currentTimeMillis() - startedAtMs) / 1000
    }

    data class Finished(val draft: TripDraft) : SessionState
}

/** 保存事务成功后的真实回执；Root 据此在后台错过 Finished 态时也能正确路由。 */
data class RecordingSaveReceipt(val sequence: Long, val tripId: String)

/**
 * stop / save / discard 共用的终态串行门；start 用非阻塞方式先占同一把锁，
 * 避免新会话与尚未完成的终态事务互相覆盖。单独抽出以便 JVM 测试并发语义。
 */
internal class SessionTerminalGate {
    private val mutex = Mutex()

    suspend fun <T> runTerminal(block: suspend () -> T): T = mutex.withLock { block() }

    fun tryStart(): Boolean = mutex.tryLock()

    fun finishStart() = mutex.unlock()
}

/**
 * 记录 / 恢复相关的可纯测判定逻辑（**零 Android 依赖**，供 JVM 单测直接调用）。
 *
 * 指标口径与落库保持一致：配速走 [TripStatsCalculator] 的唯一定义；速度取相邻有效点
 * 位移 / 时间；任何一项算不出都返回 null（绝不编造数值，UI 显示「—」）。
 */
object RecordingRules {
    /** 高精度采样间隔（ms；PRD 6.3.7） */
    const val SAMPLE_INTERVAL_NORMAL_MS = 1_000L

    /** 低电量 / 省电采样间隔（ms；PRD 6.3.7） */
    const val SAMPLE_INTERVAL_POWER_SAVE_MS = 3_000L

    /** 已结束的草稿必须先保存或丢弃，不能启动新会话时静默覆盖。 */
    fun canStart(state: SessionState): Boolean = state is SessionState.Idle

    /** 保存 / 丢弃只允许作用于当前 Finished 草稿，防止过期回调误删新会话数据。 */
    fun isCurrentFinishedDraft(state: SessionState, draft: TripDraft): Boolean =
        (state as? SessionState.Finished)?.draft?.trip?.id == draft.trip.id

    /** 揭晓完成以真实草稿字段为准，供 Activity 重建后恢复揭晓面板。 */
    fun isRevealedBlindDraft(draft: TripDraft?): Boolean = draft?.blindWalk?.revealedAt != null

    /**
     * 提醒总开关判定（F-ALERT-04/05）：合并「设置 masterEnabled」与「会话级开关」。
     * 两者都开才激活：设置里关掉总开关时会话级也无法强行打开（F-ALERT-05），
     * 记录页 setAlertsEnabled 可临时静默但不改写设置。抽成纯函数便于 JVM 单测。
     */
    fun alertsActive(settingMasterEnabled: Boolean, sessionSwitch: Boolean): Boolean =
        settingMasterEnabled && sessionSwitch

    /**
     * 省电采样判定（PRD 6.3.7）：设置省电 OR 低电量，任一为真即切 3s 档。
     * 把「设置省电」与「低电量（会话自读 / UI 传入）」两处状态合并为单一判定，
     * 避免多处各算一套互相打架；[sampleIntervalMs] 由此派生。
     */
    fun powerSavingActive(settingPowerSaving: Boolean, lowBattery: Boolean): Boolean =
        settingPowerSaving || lowBattery

    /** 低电量或省电设置开启 → 3000ms，否则 1000ms（判定统一走 [powerSavingActive]） */
    fun sampleIntervalMs(lowBattery: Boolean, powerSaveEnabled: Boolean): Long =
        if (powerSavingActive(settingPowerSaving = powerSaveEnabled, lowBattery = lowBattery)) {
            SAMPLE_INTERVAL_POWER_SAVE_MS
        } else {
            SAMPLE_INTERVAL_NORMAL_MS
        }

    /** 相邻有效点差分速度（m/s）；时间差 <=0 或位移非法时算不出 → null */
    fun currentSpeedMps(deltaMeters: Double, deltaMs: Long): Double? =
        // NaN（比较恒 false）/ +Inf（不 < POSITIVE_INFINITY）/ 负位移都算不出 → null
        if (deltaMs > 0 && deltaMeters >= 0.0 && deltaMeters < Double.POSITIVE_INFINITY) {
            deltaMeters / (deltaMs / 1000.0)
        } else {
            null
        }

    // ---- F-REC-10 自动暂停（纯判定，零 Android 依赖，供 JVM 单测）----

    /** 自动暂停判据里用的运动点（只收录 quality==0 的有效点） */
    data class MotionPoint(val tsMs: Long, val lat: Double, val lng: Double)

    /** 自动暂停判据的默认窗口（PRD F-REC-10：连续 60 秒） */
    const val AUTO_PAUSE_WINDOW_MS = 60_000L

    /** 自动暂停判据的累计位移上限（PRD F-REC-10：累计位移 < 5 米） */
    const val AUTO_PAUSE_MAX_DISPLACEMENT_M = 5.0

    /** 自动暂停判据的瞬时速度上限（PRD F-REC-10：瞬时速度 < 0.5 m/s） */
    const val AUTO_PAUSE_MAX_SPEED_MPS = 0.5

    /**
     * 是否应该自动暂停（F-REC-10）。
     *
     * PRD 判据：**连续 60 秒内累计位移 < 5 米 且 瞬时速度 < 0.5 m/s**。
     * 「累计位移」按窗口内相邻点距离**逐段累加**（不是首尾直线），否则原地绕小圈会被判成静止。
     *
     * 两个刻意的保守处理：
     * - 窗口**必须完整覆盖 60 秒**才判定，避免刚开始记录 2 秒就暂停（那是「还没动」不是「静止」）；
     * - 少于 2 个点 / 时间差为 0 → 一律 false（算不出就不动作，绝不编造）。
     */
    fun shouldAutoPause(
        points: List<MotionPoint>,
        nowMs: Long,
        windowMs: Long = AUTO_PAUSE_WINDOW_MS,
        maxDisplacementM: Double = AUTO_PAUSE_MAX_DISPLACEMENT_M,
        maxSpeedMps: Double = AUTO_PAUSE_MAX_SPEED_MPS,
    ): Boolean {
        if (windowMs <= 0 || points.size < 2) return false
        val windowStart = nowMs - windowMs
        val win = points.filter { it.tsMs >= windowStart }
        if (win.size < 2) return false
        // 窗口必须覆盖满：最早点要早于「窗口起点 + 1 秒」，否则是在窗口还没攒满时误判
        if (win.first().tsMs > windowStart + 1_000L) return false
        var accumulatedM = 0.0
        for (i in 1 until win.size) {
            accumulatedM += GeoMath.distanceMeters(
                win[i - 1].lat, win[i - 1].lng, win[i].lat, win[i].lng,
            )
        }
        val last = win[win.size - 1]
        val prev = win[win.size - 2]
        val speed = currentSpeedMps(
            GeoMath.distanceMeters(prev.lat, prev.lng, last.lat, last.lng),
            last.tsMs - prev.tsMs,
        ) ?: return false
        return accumulatedM < maxDisplacementM && speed < maxSpeedMps
    }

    /**
     * 自动暂停后是否该恢复（PRD F-REC-10「移动时自动恢复」）。
     *
     * 判据：当前位置离自动暂停时的锚点位移 ≥ [moveThresholdM]（默认 5 米，与暂停判据同一量级）。
     * 只看位移不看速度——刚起步的瞬时速度经常是 0，等速度达标会让人「走了半天还没恢复」。
     */
    fun shouldAutoResume(
        anchorLat: Double,
        anchorLng: Double,
        currentLat: Double,
        currentLng: Double,
        moveThresholdM: Double = AUTO_PAUSE_MAX_DISPLACEMENT_M,
    ): Boolean = GeoMath.distanceMeters(anchorLat, anchorLng, currentLat, currentLng) >= moveThresholdM

    /** 平均配速（秒/公里，Double?）；<50m 或运动时长 <=0 → null（口径唯一处 TripStatsCalculator） */
    fun avgPaceSecPerKm(distanceM: Double, movingSec: Long): Double? =
        TripStatsCalculator.avgPaceSecPerKm(distanceM, movingSec)?.toDouble()

    /**
     * 崩溃恢复的揭晓态：优先读 marks.revealed（新快照），
     * 兼容旧快照用 spokenArrived（到达播报基准）兜底。
     */
    fun revealedFromMarks(marks: BlindSpokenMarks): Boolean = marks.revealed || marks.spokenArrived

    /**
     * 按规划折线 + 已存轨迹点重算「沿路线已走」；重算不出（折线不足 / 无有效轨迹点）→ null。
     * 与 [RouteFollower] 实时口径一致（逐个 feed 同一个跟随器）。
     */
    fun recomputeWalkedAlongRouteM(path: List<LatLngValue>, points: List<LatLngValue>): Double? {
        if (path.size < 2 || points.isEmpty()) return null
        val follower = RouteFollower(path)
        var last: Double? = null
        for (p in points) {
            last = follower.update(p)?.alongRouteM ?: last
        }
        return last
    }

    /**
     * 丢弃护栏：服务已自恢复且正在采集时，默认拒绝丢弃（需显式 force = true）。
     * @return true = 允许丢弃
     */
    fun discardGuardAllows(recoveredByService: Boolean, isCollecting: Boolean, force: Boolean): Boolean =
        force || !(recoveredByService && isCollecting)
}

/**
 * 盲步上下文（盲步 F-BLIND-15）。
 *
 * 盲步行走**就是一次普通记录**，只是多了一个「隐藏目标」上下文 ——
 * 前台服务、后台记录、崩溃恢复、统计、照片关联、导出导入全部零改动继承。
 *
 * @Serializable：崩溃恢复时要落进 `recording_state`（盲步 F-BLIND-17），
 * 恢复后目标点必须不变（A-10）。
 */
@kotlinx.serialization.Serializable
data class BlindContext(
    val targetLat: Double, // GCJ-02
    val targetLng: Double, // GCJ-02
    val targetLabel: String?, // 生成时若有 POI 名则带上（揭晓时用）
    val targetKind: String, // POI / REVERSE_GEOCODE / COORDINATE
    val startLat: Double, // GCJ-02
    val startLng: Double, // GCJ-02
    val straightDistanceM: Double, // 生成时的直线距离
    val pathDistanceM: Double?, // 规划路径长度；不可达时为 null
    val seed: Long, // 随机种子（可复现）
    val mode: String, // WALK / BIKE
    /** 规划折线（GCJ-02，行进方向）；POI 兜底为空 —— 空时箭头退化为指向目标点 */
    val pathPoints: List<com.gohiking.core.model.LatLngValue> = emptyList(),
) {
    companion object {
        fun from(target: BlindTarget): BlindContext = BlindContext(
            targetLat = target.lat,
            targetLng = target.lng,
            targetLabel = target.label,
            targetKind = target.kind.name,
            startLat = target.startLat,
            startLng = target.startLng,
            straightDistanceM = target.straightDistanceM,
            pathDistanceM = target.pathDistanceM,
            seed = target.seed,
            mode = target.mode.name,
            pathPoints = target.pathPoints,
        )
    }
}

/** stop() 的产物；save() 落库，discard() 丢弃 */
data class TripDraft(
    val trip: TripEntity,
    val markers: List<MarkerEntity>,
    val droppedCount: Int, // 定位流丢点数（DEV §6.2，diagnostics 必须 >0 可见）
    val pointCount: Int,
    /** 盲步信息（盲步 F-BLIND-16）；普通记录为 null */
    val blindWalk: com.gohiking.core.database.entity.BlindWalkEntity? = null,
)

/** 采样事件：已过采样器质量门，供地图蓝点/轨迹线实时绘制 */
data class TrackSample(
    val tripId: String,
    val lat: Double,
    val lng: Double,
    val altitudeM: Double?,
    val quality: Int, // 0=正常 1=低精度 2=异常速度
    val segmentIndex: Int,
    val seq: Int,
    val timestampMs: Long,
)
