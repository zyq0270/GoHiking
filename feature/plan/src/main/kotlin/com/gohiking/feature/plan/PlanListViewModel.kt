// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.PlannedRouteWithLegs
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.model.LatLngValue
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/** 列表条目（F-PLAN-41）：名称/总距离/总爬升/创建时间 */
data class PlanListItem(
    val id: String,
    val name: String,
    val totalDistanceM: Double,
    // H-06：高程不可用（null）时不得用 0 冒充，列表展示「—」
    val totalAscentM: Double?,
    val createdAt: Long,
    val legCount: Int,
    // P-07 原型列表展示难度（取去程段；高程不可用时为 null）
    val difficulty: String?,
    // 真实缩略图折线（leg.polylineJson 解码，包围盒归一化绘制；F-PLAN 假数据清零）
    val outboundPoints: List<LatLngValue> = emptyList(),
    val returnPoints: List<LatLngValue> = emptyList(),
    // 真实预计耗时（各段 estimatedMin 求和，秒；算不出为 null，显示「—」）
    val totalDurationSec: Long? = null,
)

class PlanListViewModel(
    private val plannedRouteDao: PlannedRouteDao,
) : ViewModel() {

    /** F-PLAN-41：计划线路列表（创建时间倒序，Room Flow 自动刷新） */
    val items: StateFlow<List<PlanListItem>> = plannedRouteDao.observeAllWithLegs()
        .map { routes -> routes.map { it.toItem() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** F-PLAN-42：重命名 */
    fun rename(id: String, name: String): Unit {
        viewModelScope.launch {
            val w = plannedRouteDao.withLegs(id) ?: return@launch
            if (name.isNotBlank()) {
                plannedRouteDao.update(w.route.copy(name = name.trim()))
            }
        }
    }

    /** F-PLAN-42：删除（legs/waypoints 级联） */
    fun delete(id: String): Unit {
        viewModelScope.launch { plannedRouteDao.deleteById(id) }
    }

    /**
     * 复制计划：深拷贝 route + legs + waypoints（F-PLAN 复制）。
     * DAO 只读：route+legs 走现有 @Transaction saveWithLegs，waypoints 走现有 insertWaypoints；
     * 新 legId 映射保证途经点重挂到副本段。名称后缀由 UI 传入本地化文案（plan_copy_suffix）。
     */
    fun duplicate(id: String, copySuffix: String): Unit {
        viewModelScope.launch {
            val w = plannedRouteDao.withLegs(id) ?: return@launch
            val srcLegs = w.legs
            if (srcLegs.isEmpty()) return@launch
            val srcWps = plannedRouteDao.waypointsOfLegs(srcLegs.map { it.id })
            val newRouteId = UUID.randomUUID().toString()
            val legIdMap = srcLegs.associate { it.id to UUID.randomUUID().toString() }
            val newLegs = srcLegs.map {
                it.copy(id = legIdMap.getValue(it.id), plannedRouteId = newRouteId)
            }
            val newRoute = w.route.copy(
                id = newRouteId,
                name = w.route.name + copySuffix,
                createdAt = System.currentTimeMillis(),
            )
            plannedRouteDao.saveWithLegs(newRoute, newLegs) // @Transaction：route + legs 同事务
            val newWps = srcWps.map {
                it.copy(
                    id = UUID.randomUUID().toString(),
                    legId = legIdMap[it.legId] ?: it.legId,
                )
            }
            if (newWps.isNotEmpty()) plannedRouteDao.insertWaypoints(newWps)
        }
    }
}

private fun PlannedRouteWithLegs.toItem() = PlanListItem(
    id = route.id,
    name = route.name,
    totalDistanceM = route.totalDistanceM,
    totalAscentM = route.totalAscentM,
    createdAt = route.createdAt,
    legCount = legs.size,
    difficulty = legs.firstOrNull { it.legType == "OUTBOUND" }?.difficulty,
    outboundPoints = legs.firstOrNull { it.legType == "OUTBOUND" }
        ?.let { PolylineJson.decode(it.polylineJson) }.orEmpty(),
    returnPoints = legs.firstOrNull { it.legType == "RETURN" }
        ?.let { PolylineJson.decode(it.polylineJson) }.orEmpty(),
    totalDurationSec = sumDurationSec(legs.map { it.estimatedMin?.let { m -> m * 60L } }),
)
