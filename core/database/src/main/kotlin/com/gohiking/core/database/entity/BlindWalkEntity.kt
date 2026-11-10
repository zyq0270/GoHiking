package com.gohiking.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 盲步专属信息（盲步 F-BLIND-16；与 trip 1:1）。
 *
 * 为什么不往 trip 表加 6 列：trip 是所有记录的公共表，盲步字段只对一部分记录有意义；
 * 独立表让「盲步记录」的查询只需一次主键命中，也不污染 trip 的导出结构。
 *
 * 坐标统一 GCJ-02（PRD 4.3）。
 */
@Entity(
    tableName = "blind_walk",
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tripId"])],
)
data class BlindWalkEntity(
    @PrimaryKey val tripId: String,
    val targetLat: Double, // GCJ-02
    val targetLng: Double, // GCJ-02
    val targetLabel: String?, // 目标名（生成时 POI 名 / 揭晓后逆地理名）
    val targetKind: String, // POI / REVERSE_GEOCODE / COORDINATE
    val startLat: Double, // GCJ-02
    val startLng: Double, // GCJ-02
    val plannedDistM: Double, // 生成时的直线距离（米）
    val plannedPathM: Double?, // 规划路径长度（米）；路径规划失败时为 null（绝不写 0）
    val seed: Long, // 随机种子（可复现）
    val mode: String, // WALK / BIKE
    val createdAt: Long,
    val revealedAt: Long?, // 揭晓时间戳；null = 未揭晓
)
