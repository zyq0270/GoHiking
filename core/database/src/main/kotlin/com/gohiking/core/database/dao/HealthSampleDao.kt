package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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
    suspend fun insert(item: HealthSampleEntity): Unit

    /** 批量写入（导入 / 批量刷盘） */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(items: List<HealthSampleEntity>): Unit

    // ---- 审查修复：STD-6-02 / D-147 落库去重改成**原子幂等**（按**归属域**分治）----
    //
    // ⚠⚠ **为什么不能「先查后插」**：「查」与「插」之间有**窗口期**
    //   ⇒ 中途失败留半截数据 ⇒ 两轮并发时**同一窗口可能重复落**
    //   ⇒ 与 PRD `F-WEAR-42` ⑤「同一窗口第二次来时照样命中 ⇒ **不重复落**」的保证有缝隙。
    //
    // ⇒ ⇒ 改成**单条语句**的 `INSERT OR IGNORE` ⇒ 幂等由**唯一索引**兜底
    //   （`(tripId, capability, sourceId, windowStartMs)`，见 [HealthSampleEntity] 的 `Index` 声明）
    //   ⇒ 撞键 ⇒ **不写**（返回 **-1**）⇒ **天然原子**、**天然幂等**。
    // ⚠ **老原始行不受影响**：唯一键含 `windowStartMs` ⇒ `windowStartMs IS NULL` 的原始行
    //   **互不冲突**（SQLite 的唯一索引视 NULL 互不相等）⇒ 老原始行照旧留在库里。
    //
    // ⚠⚠⚠ **D-147：唯一索引的键里带 `tripId`（归属域）** ⇒
    //   **行程行**（`tripId` 非 NULL）⇒ 唯一索引**生效** ⇒ 撞键被挡下；
    //   **常态行**（`tripId IS NULL`）⇒ ⚠ **唯一索引不生效**（SQLite 视 NULL 互不相等）
    //   ⇒ ⇒ 常态行走**事务内先查后插**（[insertWindowRowIfAbsentOnce] 内部按域分派）
    //   ⇒ ⇒ **两个域互不挡路**（旧键不含 `tripId` ⇒ 记录期 1 分钟窗口与常态 30 分钟窗口
    //   在 :00/:30 起点相同 ⇒ 互相挡路 ⇒ 常态那半小时被**静默丢弃**）。

    /** 单行**幂等**写入（撞唯一键 ⇒ 不写 ⇒ 返回 -1；写进去 ⇒ 返回行 id）。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(item: HealthSampleEntity): Long

    /** 批量**幂等**写入（逐行返回行 id；被唯一键挡下的行 ⇒ -1）。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(items: List<HealthSampleEntity>): List<Long>

    /**
     * **原子**落一行「窗口行」（落库去重的**唯一入口**；PRD `F-WEAR-42` ⑤）。
     *
     * ## ⚠ 与 [insertWindowRowIfAbsent] 的区别
     *
     * - [insertWindowRowIfAbsent]：返回 `Boolean`（落没落），实现走**本方法**；
     * - 本方法：返回**行 id**（`-1` = 没落 ⇒ 不是窗口行 **或** 同一窗口已存在）。
     *
     * ## ⚠ 去重口径（**只认窗口行** + **按归属域分治**）
     *
     * ⚠ **老原始行不挡路** —— 老版本落下的原始行（`windowStartMs IS NULL`）的 `timestamp`
     *   = 那一分钟的**分钟头**；窗口行的 `timestamp` = **窗口起点**
     *   ⇒ 同分钟时两者 `timestamp` **完全相同**
     *   ⇒ 若去重时把原始行也算进去 ⇒ **那个窗口的聚合行永远落不进库**（真机实证 2026-11-19：
     *   当天心率产出 11 个窗口、库里只有 8 个，缺的三个窗口在库里都有同分钟的原始行）。
     *   ⇒ ⇒ 唯一键只由**窗口行**触发（原始行的 `windowStartMs` 为 NULL ⇒ 撞不了键）。
     *
     * ## ⭐ D-147：**行程行**与**常态行**各自去重、**互不挡路**
     *
     * - **行程行**（`tripId` 非 NULL）⇒ 唯一索引（键含 `tripId`）**生效**
     *   ⇒ 撞键 ⇒ `INSERT OR IGNORE` 不写 ⇒ **单语句原子幂等**；
     * - **常态行**（`tripId IS NULL`）⇒ ⚠ SQLite 的唯一索引**视 NULL 互不相等**
     *   ⇒ 唯一索引**不生效** ⇒ 改由 [existsAmbientWindowAt] **先查后插**
     *   ⇒ ⚠ **本方法带 `@Transaction`** ⇒ 事务在 `BEGIN` 处取**写锁**
     *   ⇒ ⇒ 与其它写者**串行** ⇒ 「查」与「插」之间**没有竞态窗口**。
     *
     * @param row 要落的窗口行（`windowStartMs` 为 null ⇒ **不是窗口行** ⇒ 不落 ⇒ 返回 -1）。
     * @return 行 id（> 0）；**没落**（不是窗口行 / 同一窗口已存在）⇒ -1。
     */
    @Transaction
    suspend fun insertWindowRowIfAbsentOnce(row: HealthSampleEntity): Long {
        // ⚠ **只有窗口行才落库**（PRD `F-WEAR-42`：原始样本只作聚合输入）
        //   ⇒ 窗口列为空 ⇒ 压根不是窗口行 ⇒ 不落（结构上正常路径不会走到这里）
        val windowStart = row.windowStartMs ?: return -1L
        // ⚠ **行程行**：唯一索引的键含 `tripId`（非 NULL）⇒ 约束生效 ⇒ 撞键 ⇒ 不写（-1）
        if (row.tripId != null) return insertIgnore(row)
        // ⚠ **常态行**：唯一索引对 NULL 不生效 ⇒ 先查后插（同一事务 ⇒ 与其它写者串行 ⇒ 无竞态）
        if (existsAmbientWindowAt(row.capability, row.sourceId, windowStart) > 0) return -1L
        return insertIgnore(row)
    }

    /**
     * **批量原子**落若干行「窗口行」（一轮落库的**唯一口径**；PRD `F-WEAR-42` ⑤）。
     *
     * ⚠ **整体一个事务** ⇒ 中途失败**不留半截数据**（旧的「逐行写」会留）。
     * ⚠ **非窗口行直接剔除**（`windowStartMs IS NULL` ⇒ 不是窗口行 ⇒ 不落）。
     * ⚠ **按归属域分治**（D-147）⇒ 行程行走唯一索引、常态行走事务内先查后插 ⇒ **互不挡路**。
     *
     * @param rows 本轮要落的窗口行。
     * @return 逐行的行 id（被去重挡下的行 ⇒ -1）；一行都没落 ⇒ 空列表。
     */
    @Transaction
    suspend fun insertWindowRowsIfAbsent(rows: List<HealthSampleEntity>): List<Long> {
        // ⚠ **只有窗口行才落库** ⇒ 非窗口行在这里就被剔掉（不占位、不写）
        val windows = rows.filter { it.windowStartMs != null }
        if (windows.isEmpty()) return emptyList()
        return windows.map { insertWindowRowIfAbsentOnce(it) }
    }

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
     * 某次行程的**窗口行**（导出专用；PRD `F-WEAR-42` ③「导出与统计同一口径」）。
     *
     * ⚠⚠ 审查修复：导出此前走 [byTripId]（**不过滤** `windowStartMs`）⇒ 老库里残留的
     *   **原始行**（v9 之前写入、`windowStartMs IS NULL`）会被一并导出，`ImportEngine`
     *   又原样还原 ⇒ 用户「导出→导入」一次，健康段就多出一份本不该存在的原始行，
     *   而详情页统计（只读窗口行）与导出文件条数**终身不一致**。
     * ⇒ 导出改用本方法（与 `summaryOf` / `sourcesOf` / `summaryBySource` 同一个过滤条件）。
     */
    @Query(
        "SELECT * FROM health_sample WHERE tripId = :tripId AND windowStartMs IS NOT NULL " +
            "ORDER BY timestamp ASC, id ASC",
    )
    suspend fun windowsOfTrip(tripId: String): List<HealthSampleEntity>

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
     *
     * ## ⚠⚠ 审查修复：SPC-6-02 **只读「窗口行」**（`windowStartMs IS NOT NULL`）
     *
     * ⚠⚠ **老原始行（`windowStartMs IS NULL`）不参与统计**：
     *   原始行与窗口行**混算** avg/max/min ⇒ 出来的平均值**用户从没测过**（伪数据）。
     *   ⇒ 与 PRD `F-WEAR-42` ③「导出与记录详情统计**同一口径**（都读聚合行）」、
     *     `F-WEAR-44` ⑨「曲线与当天合计一律以『**落库窗口行**』为准…原始分钟样本不参与」对齐。
     *
     * ## ⚠ 审查修复：STD-6-03 **排序键钉死** = `(capability ASC, sourceId ASC)`
     *
     * ⚠ `GROUP BY` 查询的行序**不作保证**（取决于查询计划 / 索引）
     *   ⇒ ⇒ 补 `ORDER BY`（⚠ 只能引用**结果集里有的列** ⇒ 用分组键）。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId AND windowStartMs IS NOT NULL " +
            "GROUP BY capability, sourceId ORDER BY capability ASC, sourceId ASC",
    )
    suspend fun summaryOf(tripId: String): List<HealthSummaryRow>

    /**
     * 某次行程里出现过的**数据来源清单**（详情页「按来源分组统计」用）。
     *
     * ⚠ 同样用 `MIN(sourceName)` 取该来源的显示名快照（非「最新名字」）。
     *
     * ## ⚠⚠ 审查修复：SPC-6-02 **只认「窗口行」**（`windowStartMs IS NOT NULL`）
     *
     * ⚠ 口径与 [summaryOf] 一致 ⇒ 详情页的「来源清单」与「分组统计」**同一口径**
     *   （老原始行不参与 ⇒ 不出现在清单里）。
     *
     * ## ⚠ 审查修复：STD-6-03 **排序键钉死** = `sourceId ASC`（分组键 ⇒ 结果集里有）。
     */
    @Query(
        "SELECT sourceId, MIN(sourceName) AS sourceName, COUNT(*) AS cnt " +
            "FROM health_sample WHERE tripId = :tripId AND windowStartMs IS NOT NULL " +
            "GROUP BY sourceId ORDER BY sourceId ASC",
    )
    suspend fun sourcesOf(tripId: String): List<HealthSourceRow>

    /**
     * 按**能力 + 来源**聚合，并带上**最近一条**的时刻（分组摘要用；PRD F-WEAR-25）。
     *
     * ⚠ 与 [summaryOf] 同样的分组键（`capability, sourceId`）⇒ **多源不混算**。
     * ⚠ 多了 `MAX(timestamp) AS lastAtMs` ⇒ 界面能回答「这个来源最后一次是什么时候在报」
     *   （也用来判断「当前生效源」= 最近在报的那个）。
     *
     * ## ⚠⚠ 审查修复：SPC-6-02 **只读「窗口行」**（`windowStartMs IS NOT NULL`）
     *
     * ⚠ 口径与 [summaryOf] 一致（原始行不参与统计 ⇒ 不混算）。
     *
     * ## ⚠ 审查修复：STD-6-03 **排序键钉死** = `(capability ASC, sourceId ASC)`
     *
     * ⚠ 与 [summaryOf] 同一排序键 ⇒ 两个查询的行序**可互相对照**。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt, " +
            "MAX(timestamp) AS lastAtMs " +
            "FROM health_sample WHERE tripId = :tripId AND windowStartMs IS NOT NULL " +
            "GROUP BY capability, sourceId ORDER BY capability ASC, sourceId ASC",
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

    /**
     * 常态样本按时间范围**分组统计**（数据类 → 来源 → 统计；不混算）。
     *
     * ## ⚠⚠ 审查修复：SPC-6-02 **只读「窗口行」**（`windowStartMs IS NOT NULL`）
     *
     * ⚠ 与 [summaryBySource] 同一口径 ⇒ 健康页「当天合计」与记录详情统计**可互相对照**
     *   （老原始行不参与 ⇒ 不混算）。
     *
     * ## ⚠ 审查修复：STD-6-03 **排序键钉死** = `(capability ASC, sourceId ASC)`（分组键）。
     */
    @Query(
        "SELECT capability, sourceId, MIN(sourceName) AS sourceName, " +
            "AVG(value) AS avg, MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt, " +
            "MAX(timestamp) AS lastAtMs " +
            "FROM health_sample WHERE tripId IS NULL AND timestamp >= :fromMs AND timestamp <= :toMs " +
            "AND windowStartMs IS NOT NULL " +
            "GROUP BY capability, sourceId ORDER BY capability ASC, sourceId ASC",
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
     * **该（能力 + 来源 + 窗口起点）是否已落过「常态窗口行」**（`tripId IS NULL`）。
     *
     * ## ⚠ 为什么只给**常态行**留这个查询（行程行不需要）
     *
     * - **行程行**（`tripId` 非 NULL）⇒ 唯一索引的键含 `tripId` ⇒ **约束生效**
     *   ⇒ 撞键由 `INSERT OR IGNORE` 挡下 ⇒ **不需要**先查（也不该查 ⇒ 少一套口径）；
     * - **常态行**（`tripId IS NULL`）⇒ ⚠ SQLite 的唯一索引**视 NULL 互不相等**
     *   ⇒ 唯一索引**不生效** ⇒ 只能**先查后插**（见 [insertWindowRowIfAbsentOnce]）。
     *
     * ⚠⚠ **旧口径（不含归属域）会让两个域互相挡路**（D-147 修的数据丢失根因）：
     *   记录期 1 分钟窗口与常态 30 分钟窗口在 **:00 / :30 起点相同**、来源串也相同
     *   ⇒ 常态那半小时的聚合行被**静默丢弃** ⇒ ⇒ 本查询**必须带 `tripId IS NULL`**。
     *
     * ## ⚠⚠ 为什么必须**只认窗口行**（老原始行不挡路）
     *
     * ⚠⚠ **老原始行与窗口行会撞键**：
     * - 新落库的**窗口行**：`timestamp` = **窗口起点**（如 11:00）；
     * - 老版本落下的**原始行**（`windowStartMs IS NULL`）：`timestamp` = **那一分钟的分钟头**（如 11:00）。
     *
     * ⇒ 两者 `timestamp` **完全相同** ⇒ 若去重时把原始行也算进去，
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
     * @return 已存在**同域窗口行** ⇒ 大于 0；没有（**含只有老原始行的情况**）⇒ 0。
     */
    @Query(
        "SELECT COUNT(*) FROM health_sample " +
            "WHERE tripId IS NULL AND capability = :capability AND sourceId = :sourceId " +
            "AND windowStartMs IS NOT NULL AND windowStartMs = :windowStartMs",
    )
    suspend fun existsAmbientWindowAt(capability: String, sourceId: String, windowStartMs: Long): Int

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
    suspend fun deleteOf(tripId: String): Unit

    @Query("DELETE FROM health_sample")
    suspend fun clear(): Unit
}

/**
 * **落一行「窗口行」**（落库去重的**唯一入口** —— **唯一出处**；PRD `F-WEAR-42` ⑤）。
 *
 * ## ⚠ 去重键 = (归属域, 能力, 来源, **窗口起点**)，且**只认窗口行**
 *
 * ⚠⚠ **老原始行不挡路** —— 老版本落下的原始行（`windowStartMs IS NULL`）的 `timestamp`
 *   = 那一分钟的**分钟头**；新落库的窗口行 `timestamp` = **窗口起点**
 *   ⇒ 同分钟时两者 `timestamp` **完全相同**
 *   ⇒ 若去重时把原始行也算进去 ⇒ **那个窗口的聚合行永远落不进库**（真机实证 2026-11-19：
 *   当天心率产出 11 个窗口、库里只有 8 个，缺的三个窗口在库里都有同分钟的原始行）。
 *   ⇒ ⇒ 去重**只认窗口行**（唯一键含 `windowStartMs`）⇒ 老原始行不参与去重。
 *
 * ⚠ **同一窗口不重复落** —— 华为每次重连都会把**同一批历史**再拉一遍
 *   ⇒ 窗口行之间**仍然去重** ⇒ 库不会按重连次数线性膨胀。
 *
 * ## ⚠⚠ 审查修复：STD-6-02 / D-147 落库改成**原子幂等**（不再是「先查后插」）
 *
 * ⚠ 原来的「先 `existsWindowAt` 再 `insert`」是**非原子两步** ⇒ 中途失败留半截数据
 *   ⇒ 两轮并发时可能同窗口重复落 ⇒ 与 PRD `F-WEAR-42` ⑤ 的保证有缝隙。
 * ⇒ ⇒ 本函数改为**委托**给 [HealthSampleDao.insertWindowRowIfAbsentOnce]
 *   （**行程行**走 `INSERT OR IGNORE` + 唯一索引；**常态行**走同一事务内的先查后插）
 *   ⇒ 两条路径都**原子 + 幂等**，且**两个域互不挡路**。
 *
 * @return 真的落了 ⇒ true；**同一窗口已存在**（或不是窗口行）⇒ false（跳过，**不覆盖**）。
 */
suspend fun HealthSampleDao.insertWindowRowIfAbsent(entity: HealthSampleEntity): Boolean {
    // ⚠ **只有窗口行才落库**（PRD `F-WEAR-42`：原始样本只作聚合输入）
    //   ⇒ 窗口列为空 ⇒ 压根不是窗口行 ⇒ 不落（结构上正常路径不会走到这里）
    // ⚠ **去重按归属域分治**（D-147）⇒ 老原始行不挡路、同一窗口不重复落、行程与常态互不挡路
    return insertWindowRowIfAbsentOnce(entity) >= 0L
}
