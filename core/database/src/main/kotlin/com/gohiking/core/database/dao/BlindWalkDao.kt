package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gohiking.core.database.entity.BlindWalkEntity
import kotlinx.coroutines.flow.Flow

/** 盲步专属信息 DAO（盲步 F-BLIND-16/19） */
@Dao
interface BlindWalkDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: BlindWalkEntity): Unit

    @Query("SELECT * FROM blind_walk WHERE tripId = :tripId")
    suspend fun byTripId(tripId: String): BlindWalkEntity?

    @Query("SELECT * FROM blind_walk WHERE tripId = :tripId")
    fun observeByTripId(tripId: String): Flow<BlindWalkEntity?>

    /**
     * 导出全量备份用（F-IO-03）
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(createdAt DESC, tripId ASC)`
     *   （`blind_walk` 的主键是 `tripId` ⇒ 同一创建时刻的多条盲步记录顺序**确定**）。
     */
    @Query("SELECT * FROM blind_walk ORDER BY createdAt DESC, tripId ASC")
    suspend fun all(): List<BlindWalkEntity>

    @Delete
    suspend fun delete(item: BlindWalkEntity): Unit

    /** 覆盖导入前先清掉该行程的盲步信息 */
    @Query("DELETE FROM blind_walk WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String): Unit

    @Query("DELETE FROM blind_walk")
    suspend fun clear(): Unit
}
