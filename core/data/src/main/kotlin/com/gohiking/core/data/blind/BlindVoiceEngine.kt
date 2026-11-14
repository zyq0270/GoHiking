package com.gohiking.core.data.blind

/**
 * 盲步语音播报事件（盲步 F-BLIND-08）。
 *
 * 仿 `core/data/alert/AlertEngine` 的「纯逻辑 + sealed 事件」范式，便于单测；
 * 本类**不碰 Android API**，也不直接播报 —— 播报由 UI 层的 TtsSpeaker 消费事件完成。
 */
sealed interface BlindVoice {
    /** 剩余距离节点播报 */
    data class Remaining(val meters: Int) : BlindVoice

    /** 到达播报 */
    data class Arrived(val placeName: String?) : BlindVoice

    /** 方向提示（罗盘可用时） */
    data class Direction(val relativeDeg: Int) : BlindVoice
}

/**
 * 盲步播报基准（需持久化，崩溃恢复后不能重复播报；DEV §4.9 同款要求）。
 *
 * @Serializable：崩溃恢复时落进 `recording_state`（盲步 F-BLIND-17），
 * 恢复后 200m / 50m 节点不重复播报（A-10）。
 *
 * 末尾字段一律带默认值追加，保证旧 JSON 快照反序列化与所有 copy 调用点兼容。
 */
@kotlinx.serialization.Serializable
data class BlindSpokenMarks(
    /** 200 m 节点是否已播 */
    val spoken200m: Boolean = false,
    /** 50 m 节点是否已播 */
    val spoken50m: Boolean = false,
    /** 到达是否已播 */
    val spokenArrived: Boolean = false,
    /** 上次方向播报的时间戳（ms），用于 30 秒节流 */
    val lastDirectionAtMs: Long = 0L,
    /** 上次方向播报时的相对角（度）；null = 从未播过方向 */
    val lastDirectionDeg: Double? = null,
    /** 上次**实际播报**的时间戳（ms）；用于 minIntervalMs 全局节流，0 = 从未播过 */
    val lastSpokenAtMs: Long = 0L,
    /** 是否已揭晓（客观状态，与语音开关无关；崩溃恢复据此读回 revealed） */
    val revealed: Boolean = false,
)

/** 盲步播报参数 */
data class BlindVoiceSettings(
    val enabled: Boolean = true,
    /** 200 m 节点 */
    val farMarkM: Int = 200,
    /** 50 m 节点 */
    val nearMarkM: Int = 50,
    /** 最小播报间隔（ms） */
    val minIntervalMs: Long = 3_000L,
    /** 方向提示节流（ms） */
    val directionThrottleMs: Long = 30_000L,
    /** 方向变化阈值（度）：超过才播 */
    val directionDeltaDeg: Int = 45,
    /** 方向提示的最小距离（米）：太近了不用播方向 */
    val directionMinDistanceM: Int = 100,
)

/** 一次采样的输入 */
data class BlindSample(
    val remainingDistanceM: Double,
    val relativeBearingDeg: Double?,
    val timestampMs: Long,
)

/**
 * 盲步播报决策引擎（盲步 F-BLIND-08）。
 *
 * 纯函数式：距离节点的「已播报基准」由调用方持有并持久化，
 * 这样崩溃恢复后不会把 200 m / 50 m 节点重复播一遍。
 */
class BlindVoiceEngine(private val settings: BlindVoiceSettings) {

    /**
     * 每收到一个有效采样调用一次，返回需要播报的事件。
     * @param marks 已播报基准（调用方持有并持久化）
     */
    fun onSample(sample: BlindSample, marks: BlindSpokenMarks): BlindVoiceResult {
        if (!settings.enabled) return BlindVoiceResult(emptyList(), marks)
        // 最小播报间隔（minIntervalMs）：距上次实际播报不足该值 → 本次不播、基准不推进。
        // 节点基准保持未消耗，节流窗口过后自然补播；「到达」走独立的 onArrived()，不受此阻塞。
        // sinceLast < 0（设备时钟回拨）不视为「刚播过」，避免永久卡死。
        val sinceLast = sample.timestampMs - marks.lastSpokenAtMs
        if (marks.lastSpokenAtMs > 0L && sinceLast >= 0L && sinceLast < settings.minIntervalMs) {
            return BlindVoiceResult(emptyList(), marks)
        }
        val events = mutableListOf<BlindVoice>()
        var newMarks = marks
        val remaining = sample.remainingDistanceM

        // 方向提示（先判，因为它的节流窗口最长）
        val rel = sample.relativeBearingDeg
        if (rel != null && remaining > settings.directionMinDistanceM) {
            val elapsed = sample.timestampMs - marks.lastDirectionAtMs
            val lastDeg = marks.lastDirectionDeg
            // 从未播过方向 → 直接播第一次；否则需同时满足「过了节流窗口」与「角度变化超阈值」
            val shouldSpeak = lastDeg == null ||
                (elapsed >= settings.directionThrottleMs && angleDeltaDeg(rel, lastDeg) >= settings.directionDeltaDeg)
            if (shouldSpeak) {
                events += BlindVoice.Direction(Math.round(rel).toInt())
                newMarks = newMarks.copy(
                    lastDirectionAtMs = sample.timestampMs,
                    lastDirectionDeg = rel,
                )
            }
        }

        // 剩余距离节点（从远到近，只播一次）
        if (!marks.spoken200m && remaining <= settings.farMarkM) {
            events += BlindVoice.Remaining(settings.farMarkM)
            newMarks = newMarks.copy(spoken200m = true)
        }
        if (!marks.spoken50m && remaining <= settings.nearMarkM) {
            events += BlindVoice.Remaining(settings.nearMarkM)
            newMarks = newMarks.copy(spoken50m = true)
        }
        // 真正产生播报时记录时间戳，供下次 minIntervalMs 节流判定
        if (events.isNotEmpty()) {
            newMarks = newMarks.copy(lastSpokenAtMs = sample.timestampMs)
        }
        return BlindVoiceResult(events, newMarks)
    }

    /**
     * 到达事件。到达只播一次（幂等）。
     *
     * **不受 [BlindVoiceSettings.minIntervalMs] 节流阻塞**：到达是必须立即播报的关键节点，
     * 且由调用方在独立路径上触发，不经过 [onSample] 的节流判断。
     */
    fun onArrived(placeName: String?, marks: BlindSpokenMarks): BlindVoiceResult {
        if (!settings.enabled || marks.spokenArrived) return BlindVoiceResult(emptyList(), marks)
        return BlindVoiceResult(
            events = listOf(BlindVoice.Arrived(placeName)),
            marks = marks.copy(spokenArrived = true),
        )
    }

    /**
     * 两个角度之间的最小夹角（度，0–180）：用于判断方向变化是否超过阈值。
     * 走最短路径（跨 ±180° 边界也正确）。
     */
    private fun angleDeltaDeg(a: Double, b: Double): Double {
        val raw = (a - b) % 360.0
        val abs = if (raw < 0) -raw else raw
        return if (abs > 180.0) 360.0 - abs else abs
    }
}

/** 一次决策的结果：待播事件 + 更新后的基准 */
data class BlindVoiceResult(
    val events: List<BlindVoice>,
    val marks: BlindSpokenMarks,
)

/**
 * 播报基准推进规则（F-BLIND-09 修正，纯函数便于单测）。
 *
 * 只在「语音开启且本次真正产生播报事件」时推进基准。**关闭语音期间返回旧 marks**，
 * 200m / 50m 节点不被悄悄消耗，重新打开语音后仍能补播；节流命中（events 为空）
 * 时同样不推进，避免空转把节点写没了。
 */
fun resolveSpokenMarks(voiceOn: Boolean, current: BlindSpokenMarks, result: BlindVoiceResult): BlindSpokenMarks =
    if (voiceOn && result.events.isNotEmpty()) result.marks else current
