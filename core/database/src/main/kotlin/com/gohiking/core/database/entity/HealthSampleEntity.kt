package com.gohiking.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 健康采样点（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78 / WEARABLE-HEALTH-DEVICE §8.1）。
 *
 * 为什么不往 trip 表加列：trip 是所有记录的公共表，健康数据只对「戴设备记录的行程」有意义；
 * 独立表让详情页的汇总在**查询时聚合**（见 [HealthSummaryRow]）⇒ 迁移只需 CREATE TABLE + 索引。
 *
 * - [capability]：wire 值（HEART_RATE / SPO2…），枚举即协议，未知值降级为 UNKNOWN；
 * - [timestamp]：**设备时间轴**（已同步，epoch 毫秒），不是手机接收时间；
 * - [value]：**非空** —— 设备没上报的样本不进库（绝不写 0 冒充，PRD 红线）；
 * - [sourceId] / [sourceName]：**数据来源**（PRD F-WEAR-25）—— 同一个量可能同时来自
 *   手机传感器链和某台设备 ⇒ 每条样本都要带来源，否则多源并存时汇总会**混算**（伪数据）。
 *
 * ## ⭐ [tripId] **可空**（PRD `F-WEAR-35`「健康数据常态采集」）
 *
 * - `null` = **常态采集样本**：不挂任何行程（随时记录，PRD §6.11.6 / `F-WEAR-36`「健康」板块）；
 * - 非 null = 该行程的样本：随行程删除自动跟随（外键 CASCADE；仓库层删除见 TripRepository）。
 *
 * ⚠ **可空列不参与外键检查**（SQLite 语义：NULL 不等于任何值 ⇒ 外键匹配不上 ⇒ 不检查）
 *   ⇒ 删行程**不会**动到 `tripId IS NULL` 的常态样本 ⇒ 一张表覆盖「运动期间」与「常态」两种用途。
 * ⚠ 反过来：常态样本**没有主人** ⇒ 清理只能由用户显式操作（PRD `F-WEAR-37`：不设保留期）。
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
    indices = [
        Index(value = ["tripId"]),
        Index(value = ["tripId", "timestamp"]),
        // 按来源分组统计走这条索引（tripId + capability + sourceId）
        Index(value = ["tripId", "capability", "sourceId"]),
        // 审查修复：D-147 窗口行去重键**按域分治**（归属域 + 能力 + 来源 + 窗口起点）**唯一**
        //
        // ⚠⚠ **归属域 = `tripId`**（行程行 = 该行程 id；常态行 = NULL）⇒
        //   **行程行之间**撞键 ⇒ 被这条唯一索引挡下 ⇒ 幂等落库（PRD `F-WEAR-42` ⑤）；
        //   **常态行之间**撞键 ⇒ ⚠ **唯一索引不生效**（SQLite 的唯一索引视 NULL 互不相等）
        //   ⇒ 常态行改由**事务内先查后插**去重（见 `HealthSampleDao.insertAmbientWindowRowsIfAbsent`）。
        //
        // ⚠⚠ **旧键 (能力, 来源, 窗口起点) 不含归属域 ⇒ 两个域互相挡路**（审查修复前的数据丢失根因）：
        //   ① 行程行（记录期 1 分钟窗口）与常态行（常态 30 分钟窗口）在 **:00 / :30 起点相同**
        //      ⇒ 常态那半小时的聚合行被**静默丢弃**；
        //   ② 导入副本只改 `tripId`（`ImportEngine` 的 `reid`）⇒ 副本整份健康数据撞键被**静默丢弃**；
        //   ③ 相邻两场记录的首窗口起点相同 ⇒ 后一场那行被**静默丢弃**；
        //   ④ `MIGRATION_10_11` 的清重复**跨 tripId 分组** ⇒ **升级即删掉另一条行程的窗口行**。
        //   ⇒ ⇒ 键里**必须带 `tripId`**。
        //
        // ⚠ **老原始行不受影响**：`windowStartMs` 为 NULL 的行**互不冲突**
        //   ⇒ 老原始行照旧留在库里、不挡路（PRD `F-WEAR-42` ⑤「去重只认窗口行」）。
        Index(value = ["tripId", "capability", "sourceId", "windowStartMs"], unique = true),
    ],
)
data class HealthSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /**
     * 归属行程 id（**可空**）。
     *
     * - 非空 ⇒ 该行程的样本，**随行程级联删除**（外键 CASCADE）；
     * - null ⇒ **常态采集样本**（不挂行程；删行程**不会**动它 —— NULL 不参与外键检查）。
     */
    val tripId: String? = null,
    val capability: String,
    val timestamp: Long,
    val value: Double,
    /**
     * **数据来源的稳定标识**（PRD F-WEAR-25）。
     *
     * - 取值 = 仲裁层 `DataSourceId` 的 wire 串（`KIND|vendorId|deviceId|channel`），
     *   **不含 MAC / 序列号**（F-WEAR-18）；
     * - 无来源时 = [UNKNOWN_SOURCE_ID]（**非空**：空串会被误当成「某个匿名来源」）；
     * - ⚠ 带 `DEFAULT 'unknown'`：**迁移 SQL 必须与这个默认值逐字一致** ——
     *   Room 的迁移校验会**逐列比对默认值**，不一致 ⇒
     *   "Migration didn't properly handle ..."（升级即崩溃）。
     * - ⚠⚠ **v7 已随 v0.8.0 发布** ⇒ 本表形状**不可再改 v7** ⇒ 来源两列与 `tripId` 可空
     *   走 **MIGRATION_7_8**（Room v8）；改已发布版本的形状 ⇒ 老库身份哈希对不上 ⇒
     *   Room 启动即抛 "Room cannot verify the data integrity"（**App 启动即崩溃** ——
     *   2026-11-19 真机实测踩过这个坑）。
     */
    @ColumnInfo(defaultValue = "'unknown'")
    val sourceId: String = UNKNOWN_SOURCE_ID,
    /**
     * **来源显示名的快照**（可空）：写样本那一刻的显示名
     * （"HUAWEI WATCH GT 3 Pro" / "本机气压计"）。
     *
     * ⚠ 存快照而不是回头查设备登记 —— 解绑 / 改名**不影响已写入的样本**（F-WEAR-19）。
     */
    val sourceName: String? = null,
    /** 聚合窗口起点（epoch 毫秒）；**null = 原始样本行**（不是聚合行）。 */
    val windowStartMs: Long? = null,
    /** 聚合窗口终点（epoch 毫秒，= 起点 + 窗口长度）；**null = 原始样本行**。 */
    val windowEndMs: Long? = null,
    /** 窗口内最低值（**仅均值窗口有意义**；其它为 null）。 */
    val minValue: Double? = null,
    /** 窗口内最高值（**仅均值窗口有意义**；其它为 null）。 */
    val maxValue: Double? = null,
    /** 窗口内参与聚合的样本条数；**null = 原始样本行**。 */
    val sampleCount: Int? = null,
) {
    companion object {
        /**
         * **无来源**时的占位来源标识。
         *
         * ⚠ core:database 不依赖 core:wearable ⇒ 这里与领域层的
         * `com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID` **同值但各存一份**
         * （改一处必须改另一处；`core/data` 侧两边都可见，用领域层那份）。
         */
        const val UNKNOWN_SOURCE_ID: String = "unknown"
    }
}

/**
 * 某项能力**按来源分组**后的汇总（记录详情页「健康数据」区块消费；**查询时聚合**，不落 TripEntity）。
 *
 * ⚠ **多源并存时 avg/max/min 不得混算**（PRD F-WEAR-25）⇒ 聚合的分组键是
 * `capability + sourceId`（同一个源的心率与另一个源的心率是两个组）。
 *
 * avg/max/min 为 null 表示该组**没有可用样本**（绝不写 0 冒充，PRD 红线）；
 * cnt 为该组下的样本条数。
 *
 * @property sourceId 来源的稳定标识。
 * @property sourceName 来源显示名**快照**（取该组里任意一条的快照；该组全为 null 时为 null）。
 */
data class HealthSummaryRow(
    val capability: String,
    val sourceId: String,
    val sourceName: String?,
    val avg: Double?,
    val max: Double?,
    val min: Double?,
    val cnt: Int,
)

/**
 * 某次行程里出现过的**数据来源**（详情页「按来源分组统计」用；**查询时聚合**）。
 *
 * @property sourceId 来源的稳定标识。
 * @property sourceName 来源显示名**快照**（该来源下任意一条的快照；全为 null 时为 null）。
 * @property cnt 该来源在本行程的样本条数（所有能力合计）。
 */
data class HealthSourceRow(
    val sourceId: String,
    val sourceName: String?,
    val cnt: Int,
)

/**
 * 某数据类 + 某来源的**分组统计**（带**最近一条**的时刻；查询时聚合）。
 *
 * ⚠ **多源并存时不得混算**（PRD F-WEAR-25）：分组键 = `capability + sourceId`。
 *
 * @property lastAtMs 该组**最近一条**样本的时刻（= 该来源的最后一次上报时间）；
 *   「当前生效源」用它判断（最新在报的那个源）。
 */
data class HealthSourceSummaryRow(
    val capability: String,
    val sourceId: String,
    val sourceName: String?,
    val avg: Double?,
    val max: Double?,
    val min: Double?,
    val cnt: Int,
    val lastAtMs: Long?,
)
