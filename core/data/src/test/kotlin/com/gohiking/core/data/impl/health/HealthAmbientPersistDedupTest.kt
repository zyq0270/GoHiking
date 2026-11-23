package com.gohiking.core.data.impl.health

import com.gohiking.core.data.arbitration.AmbientRowPlanner
import com.gohiking.core.database.dao.HealthSampleDao
import com.gohiking.core.database.dao.insertWindowRowIfAbsent
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.HealthSourceRow
import com.gohiking.core.database.entity.HealthSourceSummaryRow
import com.gohiking.core.database.entity.HealthSummaryRow
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.GranularitySettings
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **常态落库的去重口径**（PRD `F-WEAR-42` ⑤）—— **生产行形状 × 生产去重函数**。
 *
 * ## 钉死什么
 *
 * 1. ⚠ **生产规划器产出的行**，去重键就是**窗口起点**（`timestamp` = `windowStartMs`）
 *    ⇒ 去重键不会因为「行形状变了」而错位；
 * 2. ⚠⚠ **老原始行不挡路** —— 库里有一条**同分钟头的原始行**（窗口列 NULL）
 *    ⇒ **同分钟起点的窗口行仍然能落进去**；
 * 3. ⚠ **同一窗口不重复落** —— 库里已有**同一窗口的窗口行** ⇒ **不再落第二行**。
 *
 * ## ⚠ 与 `:core:database` 那条测试的分工
 *
 * ⚠ **真 SQL**（`windowStartMs IS NOT NULL` 那个条件）由 `:core:database` 的
 *   Robolectric 测试用**真实 SQLite** 验；这里验的是**行形状 ⇒ 去重键**这一段
 *   ⇒ 两边合起来才是完整口径。
 */
class HealthAmbientPersistDedupTest {

    /** 窗口起点（2026-11-19T11:00:00Z；**对齐 30 分钟刻**）。 */
    private val t0 = 1_795_086_000_000L

    private val src = "WEARABLE|huawei-watch|dev-1|heart-rate"

    /** 用**生产**的规划器造出一行窗口行（形状与真机落库完全一致）。 */
    private fun producedRow(atMs: Long = t0): HealthSampleEntity {
        val planner = AmbientRowPlanner(GranularitySettings(), GranularityScenario.AMBIENT)
        // ⚠ 窗口内的两条样本
        planner.accept(
            metric = MetricClass.HEART_RATE,
            capability = HealthCapability.HEART_RATE,
            sourceId = src,
            sourceName = "华为手表",
            value = 70.0,
            measuredAtMs = atMs,
        )
        planner.accept(
            metric = MetricClass.HEART_RATE,
            capability = HealthCapability.HEART_RATE,
            sourceId = src,
            sourceName = "华为手表",
            value = 80.0,
            measuredAtMs = atMs + 60_000,
        )
        // ⚠ 下一个窗口的第一条样本 ⇒ **前一个窗口定稿** ⇒ 产出一行
        val finalized = planner.accept(
            metric = MetricClass.HEART_RATE,
            capability = HealthCapability.HEART_RATE,
            sourceId = src,
            sourceName = "华为手表",
            value = 90.0,
            measuredAtMs = atMs + 30 * 60_000L,
        )
        return planner.toRows(finalized).single()
    }

    /** 一条**老原始行**（老版本落下的：窗口五列全空；`timestamp` = 那一分钟的**分钟头**）。 */
    private fun rawRow(atMs: Long = t0) = HealthSampleEntity(
        tripId = null,
        capability = "HEART_RATE",
        timestamp = atMs,
        value = 70.0,
        sourceId = src,
        sourceName = "华为手表",
    )

    // ------------------------------------------------------------------ ① 行形状 ⇒ 去重键

    /** ⚠ **生产行的去重键 = 窗口起点**（`timestamp` 就是 `windowStartMs`）。 */
    @Test
    fun `生产行的去重键就是窗口起点`() {
        val row = producedRow()
        assertNotNull("窗口行必须有窗口起点", row.windowStartMs)
        assertEquals(t0, row.windowStartMs)
        // ⚠ **时间戳 = 窗口起点** ⇒ 去重键（窗口起点）与时间戳**逐字一致** ⇒ 不会错位
        assertEquals(row.windowStartMs, row.timestamp)
        // ⚠ 常态行：不挂行程
        assertEquals(null, row.tripId)
    }

    // ------------------------------------------------------------------ ② 老原始行不挡路

    /** ⚠⚠ **老原始行不挡同分钟起点的窗口行**（这次的根因）。 */
    @Test
    fun `老原始行不挡同分钟起点的窗口行`() = runBlocking {
        val dao = FakeHealthSampleDao()
        // ⚠ 库里先有一条**老原始行**（窗口列为 NULL、timestamp = 分钟头）
        dao.insert(rawRow(atMs = t0))

        val row = producedRow(atMs = t0)
        // ⚠⚠ **窗口行照样落进去**（老原始行不参与去重、不挡路）
        assertTrue(dao.insertWindowRowIfAbsent(row))

        // ⚠ **两行共存**（老原始行**没被删**、窗口行**落进来了**）
        assertEquals(2, dao.rows.size)
        assertEquals(1, dao.rows.count { it.windowStartMs == null })
        assertEquals(1, dao.rows.count { it.windowStartMs == t0 })
    }

    // ------------------------------------------------------------------ ③ 同一窗口不重复落

    /** ⚠ **同一窗口不重复落**（华为重连重拉同一批历史 ⇒ 库不膨胀）。 */
    @Test
    fun `同一窗口不重复落`() = runBlocking {
        val dao = FakeHealthSampleDao()
        val row = producedRow(atMs = t0)

        assertTrue(dao.insertWindowRowIfAbsent(row))
        // ⚠ 第二次来（重连 ⇒ 同一批历史再拉一遍）⇒ **不再落第二行**
        assertTrue(!dao.insertWindowRowIfAbsent(row))

        assertEquals(1, dao.rows.size)
        assertEquals(t0, dao.rows.single().windowStartMs)
    }

    /** ⚠ **连落 5 次也只有 1 行**（库不按重连次数线性膨胀）。 */
    @Test
    fun `重连重拉同一批历史不会让库膨胀`() = runBlocking {
        val dao = FakeHealthSampleDao()
        val row = producedRow(atMs = t0)
        repeat(5) { dao.insertWindowRowIfAbsent(row) }
        assertEquals(1, dao.rows.size)
    }
}

/**
 * **[HealthSampleDao] 的内存假实现**（只实现落库去重这一段）。
 *
 * ⚠ `insertIgnore` / `insertAllIgnore` **照抄生产语义**：`INSERT OR IGNORE` + 唯一索引
 *   `(tripId, capability, sourceId, windowStartMs)` ⇒ 撞键 ⇒ **不写**（返回 -1）。
 *   ⇒ ⇒ **老原始行**（`windowStartMs IS NULL`）**撞不了键** ⇒ **不挡路**。
 *   ⚠⚠ **D-147：唯一键含归属域 `tripId`** ⇒ **行程行与常态行互不撞键**、
 *   **不同行程之间也不撞键**（旧键不含归属域 ⇒ 会互相挡路 ⇒ 静默丢数据）。
 *   （真实 SQL 由 `:core:database` 的 Robolectric 测试用**真实 SQLite** 验。）
 */
private class FakeHealthSampleDao : HealthSampleDao {

    /** 库里的行（假实现 ⇒ 直接放内存里）。 */
    val rows = mutableListOf<HealthSampleEntity>()

    /** 自增主键（假实现 ⇒ 自己发号）。 */
    private var nextId = 1L

    override suspend fun insert(item: HealthSampleEntity) {
        rows += item.copy(id = nextId++)
    }

    override suspend fun insertAll(items: List<HealthSampleEntity>) {
        items.forEach { insert(it) }
    }

    /** ⚠ **幂等写入**：撞唯一键 ⇒ 不写 ⇒ 返回 -1。 */
    override suspend fun insertIgnore(item: HealthSampleEntity): Long {
        if (item.windowStartMs != null && rows.any { it.hitsWindowKeyOf(item) }) return -1L
        val id = nextId++
        rows += item.copy(id = id)
        return id
    }

    /** ⚠ **批量幂等写入**：逐行返回行 id（撞键 ⇒ -1）。 */
    override suspend fun insertAllIgnore(items: List<HealthSampleEntity>): List<Long> =
        items.map { insertIgnore(it) }

    /** ⚠ **只认常态窗口行**（= 生产 SQL 的语义；老原始行**不算存在**、行程行**不挡常态行**）。 */
    override suspend fun existsAmbientWindowAt(
        capability: String,
        sourceId: String,
        windowStartMs: Long,
    ): Int = rows.count {
        it.tripId == null &&
            it.capability == capability &&
            it.sourceId == sourceId &&
            it.windowStartMs != null &&
            it.windowStartMs == windowStartMs
    }

    /** ⚠ **唯一键** = (归属域, 能力, 来源, 窗口起点)（只对窗口行生效）。 */
    private fun HealthSampleEntity.hitsWindowKeyOf(other: HealthSampleEntity): Boolean =
        tripId == other.tripId &&
            capability == other.capability &&
            sourceId == other.sourceId &&
            windowStartMs != null &&
            windowStartMs == other.windowStartMs

    // ⚠ 其余方法本测试用不到 ⇒ 直接报错（**别让假实现悄悄吞掉调用**）

    override suspend fun byTripId(tripId: String): List<HealthSampleEntity> = unused()

    // ⚠ 导出专用（只读窗口行）；本测试用不到 ⇒ unused()
    override suspend fun windowsOfTrip(tripId: String): List<HealthSampleEntity> = unused()

    override fun observeByTripId(tripId: String): Flow<List<HealthSampleEntity>> = unused()

    override suspend fun summaryOf(tripId: String): List<HealthSummaryRow> = unused()

    override suspend fun sourcesOf(tripId: String): List<HealthSourceRow> = unused()

    override suspend fun summaryBySource(tripId: String): List<HealthSourceSummaryRow> = unused()

    override suspend fun ambientBetween(fromMs: Long, toMs: Long): List<HealthSampleEntity> = unused()

    override suspend fun ambientSummaryBySource(
        fromMs: Long,
        toMs: Long,
    ): List<HealthSourceSummaryRow> = unused()

    override fun observeAmbient(): Flow<List<HealthSampleEntity>> = unused()

    override suspend fun allBetween(fromMs: Long, toMs: Long): List<HealthSampleEntity> = unused()

    override suspend fun deleteOf(tripId: String): Unit = unused()

    override suspend fun clear(): Unit = unused()

    private fun <T> unused(): T = throw IllegalStateException("本测试不该调用这个方法")
}
