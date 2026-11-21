package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.gohiking.core.database.entity.MarkerEntity

@Dao
interface MarkerDao {
    @Insert
    suspend fun insert(marker: MarkerEntity): Unit

    @Insert
    suspend fun insertAll(markers: List<MarkerEntity>): Unit

    /**
     * N-30：记录过程中即时落库标记，崩溃/进程被杀后可恢复。
     * 用 REPLACE 而非默认 ABORT：save() 会再写一次同一批标记（主键相同），
     * 默认策略会直接抛 SQLiteConstraintException 让保存失败。
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(marker: MarkerEntity): Unit

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(markers: List<MarkerEntity>): Unit

    /**
     * 某行程的全部标记，按时刻升序。
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(timestamp ASC, id ASC)`
     *   （`id` = 主键 UUID ⇒ 同一时刻的多个标记顺序**确定** ⇒ 界面不「跳动」）。
     */
    @Query("SELECT * FROM marker WHERE tripId = :tripId ORDER BY timestamp ASC, id ASC")
    suspend fun allOf(tripId: String): List<MarkerEntity>

    @Query("SELECT * FROM marker WHERE tripId = :tripId AND type = :type ORDER BY sequence DESC LIMIT 1")
    suspend fun lastOfType(tripId: String, type: String): MarkerEntity?

    @Update
    suspend fun update(marker: MarkerEntity): Unit

    @Query("DELETE FROM marker WHERE id = :id")
    suspend fun deleteById(id: String): Unit

    @Query("DELETE FROM marker WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String): Unit
}
