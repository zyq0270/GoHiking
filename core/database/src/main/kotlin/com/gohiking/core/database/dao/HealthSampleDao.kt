package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.HealthSummaryRow
import kotlinx.coroutines.flow.Flow

/**
 * 健康采样点 DAO（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78）。
 *
 * 表结构见 [HealthSampleEntity]：只新增一张表，trip 表不加列。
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

    /** 按能力聚合（平均 / 最高 / 最低 / 条数）；详情页用，**不改 TripEntity** */
    @Query(
        "SELECT capability, AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY capability",
    )
    suspend fun summaryOf(tripId: String): List<HealthSummaryRow>

    /** 覆盖导入前先清掉该行程的健康样本 */
    @Query("DELETE FROM health_sample WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String)

    @Query("DELETE FROM health_sample")
    suspend fun clear()
}
