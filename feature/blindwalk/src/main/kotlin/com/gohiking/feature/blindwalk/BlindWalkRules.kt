// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.blindwalk

import com.gohiking.core.common.format.Formatters
import com.gohiking.core.location.compass.CompassAvailability
import com.gohiking.core.model.LatLngValue

/**
 * 盲步行走页可纯测判定逻辑（**零 Android / 零 Compose 依赖**，供 JVM 单测直接调用）。
 *
 * 把阈值判定、降级分支、文案格式化、折线选择集中在此，UI 只负责渲染：
 * - 时间 / 设备能力等「外部输入」由调用方（Screen / ViewModel）注入；
 * - 本文件所有函数都是确定性纯函数，便于覆盖边界而不依赖 Android SDK。
 */

// ---- F-BLIND-23 夜间安全提示 ----

/** 夜间起点：22:00（含）换算成当天分钟数 */
private const val NIGHT_START_MIN = 22 * 60

/** 夜间终点：06:00（不含）换算成当天分钟数 */
private const val NIGHT_END_MIN = 6 * 60

/**
 * 是否处于夜间（22:00 含 ~ 06:00 不含，跨午夜）。
 * @param hour 0..23，@param minute 0..59；越界值按当天分钟数自然比较，不会抛异常。
 */
fun isNight(hour: Int, minute: Int): Boolean {
    val minutesOfDay = hour * 60 + minute
    // 跨午夜：>= 22:00 或 < 06:00
    return minutesOfDay >= NIGHT_START_MIN || minutesOfDay < NIGHT_END_MIN
}

// ---- F-BLIND-27 走不到 / 换目标 ----

/** 默认「长时间未接近」阈值：运动 20 分钟 */
const val UNREACHABLE_MIN_ELAPSED_SEC = 20L * 60L

/** 默认「明显改善」阈值：直线剩余相对最小历史值至少缩短 50 m */
const val UNREACHABLE_MIN_IMPROVEMENT_M = 50.0

/** 默认持续偏离触发阈值：2 分钟 */
const val UNREACHABLE_OFF_ROUTE_SEC = 2L * 60L

/** 偏离路线的距离门槛：超过 35 m 才计入持续偏离时长（由 ViewModel 累计时把关） */
const val UNREACHABLE_OFF_ROUTE_M = 35.0

/**
 * 是否建议「走不到 / 换个目标」——**只给建议，绝不自动结束或自动换目标**（必须用户点）。
 *
 * 两个触发条件取或：
 * 1. 运动时长 > [minElapsedSec]，且直线剩余相对**最小历史值**改善 < [minImprovementM]；
 * 2. 持续偏离路线 > 35 m 累计达到 [offRouteTriggerSec]（35 m 的把关在调用方累计 offRouteSec 时完成）。
 *
 * 缺最小历史值或当前直线剩余（如无定位 / 无目标）时返回 false —— 绝不因数据缺失误报。
 * 阈值都带默认值，便于接线层按 PRD 调整，也便于单测注入。
 */
fun shouldSuggestChangeTarget(
    elapsedSec: Long,
    bestStraightM: Double?,
    currentStraightM: Double?,
    offRouteSec: Long,
    minElapsedSec: Long = UNREACHABLE_MIN_ELAPSED_SEC,
    minImprovementM: Double = UNREACHABLE_MIN_IMPROVEMENT_M,
    offRouteTriggerSec: Long = UNREACHABLE_OFF_ROUTE_SEC,
): Boolean {
    // 条件②：持续偏离达到阈值，与运动时长无关
    if (offRouteSec >= offRouteTriggerSec) return true
    // 条件①前置：运动时长未超过阈值不打扰
    if (elapsedSec <= minElapsedSec) return false
    val best = bestStraightM ?: return false
    val cur = currentStraightM ?: return false
    // 改善量 = 历史最小 - 当前（当前更远则为负，同样算「没改善」）
    val improvementM = best - cur
    // NaN（比较恒 false）不会误报
    return improvementM < minImprovementM
}

// ---- F-BLIND-06 罗盘三级降级 ----

/** 行走页方向区渲染分支（与 [CompassAvailability] 三级一一对应，另含相对角缺失的安全兜底） */
enum class CompassRenderMode {
    /** 相对箭头（旋转到目标相对设备朝向） */
    RELATIVE_ARROW,

    /** 绝对方位角 + 文字方向 */
    ABSOLUTE_BEARING,

    /** 只显示距离，隐藏箭头与方位角文字 */
    DISTANCE_ONLY,
}

/**
 * 三级罗盘降级分支：
 * - `UNAVAILABLE` → [CompassRenderMode.DISTANCE_ONLY]（只距离）；
 * - `ABSOLUTE_BEARING` → [CompassRenderMode.ABSOLUTE_BEARING]（绝对方位角 + 文字）；
 * - `RELATIVE_HEADING` → 正常 [CompassRenderMode.RELATIVE_ARROW]；但罗盘尚未产出相对角
 *   （`relativeBearingDeg == null`，例如刚进页面还没拿到 heading）时安全降级为绝对方位角，
 *   避免对 null 做强制解包或凭空编造角度。
 */
fun compassRenderMode(
    availability: CompassAvailability,
    relativeBearingDeg: Double?,
): CompassRenderMode = when (availability) {
    CompassAvailability.UNAVAILABLE -> CompassRenderMode.DISTANCE_ONLY
    CompassAvailability.ABSOLUTE_BEARING -> CompassRenderMode.ABSOLUTE_BEARING
    CompassAvailability.RELATIVE_HEADING ->
        if (relativeBearingDeg != null) CompassRenderMode.RELATIVE_ARROW
        else CompassRenderMode.ABSOLUTE_BEARING
}

// ---- F-BLIND-05 直线剩余副行 ----

/**
 * 副行「直线剩余」文本：`Formatters.distanceText` 走 [com.gohiking.core.common.format.DisplayUnitProvider]
 * 的单位状态，单位跟随设置（ViewModel 订阅 unitsFlow 触发重算即刷新）。
 * null（无目标点 / 算不出）显示 [unknown]（默认「—」），绝不编造数值。
 */
fun straightDistanceText(straightM: Double?, unknown: String = "—"): String =
    straightM?.let { Formatters.distanceText(it) } ?: unknown

// ---- F-BLIND-14 存为计划线路：折线选择 ----

/**
 * 选出要落库的完整折线：
 * - 有规划折线（[planPath].size >= 2）→ 「起点 + 规划折线 + 目标点」构成的完整折线
 *   （内部统一 GCJ-02；相邻重合点去重，避免零长段）；
 * - 无规划折线（POI 兜底 / 未规划）→ 退回已走轨迹 [walkedPath]。
 *
 * 抽成纯函数便于 JVM 单测覆盖「用哪条折线」，落库侧（DAO）只读调用结果。
 */
fun buildSavedRoutePolyline(
    startLat: Double?,
    startLng: Double?,
    targetLat: Double?,
    targetLng: Double?,
    planPath: List<LatLngValue>,
    walkedPath: List<LatLngValue>,
): List<LatLngValue> {
    if (planPath.size < 2) return walkedPath
    val points = ArrayList<LatLngValue>(planPath.size + 2)
    if (startLat != null && startLng != null) points += LatLngValue(startLat, startLng)
    points += planPath
    if (targetLat != null && targetLng != null) points += LatLngValue(targetLat, targetLng)
    return dedupeAdjacent(points)
}

/** 去掉坐标完全相等的相邻重复点（起点/终点与规划折线首末点重合时会出现） */
private fun dedupeAdjacent(points: List<LatLngValue>): List<LatLngValue> {
    if (points.isEmpty()) return emptyList()
    val out = ArrayList<LatLngValue>(points.size)
    for (p in points) {
        val last = out.lastOrNull()
        if (last == null || last.latitude != p.latitude || last.longitude != p.longitude) {
            out += p
        }
    }
    return out
}

// ---- 运动方式差异可见 ----

/** `BlindContext.mode` 是落库用 String（WALK / BIKE）；BIKE 时行走页显示 `blind_bike_hint` */
fun isBikeMode(mode: String?): Boolean = mode.equals("BIKE", ignoreCase = true)
