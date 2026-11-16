package com.gohiking.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 健康采样点（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78 / WEARABLE-HEALTH-DEVICE §8.1）。
 *
 * 为什么不往 trip 表加列：trip 是所有记录的公共表，健康数据只对「戴设备记录的行程」有意义；
 * 独立表让详情页的汇总在**查询时聚合**（见 [HealthSummaryRow]）⇒ 迁移只需 CREATE TABLE + 两条索引。
 *
 * - [capability]：wire 值（HEART_RATE / SPO2…），枚举即协议，未知值降级为 UNKNOWN；
 * - [timestamp]：**设备时间轴**（已同步，epoch 毫秒），不是手机接收时间；
 * - [value]：**非空** —— 设备没上报的样本不进库（绝不写 0 冒充，PRD 红线）。
 *
 * 随行程删除自动跟随（外键 CASCADE；仓库层删除见 TripRepository）。
 */
@Entity(
    tableName = "health_sample",
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["tripId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tripId"]), Index(value = ["tripId", "timestamp"])],
)
data class HealthSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val capability: String,
    val timestamp: Long,
    val value: Double,
)

/**
 * 某项能力的汇总（记录详情页「健康数据」区块消费；**查询时聚合**，不落 TripEntity）。
 *
 * avg/max/min 为 null 表示该能力**没有可用样本**（绝不写 0 冒充，PRD 红线）；
 * cnt 为该能力下的样本条数。
 */
data class HealthSummaryRow(
    val capability: String,
    val avg: Double?,
    val max: Double?,
    val min: Double?,
    val cnt: Int,
)
