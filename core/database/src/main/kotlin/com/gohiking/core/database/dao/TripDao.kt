package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.gohiking.core.database.entity.TripEntity
import com.gohiking.core.database.entity.TripSummaryRow
import kotlinx.coroutines.flow.Flow

@Dao
interface TripDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(trip: TripEntity): Unit

    @Update
    suspend fun update(trip: TripEntity): Unit

    // 只有 FINISHED 进列表与统计（DEV 决策 13）
    // ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(startTime DESC, id ASC)`
    //   （`id` = UUID 主键 ⇒ 同一开始时刻的多条记录顺序**确定** ⇒ 列表不「跳动」）。
    @Query("SELECT * FROM trip WHERE status = 'FINISHED' ORDER BY startTime DESC, id ASC")
    fun observeFinished(): Flow<List<TripEntity>>

    /**
     * 按记录类型筛选（盲步 F-BLIND-18）。
     * @param walkType null = 不过滤（全部）；否则 "NORMAL" / "BLIND"
     *
     * 走 DAO 而非内存过滤：列表与汇总统计必须用同一套 WHERE 条件，
     * 否则「列表筛了但汇总没筛」会出现口径不一致（DEV §4.12 口径纪律）。
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(startTime DESC, id ASC)`
     *   （与 [observeFinished] 同一排序键 ⇒ 两个列表的顺序口径一致）。
     */
    @Query(
        "SELECT * FROM trip WHERE status = 'FINISHED' " +
            "AND (:walkType IS NULL OR walkType = :walkType) " +
            "ORDER BY startTime DESC, id ASC",
    )
    fun observeFinishedByType(walkType: String?): Flow<List<TripEntity>>

    /**
     * 导出全量用（F-IO-02）：所有 FINISHED 记录
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(startTime DESC, id ASC)`
     */
    @Query("SELECT * FROM trip WHERE status = 'FINISHED' ORDER BY startTime DESC, id ASC")
    suspend fun finishedAll(): List<TripEntity>

    /**
     * 分页取记录（历史列表翻页）。
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(startTime DESC, id ASC)`
     *   （⚠ 没有 tie-breaker ⇒ 翻页时同一时刻的记录可能在两页里重复/漏掉）。
     */
    @Query("SELECT * FROM trip ORDER BY startTime DESC, id ASC LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<TripEntity>

    @Query("SELECT * FROM trip WHERE id = :id")
    suspend fun byId(id: String): TripEntity?

    @Query("SELECT * FROM trip WHERE id = :id")
    fun observeById(id: String): Flow<TripEntity?>

    @Query(
        "SELECT COUNT(*) AS c, COALESCE(SUM(distanceM),0) AS d, " +
            "COALESCE(SUM(durationSec),0) AS t, COALESCE(SUM(totalAscentM),0) AS a " +
            "FROM trip WHERE status = 'FINISHED'",
    )
    fun observeSummary(): Flow<TripSummaryRow>

    /**
     * 按记录类型的汇总统计（盲步 F-BLIND-18）。
     *
     * 与 [observeFinishedByType] 用**同一套 WHERE 条件** —— 列表筛了汇总没筛会出现口径不一致。
     */
    @Query(
        "SELECT COUNT(*) AS c, COALESCE(SUM(distanceM),0) AS d, " +
            "COALESCE(SUM(durationSec),0) AS t, COALESCE(SUM(totalAscentM),0) AS a " +
            "FROM trip WHERE status = 'FINISHED' AND (:walkType IS NULL OR walkType = :walkType)",
    )
    fun observeSummaryByType(walkType: String?): Flow<TripSummaryRow>

    @Query("DELETE FROM trip WHERE id = :id")
    suspend fun deleteById(id: String): Unit

    @Query("DELETE FROM trip WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>): Unit

    @Query("SELECT id FROM trip WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("SELECT id FROM trip WHERE name = :name AND startTime = :startTime")
    suspend fun findSuspectedDuplicate(name: String, startTime: Long): List<String>
}
