package com.gohiking.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 记录中状态快照（DEV §3.1.1 ①）——恒为 1 行（id=1），承载 F-REC-09 崩溃恢复
 * 与「每 10 秒持久化一次状态」。[status]：RECORDING / PAUSED。
 */
@Entity(tableName = "recording_state")
data class RecordingStateEntity(
    @PrimaryKey val id: Int = 1,
    val tripId: String,
    val status: String,
    val startedAt: Long,
    val lastPausedAt: Long?,
    val accumulatedPausedMs: Long,
    val currentSegment: Int,
    val distanceM: Double, // 已累计距离（恢复后继续累加）
    val ascentAccumM: Double,
    val descentAccumM: Double,
    val lastDistanceMarkM: Double, // 距离提醒上次触发累计值
    val lastAscentMarkM: Double,
    val lastDescentMarkM: Double,
    val stepAtStart: Int, // 计步传感器基准值（-1 = 不可用）
    val stepSourceUsed: String,
    val hasBarometer: Boolean,
    val altitudeRefM: Double?, // 海拔融合基准 altRef
    val pressureRefHpa: Double?, // 气压计基准
    val statAnchorM: Double?, // 统计累加器锚点海拔（3m/10m 阈值法，恢复时回灌；DEV 决策 5）
    val markAnchorM: Double?, // 打点累加器锚点海拔（100m 阈值法）
    val movingSecBySegmentJson: String, // 逐段运动秒数 JSON（key=segmentIndex；DEV §4.12）
    // 盲步上下文 JSON（盲步 F-BLIND-17）：崩溃恢复后**目标点不变**。
    // 普通记录为 null。
    val blindContextJson: String?,
    // 盲步播报基准 JSON（盲步 F-BLIND-17）：崩溃恢复后 200m / 50m 节点**不重复播报**。
    val blindSpokenMarksJson: String?,
    val updatedAt: Long,
    // ---- v13 审查修复：补齐「恢复后必须与崩溃前一致」的汇总极值 ----
    //
    // ⚠⚠ 背景：`distanceM` / `ascentAccumM` / `descentAccumM` 有快照，但
    //   `maxAltitudeM` / `minAltitudeM` / `maxSpeedMps` / `pointCount` 没有
    //   ⇒ 崩溃恢复后这三个极值一律从 null/0 重算，只覆盖「恢复之后」那段，
    //   而 `distanceM` 是**全程值** ⇒ 同一条行程里会出现
    //   「最高海拔 < 平均海拔」「最高速度 < 平均速度」这种自相矛盾的数据；
    //   `pointCount` 与 `track_point` 实际行数也会对不上。
    //
    // ⚠ 全部**可空**（null = 「这一场还没测到」）⇒ 模型层不编 0；
    //   老库升级后这些列为 NULL ⇒ 恢复时按「未知」处理（不冒充 0 米 / 0 步每秒）。
    /** 全程最高海拔（米）；null = 还没测到。 */
    val maxAltitudeM: Double? = null,
    /** 全程最低海拔（米）；null = 还没测到。 */
    val minAltitudeM: Double? = null,
    /** 全程最高速度（m/s）；null = 还没测到。 */
    val maxSpeedMps: Double? = null,
    /**
     * 本场已入库的轨迹点数（**含**崩溃前那段）。
     *
     * ⚠ 用 `-1` 表示「老快照没有这一列」⇒ 恢复时按「未知」处理（与 `Trip.steps` 的
     *   `-1 = 不可用` 同一约定），**不要**把它当成「0 个点」。
     */
    val pointCount: Int = -1,
)

/**
 * 高程查询缓存（DEV §3.1.1 ③）——§4.10 三级降级要求结果落本地缓存。
 * 复合主键 (latKey, lngKey)，键取 5 位小数（约 1m 格网）。
 * DEM 不变 → 缓存长期有效不设过期，仅在主动清除或更换数据源时清空。
 */
@Entity(tableName = "elevation_cache", primaryKeys = ["latKey", "lngKey"])
data class ElevationCacheEntity(
    val latKey: Double,
    val lngKey: Double,
    val altitudeM: Double,
    val source: String, // REMOTE / DEM_TILE
    val fetchedAt: Long,
)
