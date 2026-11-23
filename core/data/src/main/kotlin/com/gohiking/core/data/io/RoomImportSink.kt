package com.gohiking.core.data.io

import androidx.room.withTransaction
import com.gohiking.core.database.GhDatabase
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import timber.log.Timber

/**
 * Room 落库实现（F-IO-65）：每条记录一个事务——行程 + 点 + 标记 + 媒体引用同事务，
 * 中途异常回滚当前条目不留半条；OVERWRITE = 同事务先删后插。
 */
class RoomImportSink @Inject constructor(private val db: GhDatabase) : ImportSink {

    /**
     * F-IO-10：把备份包 `media/` 条目流式解到 [destDir]（App 私有目录，接线层传
     * context.filesDir 子目录），返回 mediaId → 可重建引用的 file URI。
     * 纯委托 [BackupBuilder.extractMedia]（流式、路径穿越拒绝、单文件上限、不进内存），
     * 不改动 [putTrip] 的单条事务行为——默认导入路径（不含媒体）零变化。
     */
    fun extractMediaTo(
        destDir: File,
        zipInput: InputStream,
        maxBytesPerFile: Long = BackupBuilder.MAX_MEDIA_FILE_BYTES,
    ): Map<String, String> = BackupBuilder.extractMedia(zipInput, destDir, maxBytesPerFile)

    override suspend fun existingTripIds(ids: Collection<String>): Set<String> =
        if (ids.isEmpty()) emptySet() else db.tripDao().existingIds(ids.toList()).toSet()

    override suspend fun suspectedDuplicateTripIds(name: String, startTime: Long): Set<String> =
        if (startTime <= 0) {
            emptySet()
        } else {
            db.tripDao().findSuspectedDuplicate(name, startTime).toSet()
        }

    override suspend fun existingRouteIds(ids: Collection<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        return db.plannedRouteDao().allIds().intersect(ids.toSet())
    }

    override suspend fun putTrip(bundle: TripBundle, overwrite: Boolean) {
        db.withTransaction {
            if (overwrite) {
                db.trackPointDao().deleteOf(bundle.trip.id)
                db.markerDao().deleteOf(bundle.trip.id)
                db.mediaDao().deleteRefsOf(bundle.trip.id)
                // 盲步信息随行程一起删（外键 CASCADE 也会兜底，显式删除避免遗留）
                db.blindWalkDao().deleteOf(bundle.trip.id)
                // 健康样本随行程一起删（可穿戴健康设备落到运动记录；D-78）
                db.healthSampleDao().deleteOf(bundle.trip.id)
                db.tripDao().deleteById(bundle.trip.id)
            }
            // ⚠⚠ 审查修复：**内嵌计划线路必须与 trip 同事务写入**。
            //   原实现只写 `trip.plannedRouteId`，从不落库线路本体 ⇒ `planned_route` 无硬外键
            //   ⇒ 悬空 id 不报错 ⇒ 详情页「关联线路」区块静默消失（用户以为线路没导出）。
            // ⚠ 幂等：同 id 的线路已存在（例如同一个备份导入两次）⇒ **不覆盖**
            //   （用户可能已在本机编辑过这条线路；`REPLACE` 会抹掉他的改动）。
            bundle.plannedRoute?.let { route ->
                val exists = db.plannedRouteDao().allIds().contains(route.route.id)
                if (exists) {
                    Timber.i("导入：计划线路已存在，保留本机版本 routeId=%s", route.route.id)
                } else {
                    db.plannedRouteDao().saveWithLegs(route.route, route.legs)
                    if (route.waypoints.isNotEmpty()) {
                        db.plannedRouteDao().insertWaypoints(route.waypoints)
                    }
                }
            }
            db.tripDao().insert(bundle.trip)
            if (bundle.points.isNotEmpty()) db.trackPointDao().insertAll(bundle.points)
            if (bundle.markers.isNotEmpty()) db.markerDao().insertAll(bundle.markers)
            bundle.media.forEach { db.mediaDao().insertRef(it) }
            // 盲步信息与行程同事务（盲步 F-BLIND-16）
            bundle.blindWalk?.let { db.blindWalkDao().insert(it) }
            // 健康样本与行程同事务（D-78）：**覆盖写**（先删后插），且必须排在行程插入之后
            // —— health_sample 的外键指向 trip(id)，行程行不在库里插样本会被外键拒绝。
            // ⭐ 样本实体自带数据来源两列（sourceId / sourceName；PRD F-WEAR-25）⇒ 原样落库。
            // ⚠ 审查修复：SPC-6-03 —— 导入的是**窗口行**（带窗口五列）⇒ 可能与库里已有的
            //   **同一窗口行**撞唯一键 `(capability, sourceId, windowStartMs)`
            //   ⇒ ⇒ 改用**幂等写入**（`INSERT OR IGNORE`）：撞键的行**跳过**
            //   （PRD `F-WEAR-42` ⑤「同一窗口第二次来时照样命中 ⇒ 不重复落」），
            //   ⚠ **不因一行撞键让整趟导入失败**（老备份的原始行没有窗口列 ⇒ 不撞键 ⇒ 原样落库）。
            db.healthSampleDao().deleteOf(bundle.trip.id)
            if (bundle.health.isNotEmpty()) {
                val inserted = db.healthSampleDao().insertAllIgnore(bundle.health)
                val skipped = inserted.count { it < 0L }
                if (skipped > 0) {
                    Timber.w("导入健康样本：%d 行与库里已有的同一窗口重复（已跳过，不重复落）", skipped)
                }
            }
        }
    }

    override suspend fun putPlannedRoute(bundle: PlannedRouteBundle, overwrite: Boolean) {
        db.withTransaction {
            if (overwrite) db.plannedRouteDao().deleteById(bundle.route.id)
            db.plannedRouteDao().saveWithLegs(bundle.route, bundle.legs)
            if (bundle.waypoints.isNotEmpty()) db.plannedRouteDao().insertWaypoints(bundle.waypoints)
        }
    }
}
