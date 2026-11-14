package com.gohiking.feature.recording

/**
 * 记录页展示用的纯判定逻辑（**零 Android 依赖**，供 JVM 单测直接调用）。
 * 屏幕文案一律由 UI 层走 `CoreR.string.*`，这里只给枚举与顺序，不含任何展示文案。
 */

/** 主指标区可轮换的主位（F-REC-15）；[rememberSaveable] 存 ordinal。 */
enum class PrimaryMetric { DISTANCE, DURATION, ASCENT }

/** PRD 6.3.3 的 8 项实时指标。 */
enum class RecMetric { DISTANCE, DURATION, ASCENT, DESCENT, SPEED, PACE, ALTITUDE, STEPS }

/** 异常状态行按严重度排序（F-REC-76）：SERVICE > NO_FIX > LOW_BATTERY > OFFLINE。 */
enum class RecordingWarning { SERVICE, NO_FIX, LOW_BATTERY, OFFLINE }

object RecordingDiagnostics {

    /** 次指标固定顺序；主区选走两项后，剩下的按此顺序取 6 个组成 6 宫格。 */
    private val SECONDARY_ORDER = listOf(
        RecMetric.ALTITUDE,
        RecMetric.ASCENT,
        RecMetric.STEPS,
        RecMetric.DESCENT,
        RecMetric.SPEED,
        RecMetric.PACE,
        RecMetric.DISTANCE,
        RecMetric.DURATION,
    )

    data class MetricLayout(
        val primary: RecMetric,
        val companion: RecMetric,
        val secondary: List<RecMetric>,
    )

    /**
     * 主位轮换布局：8 项恰好各出现一次（主区 2 项 + 次区 6 项），不重不漏。
     * 主位在 距离/时长/爬升 之间轮换；被挤出的指标自动降到次区（例如爬升上位时距离降为次区）。
     */
    fun layout(primary: PrimaryMetric): MetricLayout {
        val p = when (primary) {
            PrimaryMetric.DISTANCE -> RecMetric.DISTANCE
            PrimaryMetric.DURATION -> RecMetric.DURATION
            PrimaryMetric.ASCENT -> RecMetric.ASCENT
        }
        val companion = when (primary) {
            PrimaryMetric.DISTANCE -> RecMetric.DURATION
            PrimaryMetric.DURATION -> RecMetric.DISTANCE
            PrimaryMetric.ASCENT -> RecMetric.DURATION
        }
        return MetricLayout(
            primary = p,
            companion = companion,
            secondary = SECONDARY_ORDER.filter { it != p && it != companion }.take(6),
        )
    }

    data class WarningState(val primary: RecordingWarning?, val count: Int)

    /**
     * 异常状态行：多条同时出现按严重度取第一条（SERVICE > NO_FIX > LOW_BATTERY > OFFLINE），
     * [count] 为同时出现的总条数（角标显示）；无告警 → (null, 0)。
     * 状态行只做展示，绝不参与采集。
     */
    fun select(
        serviceRecovering: Boolean,
        deviceNoFix: Boolean,
        snapshotNoFix: Boolean,
        networkAvailable: Boolean,
        isLowBattery: Boolean,
    ): WarningState {
        val active = ArrayList<RecordingWarning>(4)
        if (serviceRecovering) active += RecordingWarning.SERVICE
        if (deviceNoFix || snapshotNoFix) active += RecordingWarning.NO_FIX
        if (isLowBattery) active += RecordingWarning.LOW_BATTERY
        if (!networkAvailable) active += RecordingWarning.OFFLINE
        return WarningState(active.firstOrNull(), active.size)
    }
}
