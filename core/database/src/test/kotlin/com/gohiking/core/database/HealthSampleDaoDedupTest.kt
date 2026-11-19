package com.gohiking.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gohiking.core.database.dao.HealthSampleDao
import com.gohiking.core.database.dao.insertWindowRowIfAbsent
import com.gohiking.core.database.entity.HealthSampleEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * **常态落库的去重口径**（PRD `F-WEAR-42` ⑤）—— **真实 SQLite**（Room in-memory + Robolectric）。
 *
 * ## 钉死什么（2026-11-19 真机落库排查 ⇒ 所有者要求）
 *
 * 1. ⚠⚠ **老原始行不挡路** —— 库里有一条**同分钟头的原始行**（窗口列 NULL）
 *    ⇒ **同分钟起点的窗口行仍然能落进去**；
 * 2. ⚠ **同一窗口不重复落** —— 库里已有**同一窗口的窗口行** ⇒ **不再落第二行**
 *    （华为每次重连都会把同一批历史再拉一遍 ⇒ 窗口行之间必须继续去重）。
 *
 * ## ⚠ 为什么必须用**真库真 SQL**
 *
 * ⚠ 这次的根因**就在 SQL 里**（去重键只按 `timestamp` 算 ⇒ 老原始行与窗口行撞键）
 * ⇒ 用「假 DAO」测**测不到** ⇒ 这里跑真实的 Room + 真实的 SQLite。
 *
 * ⚠ 生产与单测**共用** [insertWindowRowIfAbsent] ⇒ 这里断言的行为就是真机落库的行为。
 */
@RunWith(RobolectricTestRunner::class)
// ⚠ 固定 SDK 34：Robolectric 4.11 不支持 SDK 35（会抛 "Unsupported SDK"）。
@Config(sdk = [34])
class HealthSampleDaoDedupTest {

    private lateinit var db: GhDatabase
    private lateinit var dao: HealthSampleDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GhDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.healthSampleDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 窗口起点（2026-11-19T11:00:00Z；**对齐 30 分钟刻**）。 */
    private val t0 = 1_795_086_000_000L

    private val cap = "HEART_RATE"
    private val src = "WEARABLE|huawei-watch|dev-1|heart-rate"

    /** 一条**窗口行**（窗口五列齐全；`timestamp` = 窗口起点）。 */
    private fun windowRow(
        timestamp: Long = t0,
        capability: String = cap,
        sourceId: String = src,
        value: Double = 72.0,
    ) = HealthSampleEntity(
        tripId = null,
        capability = capability,
        timestamp = timestamp,
        value = value,
        sourceId = sourceId,
        sourceName = "华为手表",
        windowStartMs = timestamp,
        windowEndMs = timestamp + 30 * 60_000L,
        minValue = value,
        maxValue = value,
        sampleCount = 30,
    )

    /**
     * 一条**老原始行**（老版本落下的：窗口五列全空；`timestamp` = 那一分钟的**分钟头**）。
     */
    private fun rawRow(
        timestamp: Long = t0,
        capability: String = cap,
        sourceId: String = src,
        value: Double = 70.0,
    ) = HealthSampleEntity(
        tripId = null,
        capability = capability,
        timestamp = timestamp,
        value = value,
        sourceId = sourceId,
        sourceName = "华为手表",
    )

    /** 库里落在某个时刻附近的行（按时间范围查）。 */
    private suspend fun rowsAround(fromMs: Long, toMs: Long) = dao.allBetween(fromMs, toMs)

    // ------------------------------------------------------------------ ① 老原始行不挡路

    /**
     * ⚠⚠ **老原始行不挡同分钟起点的窗口行**（这次的根因）。
     *
     * ⚠ 老原始行的 `timestamp` = **分钟头**；窗口行的 `timestamp` = **窗口起点**
     * ⇒ 11:00 这一分钟两者**完全相同** ⇒ 老去重口径（只按 `timestamp`）会撞键
     * ⇒ 那个窗口的聚合行**永远落不进库**（真机实证：当天心率 11 个窗口只落进 8 个）。
     */
    @Test
    fun `老原始行不挡同分钟起点的窗口行`() = runBlocking {
        // ⚠ 库里先有一条**老原始行**（窗口列为 NULL、timestamp = 分钟头）
        dao.insert(rawRow(timestamp = t0))
        // ⚠ 老去重口径**确实**会命中它 ⇒ 这正是撞键的根源（保留这条断言做对照）
        assertEquals(1, dao.existsAt(cap, src, t0))

        // ⚠⚠ 新口径（**只认窗口行**）⇒ **不命中** ⇒ 窗口行能落进去
        assertEquals(0, dao.existsWindowAt(cap, src, t0))

        // ⚠⚠ **真的落进去了**
        assertTrue(dao.insertWindowRowIfAbsent(windowRow(timestamp = t0)))

        val rows = rowsAround(t0 - 1, t0 + 1)
        // ⚠ **两行共存**：老原始行**没被删**（历史原样）+ 窗口行**落进来了**
        assertEquals(2, rows.size)
        assertEquals("老原始行必须仍在库里", 1, rows.count { it.windowStartMs == null })
        assertEquals("窗口行必须落进来", 1, rows.count { it.windowStartMs == t0 })
    }

    // ------------------------------------------------------------------ ② 同一窗口不重复落

    /**
     * ⚠ **同一窗口不重复落**（去重**仍然有效**）。
     *
     * ⚠ 华为每次重连都会把**同一批历史**再拉一遍 ⇒ 若窗口行之间不去重
     * ⇒ 库会**按重连次数线性膨胀**。
     */
    @Test
    fun `同一窗口不重复落`() = runBlocking {
        assertTrue(dao.insertWindowRowIfAbsent(windowRow(timestamp = t0)))

        // ⚠ 第二次来（重连 ⇒ 同一批历史再拉一遍）⇒ **不再落第二行**
        assertTrue(!dao.insertWindowRowIfAbsent(windowRow(timestamp = t0)))

        val rows = rowsAround(t0 - 1, t0 + 1)
        assertEquals(1, rows.size)
        assertEquals(t0, rows.single().windowStartMs)
    }

    /** ⚠ **重连重拉同一批历史 ⇒ 库不膨胀**（连落 5 次也只有 1 行）。 */
    @Test
    fun `重连重拉同一批历史不会让库膨胀`() = runBlocking {
        repeat(5) { dao.insertWindowRowIfAbsent(windowRow(timestamp = t0)) }
        assertEquals(1, rowsAround(t0 - 1, t0 + 1).size)
    }

    // ------------------------------------------------------------------ ③ 别的维度互不挡

    /** ⚠ **不同窗口 / 不同能力 / 不同来源互不挡**（去重键是三元组，不是单看时刻）。 */
    @Test
    fun `不同窗口 不同能力 不同来源互不挡`() = runBlocking {
        val next = t0 + 30 * 60_000L
        assertTrue(dao.insertWindowRowIfAbsent(windowRow(timestamp = t0)))
        // ⚠ 下一个窗口
        assertTrue(dao.insertWindowRowIfAbsent(windowRow(timestamp = next)))
        // ⚠ 别的能力（同一时刻）
        assertTrue(dao.insertWindowRowIfAbsent(windowRow(timestamp = t0, capability = "SPO2")))
        // ⚠ 别的来源（同一时刻、同一能力）
        assertTrue(
            dao.insertWindowRowIfAbsent(
                windowRow(timestamp = t0, sourceId = "WEARABLE|ring|ring-1|heart-rate"),
            ),
        )

        assertEquals(4, rowsAround(t0 - 1, next + 1).size)
    }

    // ------------------------------------------------------------------ ④ 形状兜底

    /** ⚠ **非窗口行落不进来**（窗口列为 NULL ⇒ 不是窗口行 ⇒ 不落；PRD `F-WEAR-42`）。 */
    @Test
    fun `非窗口行落不进来`() = runBlocking {
        assertTrue(!dao.insertWindowRowIfAbsent(rawRow(timestamp = t0)))
        assertEquals(0, rowsAround(t0 - 1, t0 + 1).size)
    }
}
