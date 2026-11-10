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
    suspend fun insert(item: BlindWalkEntity)

    @Query("SELECT * FROM blind_walk WHERE tripId = :tripId")
    suspend fun byTripId(tripId: String): BlindWalkEntity?

    @Query("SELECT * FROM blind_walk WHERE tripId = :tripId")
    fun observeByTripId(tripId: String): Flow<BlindWalkEntity?>

    /** 导出全量备份用（F-IO-03） */
    @Query("SELECT * FROM blind_walk ORDER BY createdAt DESC")
    suspend fun all(): List<BlindWalkEntity>

    @Delete
    suspend fun delete(item: BlindWalkEntity)

    /** 覆盖导入前先清掉该行程的盲步信息 */
    @Query("DELETE FROM blind_walk WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String)

    @Query("DELETE FROM blind_walk")
    suspend fun clear()
}
