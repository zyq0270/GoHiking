package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.HealthSourceRow
import com.gohiking.core.database.entity.HealthSourceSummaryRow
import com.gohiking.core.database.entity.HealthSummaryRow
import kotlinx.coroutines.flow.Flow

/**
 * 健康采样点 DAO（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78）。
 *
 * 表结构见 [HealthSampleEntity]：只新增一张表，trip 表不加列。
 *
 * ⚠ **聚合按来源分组**（PRD F-WEAR-25）：同一个量（心率 / 血氧…）可能同时来自手机传感器链
 * 和某台设备 ⇒ `GROUP BY` 必须带 `sourceId`，否则 avg/max/min 会把两台设备的值**混算**
 * （那是伪数据：用户看到的"平均心率"根本不存在）。
 */
@Dao
interface HealthSampleDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: HealthSampleEntity)

    /** 批量写入（导入 / 批量刷盘） */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(items: List<HealthSampleEntity>)

    /** 某次行程的全部样本，按设备时间轴升序（导出用） */
    @Query("SELECT * FROM health_sample WHERE tripId = :tripId ORDER BY timestamp ASC")
    suspend fun byTripId(tripId: String): List<HealthSampleEntity>

    /** 记录详情页「健康数据」区块的数据源（曲线 + 实时刷新） */
    @Query("SELECT * FROM health_sample WHERE tripId = :tripId ORDER BY timestamp ASC")
    fun observeByTripId(tripId: String): Flow<List<HealthSampleEntity>>

    /**
     * 按**能力 + 来源**聚合（平均 / 最高 / 最低 / 条数）；详情页用，**不改 TripEntity**。
     *
     * ⚠ `GROUP BY capability, sourceId`：**多源并存时不得混算**（PRD F-WEAR-25）。
     * ⚠ `sourceName` 取 `MIN(sourceName)` —— 只是「该组里任意一条的快照」，
     * **不是**「最新的名字」（用 `MAX` 会制造出「取最新名字」的假语义）；
     * 该组全为 null 时结果仍是 null（SQLite 的 MIN 忽略 null）。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY capability, sourceId",
    )
    suspend fun summaryOf(tripId: String): List<HealthSummaryRow>

    /**
     * 某次行程里出现过的**数据来源清单**（详情页「按来源分组统计」用）。
     *
     * ⚠ 同样用 `MIN(sourceName)` 取该来源的显示名快照（非「最新名字」）。
     */
    @Query(
        "SELECT sourceId, MIN(sourceName) AS sourceName, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY sourceId",
    )
    suspend fun sourcesOf(tripId: String): List<HealthSourceRow>

    /**
     * 按**能力 + 来源**聚合，并带上**最近一条**的时刻（分组摘要用；PRD F-WEAR-25）。
     *
     * ⚠ 与 [summaryOf] 同样的分组键（`capability, sourceId`）⇒ **多源不混算**。
     * ⚠ 多了 `MAX(timestamp) AS lastAtMs` ⇒ 界面能回答「这个来源最后一次是什么时候在报」
     *   （也用来判断「当前生效源」= 最近在报的那个）。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt, " +
            "MAX(timestamp) AS lastAtMs " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY capability, sourceId",
    )
    suspend fun summaryBySource(tripId: String): List<HealthSourceSummaryRow>

    // —— 常态采集样本（tripId IS NULL；PRD F-WEAR-35）——
    //
    // ⚠ **可空列不参与外键检查** ⇒ 常态样本没有行程主人 ⇒ 只能**按时间范围**查。

    /** 常态样本（不挂行程）按时间范围查（epoch 毫秒，闭区间），按时间轴升序。 */
    @Query(
        "SELECT * FROM health_sample WHERE tripId IS NULL " +
            "AND timestamp >= :fromMs AND timestamp <= :toMs ORDER BY timestamp ASC",
    )
    suspend fun ambientBetween(fromMs: Long, toMs: Long): List<HealthSampleEntity>

    /** 常态样本按时间范围**分组统计**（数据类 → 来源 → 统计；不混算）。 */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt, " +
            "MAX(timestamp) AS lastAtMs " +
            "FROM health_sample WHERE tripId IS NULL AND timestamp >= :fromMs AND timestamp <= :toMs " +
            "GROUP BY capability, sourceId",
    )
    suspend fun ambientSummaryBySource(fromMs: Long, toMs: Long): List<HealthSourceSummaryRow>

    /** 全部常态样本（不挂行程），按时间轴升序（健康板块「最近采集」用）。 */
    @Query("SELECT * FROM health_sample WHERE tripId IS NULL ORDER BY timestamp ASC")
    fun observeAmbient(): Flow<List<HealthSampleEntity>>

    /**
     * **该（能力 + 来源 + 时刻）是否已落过库**（常态落库去重用）。
     *
     * ## ⚠ 为什么需要它
     *
     * 华为的分钟块是**一次性拉回**的 ⇒ 每次重连都会把**同一批历史**再拉一遍
     * ⇒ 若照落 ⇒ **同一条测量值被反复落库**（库按重连次数线性膨胀，
     * 而这些行的测量时刻与值**完全相同** ⇒ 是纯粹的重复）。
     *
     * ⚠ **不用唯一索引**：实时推流设备（戒指 1 Hz）**同一秒可能来两条**（能力 + 来源 + 时刻相同）
     * ⇒ 唯一索引会把它们**静默丢掉一条**（数据丢失）⇒ 改成**写入前查一次**。
     *
     * @return 已存在 ⇒ true（跳过写入）；没有 ⇒ false。
     */
    @Query(
        "SELECT COUNT(*) FROM health_sample " +
            "WHERE capability = :capability AND sourceId = :sourceId AND timestamp = :timestamp",
    )
    suspend fun existsAt(capability: String, sourceId: String, timestamp: Long): Int

    /**
     * **全部**样本（常态样本 + 行程样本都算）按时间范围查（健康页画历史曲线用）。
     *
     * ⚠ **不按 `tripId` 过滤**：健康页要的是「这台设备这段时间测过什么」⇒
     * 记录期间的样本（挂在行程上）**也要**画进同一张曲线
     * ⇒ 否则用户在「记录中」测的数据在健康页的曲线上会**凭空缺一段**。
     *
     * @param fromMs 起始时刻（epoch 毫秒，含）。
     * @param toMs 结束时刻（epoch 毫秒，含）。
     */
    @Query(
        "SELECT * FROM health_sample WHERE timestamp >= :fromMs AND timestamp <= :toMs " +
            "ORDER BY timestamp ASC",
    )
    suspend fun allBetween(fromMs: Long, toMs: Long): List<HealthSampleEntity>

    /** 覆盖导入前先清掉该行程的健康样本 */
    @Query("DELETE FROM health_sample WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String)

    @Query("DELETE FROM health_sample")
    suspend fun clear()
}
