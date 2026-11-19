package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.HealthSourceRow
import com.gohiking.core.database.entity.HealthSourceSummaryRow
import com.gohiking.core.database.entity.HealthSummaryRow
import kotlinx.coroutines.flow.Flow

/**
 * 健康采样点 DAO（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78）。
 *
 * 表结构见 [HealthSampleEntity]：只新增一张表，trip 表不加列。
 *
 * ⚠ **聚合按来源分组**（PRD F-WEAR-25）：同一个量（心率 / 血氧…）可能同时来自手机传感器链
 * 和某台设备 ⇒ `GROUP BY` 必须带 `sourceId`，否则 avg/max/min 会把两台设备的值**混算**
 * （那是伪数据：用户看到的"平均心率"根本不存在）。
 */
@Dao
interface HealthSampleDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(item: HealthSampleEntity)

    /** 批量写入（导入 / 批量刷盘） */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(items: List<HealthSampleEntity>)

    /**
     * 某次行程的全部样本，按设备时间轴升序（导出用）。
     *
     * ⚠⚠ 排序键 = **`(timestamp ASC, id ASC)`**（2026-11-20 补）：窗口行的 `timestamp`
     *   = **窗口起点** ⇒ **同一窗口、不同来源的多行时间戳完全相同**
     *   ⇒ 而「**每个窗口选一行**」（PRD `F-WEAR-44` ⑰）要判「哪一条是**最新落库**的」
     *   ⇒ ⚠ 窗口行上**没有落库时刻**信号 ⇒ 只能靠**顺序**表达
     *   ⇒ `id` = **自增主键** = **插入顺序** = **落库顺序**
     *   ⇒ ⇒ 加 `, id ASC` ⇒ **列表里较后的那条 = 较晚落库的那条**（口径确定）。
     * ⚠ 少了这个 `id ASC` ⇒ SQLite 在并列行上的顺序**不作保证**（取决于查询计划 / 索引）
     *   ⇒ 将来任何「每窗口选一行」的用法都会**偶发选错**。
     */
    @Query("SELECT * FROM health_sample WHERE tripId = :tripId ORDER BY timestamp ASC, id ASC")
    suspend fun byTripId(tripId: String): List<HealthSampleEntity>

    /**
     * 记录详情页「健康数据」区块的数据源（曲线 + 实时刷新）。
     *
     * ⚠⚠ 排序键同样是 **`(timestamp ASC, id ASC)`** —— 理由见 [byTripId]。
     */
    @Query("SELECT * FROM health_sample WHERE tripId = :tripId ORDER BY timestamp ASC, id ASC")
    fun observeByTripId(tripId: String): Flow<List<HealthSampleEntity>>

    /**
     * 按**能力 + 来源**聚合（平均 / 最高 / 最低 / 条数）；详情页用，**不改 TripEntity**。
     *
     * ⚠ `GROUP BY capability, sourceId`：**多源并存时不得混算**（PRD F-WEAR-25）。
     * ⚠ `sourceName` 取 `MIN(sourceName)` —— 只是「该组里任意一条的快照」，
     * **不是**「最新的名字」（用 `MAX` 会制造出「取最新名字」的假语义）；
     * 该组全为 null 时结果仍是 null（SQLite 的 MIN 忽略 null）。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY capability, sourceId",
    )
    suspend fun summaryOf(tripId: String): List<HealthSummaryRow>

    /**
     * 某次行程里出现过的**数据来源清单**（详情页「按来源分组统计」用）。
     *
     * ⚠ 同样用 `MIN(sourceName)` 取该来源的显示名快照（非「最新名字」）。
     */
    @Query(
        "SELECT sourceId, MIN(sourceName) AS sourceName, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY sourceId",
    )
    suspend fun sourcesOf(tripId: String): List<HealthSourceRow>

    /**
     * 按**能力 + 来源**聚合，并带上**最近一条**的时刻（分组摘要用；PRD F-WEAR-25）。
     *
     * ⚠ 与 [summaryOf] 同样的分组键（`capability, sourceId`）⇒ **多源不混算**。
     * ⚠ 多了 `MAX(timestamp) AS lastAtMs` ⇒ 界面能回答「这个来源最后一次是什么时候在报」
     *   （也用来判断「当前生效源」= 最近在报的那个）。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt, " +
            "MAX(timestamp) AS lastAtMs " +
            "FROM health_sample WHERE tripId = :tripId GROUP BY capability, sourceId",
    )
    suspend fun summaryBySource(tripId: String): List<HealthSourceSummaryRow>

    // —— 常态采集样本（tripId IS NULL；PRD F-WEAR-35）——
    //
    // ⚠ **可空列不参与外键检查** ⇒ 常态样本没有行程主人 ⇒ 只能**按时间范围**查。

    /**
     * 常态样本（不挂行程）按时间范围查（epoch 毫秒，闭区间），按时间轴升序。
     *
     * ⚠⚠ **排序同样是 `(timestamp ASC, id ASC)`** —— 理由见 [allBetween] 的说明：
     * 窗口行的 `timestamp` = 窗口起点 ⇒ **同一窗口的多行 `timestamp` 相同**
     * ⇒ 「**每个窗口选一行**」（PRD `F-WEAR-44` ⑰）只能靠顺序判「最新落库」
     * ⇒ ⇒ 顺序必须确定 ⇒ `id`（自增主键 = 插入顺序 = 落库顺序）**必须进排序键**。
     */
    @Query(
        "SELECT * FROM health_sample WHERE tripId IS NULL " +
            "AND timestamp >= :fromMs AND timestamp <= :toMs ORDER BY timestamp ASC, id ASC",
    )
    suspend fun ambientBetween(fromMs: Long, toMs: Long): List<HealthSampleEntity>

    /** 常态样本按时间范围**分组统计**（数据类 → 来源 → 统计；不混算）。 */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt, " +
            "MAX(timestamp) AS lastAtMs " +
            "FROM health_sample WHERE tripId IS NULL AND timestamp >= :fromMs AND timestamp <= :toMs " +
            "GROUP BY capability, sourceId",
    )
    suspend fun ambientSummaryBySource(fromMs: Long, toMs: Long): List<HealthSourceSummaryRow>

    /**
     * 全部常态样本（不挂行程），按时间轴升序（健康板块「最近采集」用）。
     *
     * ⚠⚠ 排序键同样是 **`(timestamp ASC, id ASC)`** —— 理由见 [byTripId]。
     */
    @Query("SELECT * FROM health_sample WHERE tripId IS NULL ORDER BY timestamp ASC, id ASC")
    fun observeAmbient(): Flow<List<HealthSampleEntity>>

    /**
     * **该（能力 + 来源 + 时刻）是否已落过库**（**任意行**：窗口行 + 老原始行都算）。
     *
     * ## ⚠ 为什么需要它
     *
     * 华为的分钟块是**一次性拉回**的 ⇒ 每次重连都会把**同一批历史**再拉一遍
     * ⇒ 若照落 ⇒ **同一条测量值被反复落库**（库按重连次数线性膨胀，
     * 而这些行的测量时刻与值**完全相同** ⇒ 是纯粹的重复）。
     *
     * ⚠ **不用唯一索引**：实时推流设备（戒指 1 Hz）**同一秒可能来两条**（能力 + 来源 + 时刻相同）
     * ⇒ 唯一索引会把它们**静默丢掉一条**（数据丢失）⇒ 改成**写入前查一次**。
     *
     * ## ⚠⚠ **别拿它给「窗口行」去重**（PRD `F-WEAR-42` ⑤ 的坑）
     *
     * 它**不区分行类型** ⇒ 老版本落下的**原始行**（`windowStartMs IS NULL`，
     * `timestamp` = 那一分钟的**分钟头**）会**挡住同分钟起点的窗口行**
     * ⇒ 那个窗口的聚合行**永远落不进库**。
     * ⇒ **窗口行的去重一律用 [existsWindowAt]**（只认窗口行）。
     *
     * @return 已存在 ⇒ 大于 0（跳过写入）；没有 ⇒ 0。
     */
    @Query(
        "SELECT COUNT(*) FROM health_sample " +
            "WHERE capability = :capability AND sourceId = :sourceId AND timestamp = :timestamp",
    )
    suspend fun existsAt(capability: String, sourceId: String, timestamp: Long): Int

    /**
     * **该（能力 + 来源 + 窗口起点）是否已落过「窗口行」**（常态落库去重用；PRD `F-WEAR-42` ⑤）。
     *
     * ## ⚠⚠ 为什么必须**只认窗口行**（老原始行不挡路）
     *
     * ⚠⚠ **老原始行与窗口行会撞键**：
     * - 新落库的**窗口行**：`timestamp` = **窗口起点**（如 11:00）；
     * - 老版本落下的**原始行**（`windowStartMs IS NULL`）：`timestamp` = **那一分钟的分钟头**（如 11:00）。
     *
     * ⇒ 两者 `timestamp` **完全相同** ⇒ 若去重键只按 `timestamp` 算，
     * **老原始行会把同分钟起点的窗口行挡在门外** ⇒ 那个窗口的聚合行**永远落不进库**
     * （真机实证 2026-11-19：当天心率产出 11 个窗口、库里只有 8 个；
     * 缺的三个窗口在库里都有**同分钟的原始行**）。
     *
     * ⇒ **去重只在「窗口行」之间做** ⇒ 老原始行**不参与去重、不挡路**
     *   （老原始行**留在库里**：历史原样，且仍有分钟级信息可用）。
     *
     * ## ⚠ 「同一窗口不重复落」**仍然有效**
     *
     * ⚠ 华为每次重连都会把**同一批历史**再拉一遍 ⇒ 若窗口行之间不去重，
     * 库会**按重连次数线性膨胀** ⇒ 本查询**只看窗口行**（`windowStartMs IS NOT NULL`）
     * ⇒ 同一窗口第二次来时照样命中 ⇒ 不重复落。
     *
     * @param windowStartMs 窗口起点（窗口行的 `timestamp` 就是它）。
     * @return 已存在**窗口行** ⇒ 大于 0；没有（**含只有老原始行的情况**）⇒ 0。
     */
    @Query(
        "SELECT COUNT(*) FROM health_sample " +
            "WHERE capability = :capability AND sourceId = :sourceId " +
            "AND windowStartMs IS NOT NULL AND windowStartMs = :windowStartMs",
    )
    suspend fun existsWindowAt(capability: String, sourceId: String, windowStartMs: Long): Int

    /**
     * **全部**样本（常态样本 + 行程样本都算）按时间范围查（健康页画历史曲线用）。
     *
     * ⚠ **不按 `tripId` 过滤**：健康页要的是「这台设备这段时间测过什么」⇒
     * 记录期间的样本（挂在行程上）**也要**画进同一张曲线
     * ⇒ 否则用户在「记录中」测的数据在健康页的曲线上会**凭空缺一段**。
     *
     * ## ⚠⚠⚠ 排序必须钉死成 `(timestamp ASC, id ASC)`（2026-11-19 修）
     *
     * ⚠ **只写 `ORDER BY timestamp ASC` 是不够的**：**窗口行的 `timestamp` = 窗口起点**
     *   ⇒ **同一个窗口、不同来源的多行 `timestamp` 完全相同**
     *   ⇒ 而「**每个窗口选一行**」（PRD `F-WEAR-44` ⑰）要判定「**哪一条是最新落库的**」
     *   ⇒ ⚠ **窗口行上没有任何「落库时刻」信号**（表里只有 `timestamp` 一列时间；
     *     `receivedAtMs` 在读库时**退回** `timestamp` ⇒ 两者恒等）
     *   ⇒ ⇒ 「最新落库」只能靠**顺序**表达 ⇒ ⇒ **顺序必须确定**。
     *
     * ⇒ `id` 是**自增主键** = **插入顺序** = 落库顺序
     *   ⇒ 加 `, id ASC` ⇒ **同一 `timestamp` 内按落库先后返回**
     *   ⇒ ⇒ 「列表里较后的那条」**恒等于**「较晚落库的那条」⇒ 选取口径**确定**。
     * ⚠ 少了这个 `id ASC` ⇒ SQLite 在并列行上的顺序**不作保证**（取决于查询计划 / 索引）
     *   ⇒ 「最新落库那条」会**偶发选错** ⇒ 合计与曲线会**偶发对不上**。
     *
     * @param fromMs 起始时刻（epoch 毫秒，含）。
     * @param toMs 结束时刻（epoch 毫秒，含）。
     */
    @Query(
        "SELECT * FROM health_sample WHERE timestamp >= :fromMs AND timestamp <= :toMs " +
            "ORDER BY timestamp ASC, id ASC",
    )
    suspend fun allBetween(fromMs: Long, toMs: Long): List<HealthSampleEntity>

    /** 覆盖导入前先清掉该行程的健康样本 */
    @Query("DELETE FROM health_sample WHERE tripId = :tripId")
    suspend fun deleteOf(tripId: String)

    @Query("DELETE FROM health_sample")
    suspend fun clear()
}

/**
 * **落一行「窗口行」**（常态落库的去重口径 —— **唯一出处**；PRD `F-WEAR-42` ⑤）。
 *
 * ## ⚠ 去重键 = (能力, 来源, **窗口起点**)，且**只认窗口行**
 *
 * ⚠⚠ **老原始行不挡路** —— 老版本落下的原始行（`windowStartMs IS NULL`）的 `timestamp`
 *   = 那一分钟的**分钟头**；新落库的窗口行 `timestamp` = **窗口起点**
 *   ⇒ 同分钟时两者 `timestamp` **完全相同**
 *   ⇒ 若去重时把原始行也算进去 ⇒ **那个窗口的聚合行永远落不进库**（真机实证 2026-11-19：
 *   当天心率产出 11 个窗口、库里只有 8 个，缺的三个窗口在库里都有同分钟的原始行）。
 *   ⇒ 这里**只查窗口行**（见 [HealthSampleDao.existsWindowAt]）⇒ 老原始行不参与去重。
 *
 * ⚠ **同一窗口不重复落** —— 华为每次重连都会把**同一批历史**再拉一遍
 *   ⇒ 窗口行之间**仍然去重** ⇒ 库不会按重连次数线性膨胀。
 *
 * ⚠ **不用唯一索引**：实时推流设备（戒指 1 Hz）**同一秒可能来两条**
 *   ⇒ 唯一索引会把它们**静默丢掉一条**（数据丢失）⇒ 改成**写入前查一次**。
 *
 * @return 真的落了 ⇒ true；**同一窗口已存在** ⇒ false（跳过，**不覆盖**）。
 */
suspend fun HealthSampleDao.insertWindowRowIfAbsent(entity: HealthSampleEntity): Boolean {
    // ⚠ **只有窗口行才落库**（PRD `F-WEAR-42`：原始样本只作聚合输入）
    //   ⇒ 窗口列为空 ⇒ 压根不是窗口行 ⇒ 不落（结构上正常路径不会走到这里）
    val windowStartMs = entity.windowStartMs ?: return false
    // ⚠ **去重只问「窗口行」** ⇒ 老原始行不挡路（同分钟起点的窗口行照样能落进去）
    if (existsWindowAt(entity.capability, entity.sourceId, windowStartMs) > 0) return false
    insert(entity)
    return true
}
