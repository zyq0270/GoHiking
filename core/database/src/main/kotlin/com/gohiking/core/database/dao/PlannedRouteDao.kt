package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.gohiking.core.database.entity.PlannedLegEntity
import com.gohiking.core.database.entity.PlannedRouteEntity
import com.gohiking.core.database.entity.PlannedRouteWithLegs
import com.gohiking.core.database.entity.PlannedWaypointEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PlannedRouteDao {
    @Insert
    suspend fun insert(route: PlannedRouteEntity): Unit

    @Insert
    suspend fun insertLegs(legs: List<PlannedLegEntity>): Unit

    /** 线路与段同事务落库（半截数据无意义：route 无 legs 时管理列表会显示空壳） */
    @Transaction
    suspend fun saveWithLegs(route: PlannedRouteEntity, legs: List<PlannedLegEntity>): Unit {
        insert(route)
        insertLegs(legs)
    }

    /**
     * 全部线路（含段），按创建时刻倒序。
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(createdAt DESC, id ASC)`
     *   （`id` = UUID 主键 ⇒ 同一创建时刻的多条线路顺序**确定**）。
     */
    @Transaction
    @Query("SELECT * FROM planned_route ORDER BY createdAt DESC, id ASC")
    fun observeAllWithLegs(): Flow<List<PlannedRouteWithLegs>>

    @Transaction
    @Query("SELECT * FROM planned_route WHERE id = :id")
    suspend fun withLegs(id: String): PlannedRouteWithLegs?

    /**
     * 导出全量备份用（F-IO-03）
     *
     * ⚠ 审查修复：STD-6-04 **排序键补 tie-breaker** = `(createdAt DESC, id ASC)`
     *   （与 [observeAllWithLegs] 同一排序键 ⇒ 导出顺序与界面顺序一致）。
     */
    @Transaction
    @Query("SELECT * FROM planned_route ORDER BY createdAt DESC, id ASC")
    suspend fun allWithLegs(): List<PlannedRouteWithLegs>

    @Update
    suspend fun update(route: PlannedRouteEntity): Unit

    /** 计划详情编辑保存（P-07→详情）：同事务替换段 + 更新主表（半截数据无意义） */
    @Transaction
    suspend fun replaceLegsAndSave(route: PlannedRouteEntity, legs: List<PlannedLegEntity>): Unit {
        deleteLegsOf(route.id)
        update(route)
        insertLegs(legs)
    }

    /**
     * 详情编辑的完整替换：主表、legs 与编辑后的 waypoints 同事务落库。
     *
     * 删旧 legs 会触发 planned_waypoint 的 FK CASCADE，因此必须先保存调用方传来的
     * waypoints 快照，再在本事务内按**明确的 legId** 重插；禁止按 legType 猜测归属
     * （同类型段可以有多条，类型不是段标识）。任一写入失败则整批回滚。
     */
    @Transaction
    suspend fun replaceLegsWaypointsAndSave(
        route: PlannedRouteEntity,
        legs: List<PlannedLegEntity>,
        waypoints: List<PlannedWaypointEntity>,
    ): Unit {
        deleteLegsOf(route.id)
        update(route)
        insertLegs(legs)
        if (waypoints.isNotEmpty()) insertWaypoints(waypoints)
    }

    @Query("DELETE FROM planned_leg WHERE plannedRouteId = :routeId")
    suspend fun deleteLegsOf(routeId: String): Unit

    @Query("DELETE FROM planned_route WHERE id = :id")
    suspend fun deleteById(id: String): Unit

    /** 「原路返回」用：把去程折线反向 */
    @Query("SELECT polylineJson FROM planned_leg WHERE id = :legId")
    suspend fun polylineOf(legId: String): String?

    /** 导入冲突判定（F-IO-40）用：全量 id */
    @Query("SELECT id FROM planned_route")
    suspend fun allIds(): List<String>

    /** 导入重建途经点（F-IO-21；M2 规划链路暂不写该表，导入端先支持） */
    @Insert
    suspend fun insertWaypoints(items: List<PlannedWaypointEntity>): Unit

    /** 导出计划线路途经点（F-PLAN-43） */
    @Query("SELECT * FROM planned_waypoint WHERE legId IN (:legIds) ORDER BY orderIndex")
    suspend fun waypointsOfLegs(legIds: List<String>): List<PlannedWaypointEntity>
}
