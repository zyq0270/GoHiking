package com.gohiking.core.data.recording

import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.model.BlindTarget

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
        val stepCount: Int = -1, // 计步；-1 = 不可用（四级降级）
        val stepWire: String = "UNAVAILABLE", // SENSOR_COUNTER / SENSOR_DETECTOR / ACCEL_ALGORITHM / UNAVAILABLE / MANUAL
        val alertsEnabled: Boolean = true, // F-ALERT-04：记录页提醒开关指示
        val markers: List<MarkerEntity> = emptyList(), // 记录中标记快照（F-ALERT-25/30 实时渲染）
        // —— 盲步（F-BLIND-15）——
        val walkType: String = "NORMAL", // NORMAL / BLIND（落库用 String，DEV §3.3）
        val blindContext: BlindContext? = null, // null = 普通记录
        val remainingDistanceM: Double = 0.0, // 距目标直线距离（盲步时有效）
        val relativeBearingDeg: Double? = null, // 目标相对**设备朝向**的角度；null = 罗盘不可用
        val absoluteBearingDeg: Double = 0.0, // 目标相对**正北**的方位角（罗盘不可用时的降级展示）
        val compassAvailable: Boolean = false, // 设备是否有方向传感器（盲步 F-BLIND-06 降级链）
        val revealed: Boolean = false, // 是否已到达揭晓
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
