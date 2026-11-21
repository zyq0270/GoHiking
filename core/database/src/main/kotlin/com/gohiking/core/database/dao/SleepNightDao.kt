package com.gohiking.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import kotlinx.coroutines.flow.Flow

/**
 * **睡眠 DAO**（一夜 + 若干段；PRD `F-WEAR-44` ㉔）。
 *
 * ## ⚠ 为什么是 **abstract class** 而不是 interface
 *
 * Room 的「**具体方法**上挂 `@Transaction`」这一套在 Kotlin 里**只有 abstract class 能用**：
 * interface 的默认方法要靠 `-Xjvm-default=all` 才会生成真正的 JVM 默认方法
 * （本仓库**没开**这个编译选项 ⇒ Room 会直接报编译错）⇒ ⇒ 「替换语义」的方法只能放在抽象类里。
 *
 * ## ⭐⭐ 写入语义 = **替换**（不是追加）
 *
 * 去重键 = **(来源, 本夜首段起点)**（见 [SleepNightEntity]）⇒ 同一来源的**同一觉**只应有一行。
 *
 * ⚠⚠ **为什么去重键不是「(归属日, 来源)」**：
 *   一天可以睡多次（夜里一觉 + 白天补一觉）⇒ 旧键会把**同一天的第二觉整段吞掉**（数据丢失）
 *   ⇒ ⇒ 新键 = `(sourceId, fallAsleepAtMs)` ⇒ 「同一觉」被认成同一行（⇒ 替换），
 *   而「同一天的另一觉」**各存各的**（⇒ 不丢）。
 *
 * ⚠ 若照「追加」写 ⇒ 同一夜会有**两套分段**（旧的 + 新的）⇒ 界面画出来是**两段重叠的条**
 *   ⇒ 总时长也翻倍 ⇒ **伪数据**。
 * ⇒ ⇒ 写入必须走 [replaceNight]：**先删旧段、再更新夜行**，且**整体在一个事务里**
 * （中途失败 ⇒ 库里仍是**上一份完整数据**，不会留下「夜行已更新但段是旧的」这种半截状态）。
 */
@Dao
abstract class SleepNightDao {

    /** 插入一夜，返回自增 id。 */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertNight(entity: SleepNightEntity): Long

    /** 更新一夜（按主键匹配）。 */
    @Update
    abstract suspend fun updateNight(entity: SleepNightEntity): Unit

    /**
     * 删掉某一夜（**整行**删）。
     *
     * ⚠ 段会**随夜级联删除**（`sleep_segment.nightId` 的 FK 是 `ON DELETE CASCADE`）
     *   ⇒ ⇒ 不会留下「指向不存在的一夜的孤儿段」。
     */
    @Query("DELETE FROM sleep_night WHERE id = :nightId")
    abstract suspend fun deleteNight(nightId: Long): Unit

    /** 删掉某一夜的**全部**分段（替换语义的第一步）。 */
    @Query("DELETE FROM sleep_segment WHERE nightId = :nightId")
    abstract suspend fun deleteSegmentsOf(nightId: Long): Unit

    /** 批量写入分段。 */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertSegments(list: List<SleepSegmentEntity>): Unit

    /**
     * 按**去重键**取那一夜；没有 ⇒ null。
     *
     * ⚠ 去重键 = **(来源, 本夜首段起点)** ⇒ 这是「替换语义」里判断「该不该插入」的依据
     *   （库里已有 ⇒ 走更新，不走插入）。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE sourceId = :sourceId AND fallAsleepAtMs = :fallAsleepAtMs LIMIT 1",
    )
    abstract suspend fun nightByKey(sourceId: String, fallAsleepAtMs: Long): SleepNightEntity?

    /**
     * **同源**且区间**精确重叠**的那些夜（替换语义第 2 步的候选）。
     *
     * ## ⚠⚠ 判据 = **半开区间**（精确重叠，**禁止 epsilon**）
     *
     * - 重叠 ⇔ `old.fallAsleepAtMs < new.wakeUpAtMs AND old.wakeUpAtMs > new.fallAsleepAtMs`；
     * - ⚠ **相接不算重叠**（`old.wakeUpAtMs == new.fallAsleepAtMs` ⇒ **不删**）
     *   ⇒ ⇒ **白天补觉**（前一觉 07:05 醒、补觉 13:00 睡）**不会被误删**；
     * - ⚠⚠ **禁止放宽（epsilon）**：放宽会把「**相邻但独立**」的两段睡眠判成重叠
     *   ⇒ ⇒ **误删合法补觉** ⇒ ⇒ 半开区间就是最终判据。
     *
     * @param sourceId 来源（⚠ **只看同源** ⇒ 不同源互不影响）。
     * @param newFallAsleepAtMs 新夜的入睡时刻。
     * @param newWakeUpAtMs 新夜的醒来时刻。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE sourceId = :sourceId " +
            "AND fallAsleepAtMs < :newWakeUpAtMs AND wakeUpAtMs > :newFallAsleepAtMs " +
            "ORDER BY fallAsleepAtMs ASC, id ASC",
    )
    abstract suspend fun nightsOverlappingSameSource(
        sourceId: String,
        newFallAsleepAtMs: Long,
        newWakeUpAtMs: Long,
    ): List<SleepNightEntity>

    /**
     * 与给定**时间窗口**有重叠的那些夜（**半开区间**：窗口 = `[windowStartMs, windowEndMs)`）。
     *
     * ⚠⚠ **为什么要有「区间读法」**：归属日是「**起始日**」口径 ⇒ 一觉 23:10 → 07:05
     *   归在 **D-1** ⇒ ⇒ 按**归属日**查 **D** 那一天**查不到**它
     *   ⇒ ⇒ 「界面看的是哪一天」必须用**区间**来判（⚠ 跨午夜的夜仍要命中）。
     *
     * ⚠ **半开区间** ⇒ **边界相接**不算重叠（夜的结束 == 窗口的开始 / 夜的开始 == 窗口的结束
     *   ⇒ **不命中**）；⚠ 两个**完全相同**的区间则是**相交**的（交集非空）⇒ 命中。
     *
     * ⚠⚠ **排序键钉死 = `(fallAsleepAtMs ASC, sourceId ASC, id ASC)`**
     *   （`id` 兜底 ⇒ 连「同起点同来源」的两行也**顺序确定** ⇒ 界面不会「跳动」）。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE fallAsleepAtMs < :windowEndMs AND wakeUpAtMs > :windowStartMs " +
            "ORDER BY fallAsleepAtMs ASC, sourceId ASC, id ASC",
    )
    abstract suspend fun nightsOverlapping(
        windowStartMs: Long,
        windowEndMs: Long,
    ): List<SleepNightEntity>

    /**
     * 与 [nightsOverlapping] **同一口径**的 Flow 版（睡眠页 / 日历的实时刷新用）。
     *
     * ⚠ 排序键与 [nightsOverlapping] **逐字一致** ⇒ 冷读与实时流不会打架。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE fallAsleepAtMs < :windowEndMs AND wakeUpAtMs > :windowStartMs " +
            "ORDER BY fallAsleepAtMs ASC, sourceId ASC, id ASC",
    )
    abstract fun observeNightsOverlapping(
        windowStartMs: Long,
        windowEndMs: Long,
    ): Flow<List<SleepNightEntity>>

    /**
     * 某个 **(起始日, 来源)** 的那些夜（⚠ **可能有多夜** ⇒ 返回 List）。
     *
     * ⚠⚠ **为什么不是「单条」**：新去重键下「一源一天可多夜」（夜里一觉 + 白天补一觉）
     *   ⇒ ⇒ 单条语义**失效** ⇒ ⇒ 要单条的话由调用方自己从 List 里挑（⚠ 那是**口径**，归界面那一层）。
     *
     * ⚠ 排序键钉死 = `(fallAsleepAtMs ASC, id ASC)`。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE localDateEpochDay = :localDateEpochDay AND sourceId = :sourceId " +
            "ORDER BY fallAsleepAtMs ASC, id ASC",
    )
    abstract suspend fun nightsAt(
        localDateEpochDay: Long,
        sourceId: String,
    ): List<SleepNightEntity>

    /**
     * 按**归属日范围**取夜（**闭区间**：含两端）。
     *
     * ⚠⚠ **排序键钉死 = `(localDateEpochDay ASC, sourceId ASC, id ASC)`**
     *   （与仓库既有「排序键钉死」的规矩一致，见 `HealthSampleDao` 的 `(timestamp ASC, id ASC)`）：
     *   ⚠ 少了第二键 ⇒ 同一天多个来源时**顺序不作保证**（取决于查询计划 / 索引）
     *   ⇒ ⇒ 同样的数据每次渲染顺序可能不同 ⇒ 界面会「跳动」；
     *   ⚠ 少了第三键 ⇒ 同一天**同一来源的多个夜**（补觉）顺序同样不作保证
     *   ⇒ ⇒ **第三键 `id ASC` 不能省**。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE localDateEpochDay BETWEEN :startEpochDay AND :endEpochDay " +
            "ORDER BY localDateEpochDay ASC, sourceId ASC, id ASC",
    )
    abstract suspend fun nightsBetween(startEpochDay: Long, endEpochDay: Long): List<SleepNightEntity>

    /**
     * 取若干夜的**全部分段**。
     *
     * ⚠⚠ **排序键钉死 = `(startMs ASC, id ASC)`**：段按开始时刻升序
     *   （`id` 兜底 ⇒ 同一开始时刻的两段也**顺序确定**）。
     */
    @Query("SELECT * FROM sleep_segment WHERE nightId IN (:nightIds) ORDER BY startMs ASC, id ASC")
    abstract suspend fun segmentsOf(nightIds: List<Long>): List<SleepSegmentEntity>

    /**
     * 按**归属日范围**观察夜（**闭区间**；睡眠页 / 日历的实时刷新用）。
     *
     * ⚠ 排序键与 [nightsBetween] **完全一致** ⇒ 冷读与实时流的口径不会打架。
     */
    @Query(
        "SELECT * FROM sleep_night WHERE localDateEpochDay BETWEEN :startEpochDay AND :endEpochDay " +
            "ORDER BY localDateEpochDay ASC, sourceId ASC, id ASC",
    )
    abstract fun observeNightsBetween(
        startEpochDay: Long,
        endEpochDay: Long,
    ): Flow<List<SleepNightEntity>>

    /**
     * **替换式**写入一夜（去重键 = **(来源, 本夜首段起点)**）。
     *
     * ## 步骤（**整体一个事务** ⇒ 中途失败不留半截状态）
     *
     * 1. 按 **(来源, 首段起点)** 查已有行（[nightByKey]）⇒ 记下它的 id；
     * 2. ⚠ **删掉同源、区间精确重叠的【其它】旧夜**（见下「取舍」）；
     * 3. 已有 ⇒ **更新**那一行（沿用原 id ⇒ 段的 FK 不变）；没有 ⇒ **插入**（拿新 id）；
     * 4. **先删旧段**（否则会留下两套分段 ⇒ 重叠的条 + 时长翻倍）；
     * 5. **再写新段**（`nightId` 一律用第 3 步定下来的那个 id）。
     *
     * ## ⚠⚠ 第 2 步的取舍：**「源方最新数据覆盖该时段」**
     *
     * - 第 2 步是**整行删除** ⇒ ⇒ 源方二次落库时若数据被**截短**（例如设备只回传了前半夜），
     *   旧夜里**不重叠的那截尾部**会**一起被清掉**；
     * - ⚠ 这是**有意**的取舍：睡眠的数据源（设备 / 厂商接口）是**「这一觉的权威快照」**
     *   ⇒ ⇒ 库里应当反映「**源方现在怎么说**」⇒ ⇒ **不做增量拼接**（拼接 ⇒ 源方删掉的一段
     *   永远留在库里 ⇒ 那是**幽灵数据** ⇒ 更糟）；
     * - ⇒ ⇒ 口径：**同一来源的同一时段 ⇒ 以最新一次落库为准**。
     *
     * ## ⚠⚠ 「相接不算重叠」 ⇒ 补觉不会被误删
     *
     * - 判据是**半开区间**（`old.fall < new.wake && old.wake > new.fall`）
     *   ⇒ ⇒ `old.wake == new.fall`（前觉 07:05 醒、补觉 13:00 睡）**不删**；
     * - ⚠⚠ **禁止引入 epsilon**：放宽 ⇒ 「相邻但独立」的两段被判成重叠 ⇒ **误删合法补觉**。
     *
     * @param night 夜行（`id` 字段会被忽略：以库里已有的 id 为准）。
     * @param segments 该夜的分段（`nightId` 字段会被覆盖为实际的夜 id）。
     * @return 这一夜的 id。
     */
    @Transaction
    open suspend fun replaceNight(night: SleepNightEntity, segments: List<SleepSegmentEntity>): Long {
        // 1) 按去重键找已有行
        val existingId = nightByKey(night.sourceId, night.fallAsleepAtMs)?.id
        // 2) ⚠ 先删同源、区间精确重叠的【其它】旧夜（半开区间 ⇒ 相接不删 ⇒ 补觉安全）
        nightsOverlappingSameSource(night.sourceId, night.fallAsleepAtMs, night.wakeUpAtMs)
            .filter { it.id != existingId }
            .forEach { deleteNight(it.id) }
        // 3) 更新或插入
        val nightId = if (existingId == null) {
            insertNight(night)
        } else {
            updateNight(night.copy(id = existingId))
            existingId
        }
        // 4) ⚠ **先删旧段**（替换语义的关键一步；不删 ⇒ 同一夜会有两套分段）
        deleteSegmentsOf(nightId)
        if (segments.isNotEmpty()) {
            insertSegments(segments.map { it.copy(nightId = nightId) })
        }
        return nightId
    }
}
