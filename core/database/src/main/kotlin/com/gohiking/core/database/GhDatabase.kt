package com.gohiking.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.gohiking.core.database.dao.BlindWalkDao
import com.gohiking.core.database.dao.ElevationCacheDao
import com.gohiking.core.database.dao.HealthSampleDao
import com.gohiking.core.database.dao.MarkerDao
import com.gohiking.core.database.dao.MediaDao
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.dao.RecordingStateDao
import com.gohiking.core.database.dao.SleepNightDao
import com.gohiking.core.database.dao.TrackPointDao
import com.gohiking.core.database.dao.TripDao
import com.gohiking.core.database.entity.BlindWalkEntity
import com.gohiking.core.database.entity.ElevationCacheEntity
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.MarkerEntity
import com.gohiking.core.database.entity.MediaIndexEntity
import com.gohiking.core.database.entity.MediaRefEntity
import com.gohiking.core.database.entity.PlannedLegEntity
import com.gohiking.core.database.entity.PlannedRouteEntity
import com.gohiking.core.database.entity.PlannedWaypointEntity
import com.gohiking.core.database.entity.RecordingStateEntity
import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import com.gohiking.core.database.entity.TrackPointEntity
import com.gohiking.core.database.entity.TripEntity

/**
 * GoHiking 本地库（PRD 7.1 + DEV §3.1.1 共 14 表）。
 * 版本 7：
 * - v4（MIGRATION_3_4）：盲步 F-BLIND-16 —— trip 加 walkType 列 + 新增 blind_walk 表；
 * - v5（MIGRATION_4_5）：盲步 F-BLIND-17 —— recording_state 加盲步上下文与播报基准两列（崩溃恢复）。
 * - v6（MIGRATION_5_6）：media_index 加 scanTrusted 列（媒体位置结论可信度，见 Migrations.kt）。
 * - v7（MIGRATION_6_7）：新增 health_sample 表（健康数据落到「运动记录」，DEV §9.3 D-78）。
 * - v8（MIGRATION_7_8）：health_sample 补来源两列（`sourceId` / `sourceName`）+ `tripId` 改可空
 *   （常态采集样本不挂行程，PRD `F-WEAR-25` / `F-WEAR-35`）。
 * - v9（MIGRATION_8_9）：health_sample 补**聚合窗口五列**（`windowStartMs` / `windowEndMs` /
 *   `minValue` / `maxValue` / `sampleCount`，全部可空）—— 落库只存聚合行的前置（PRD `F-WEAR-42`）。
 * - v10（MIGRATION_9_10）：**新增睡眠两表**（`sleep_night` / `sleep_segment`）——
 *   睡眠属 `MetricFamily.DEVICE_PROPERTY` ⇒ 现有落库出口会把它整批丢掉 ⇒ 必须独立通道
 *   （PRD `F-WEAR-44` ㉔）。
 * - v11（MIGRATION_10_11）：health_sample 加**唯一索引** —— 窗口行去重键的**数据库级兜底**
 *   ⇒ `INSERT OR IGNORE` 原子幂等落库（审查修复：STD-6-02；PRD `F-WEAR-42` ⑤「同一窗口不重复落」）。
 * - v12（MIGRATION_11_12）：去重索引换成**含归属域 `tripId`** 的版本
 *   `(tripId, capability, sourceId, windowStartMs)`（审查修复：**D-147**）
 *   —— 旧索引**不含归属域** ⇒ 行程行与常态行**互相挡路** ⇒ 静默丢数据。
 * - v13（MIGRATION_12_13）：`recording_state` 补**汇总极值四列**
 *   （`maxAltitudeM` / `minAltitudeM` / `maxSpeedMps` / `pointCount`，审查修复）
 *   —— 此前这四个值不进快照 ⇒ 崩溃恢复后只覆盖「恢复之后」那段，
 *   而 `distanceM` 是全程值 ⇒ 「最高海拔 < 平均海拔」这类自相矛盾的数据会真实出现。
 * 禁止 fallbackToDestructiveMigration（PRD 9.5「数据属于用户」），
 * 每加表/字段 +1 版本并写 Migration（Migrations.kt）+ MigrationTestHelper 测试。
 *
 * ⚠ **已发布的版本号不可改形状**：v7 随 v0.8.0 发布并已在用户机上 ⇒ 本轮的需求（来源两列 /
 *   `tripId` 可空）**只能走 v8 + MIGRATION_7_8**，**不能回头改 v7**。
 *   改已发布版本的形状 ⇒ 老库的身份哈希对不上 ⇒ Room 启动即抛
 *   "Room cannot verify the data integrity"（**App 启动即崩溃** —— 2026-11-19 真机实测踩过这个坑）。
 * ⚠ **v9 也已发布** ⇒ 睡眠两表只能**新增**（走 v10 + MIGRATION_9_10）⇒ **不许**改 v9 的形状。
 */
@Database(
    // N-34：见 MIGRATION_2_3（trip 表加索引）
    entities = [
        TripEntity::class,
        TrackPointEntity::class,
        MarkerEntity::class,
        PlannedRouteEntity::class,
        PlannedLegEntity::class,
        PlannedWaypointEntity::class,
        MediaRefEntity::class,
        MediaIndexEntity::class,
        RecordingStateEntity::class,
        ElevationCacheEntity::class,
        BlindWalkEntity::class,
        HealthSampleEntity::class,
        SleepNightEntity::class,
        SleepSegmentEntity::class,
    ],
    version = 13,
    exportSchema = true,
)
abstract class GhDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun trackPointDao(): TrackPointDao
    abstract fun markerDao(): MarkerDao
    abstract fun plannedRouteDao(): PlannedRouteDao
    abstract fun mediaDao(): MediaDao
    abstract fun recordingStateDao(): RecordingStateDao
    abstract fun elevationCacheDao(): ElevationCacheDao
    abstract fun blindWalkDao(): BlindWalkDao
    abstract fun healthSampleDao(): HealthSampleDao
    abstract fun sleepNightDao(): SleepNightDao

    companion object {
        const val NAME = "gohiking.db"
    }
}
