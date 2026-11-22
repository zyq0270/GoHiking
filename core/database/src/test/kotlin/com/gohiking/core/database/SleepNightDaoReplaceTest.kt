package com.gohiking.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gohiking.core.database.dao.SleepNightDao
import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * **睡眠的「替换语义」与「区间读法」**（PRD `F-WEAR-44` ㉔）—— **真实 SQLite**（Room in-memory + Robolectric）。
 *
 * ## ⭐⭐ 去重键 = **(来源, 本夜首段起点)**
 *
 * ⚠⚠ **为什么不是「(归属日, 来源)」**：一天可以睡多次（夜里一觉 + 白天补一觉）
 *   ⇒ 旧键会把**同一天的第二觉整段吞掉**（**数据丢失**）
 *   ⇒ ⇒ 新键 = `(sourceId, fallAsleepAtMs)` ⇒ 「同一觉」走**替换**，「另一觉」**各存各的**。
 *
 * ## 钉死什么（逐条对应任务规格）
 *
 * | # | 钉死的点 |
 * |---|---|
 * | B1 | 同 `(来源, 首段起点)` 写两次 ⇒ **只有 1 夜**、分段是**第二份**、旧段不残留 |
 * | B2 | 同源、区间**重叠** ⇒ 库里**只剩 1 夜**（不重复计时） |
 * | B3 | 同源、区间**相接** ⇒ **2 夜都在**（白天补觉不被误删） |
 * | B4 | 同源、区间**不相交** ⇒ 2 夜都在 |
 * | B5 | **不同源**、区间重叠 ⇒ 2 夜都在（互不删） |
 * | B6 | 直接 `insertNight` 两次同 `(来源, 首段起点)` ⇒ **抛异常**（唯一索引兜底） |
 * | B7 | `nightsOverlapping`：跨午夜的夜**仍命中** |
 * | B8 | `nightsOverlapping`：夜完全在窗口外 ⇒ **不命中** |
 * | B9 | `nightsOverlapping`：**边界相接** ⇒ **不命中**（半开区间） |
 * | B10 | `nightsOverlapping` 排序 = `(入睡 ASC, 来源 ASC, id ASC)` |
 * | B11 | 删夜 ⇒ 段被**级联删除**（无孤儿段） |
 * | B12 | `nightsAt(起始日, 来源)`：同一天同来源**两夜** ⇒ 2 条、按入睡升序 |
 *
 * ## ⚠ 为什么必须用**真库真 SQL**
 *
 * 根因**就在 SQL 与事务里**（唯一索引 / `ORDER BY` / 外键 CASCADE）
 * ⇒ 用「假 DAO」测**测不到** ⇒ 这里跑真实的 Room + 真实的 SQLite。
 */
@RunWith(RobolectricTestRunner::class)
// ⚠ 固定 SDK 34：Robolectric 4.11 不支持 SDK 35（会抛 "Unsupported SDK"）。
@Config(sdk = [34])
class SleepNightDaoReplaceTest {

    private lateinit var db: GhDatabase
    private lateinit var dao: SleepNightDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GhDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.sleepNightDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 归属日（2026-11-19 的 epochDay）。 */
    private val day: Long = LocalDate.of(2026, 11, 19).toEpochDay()

    /** 次日（范围查询的边界用）。 */
    private val nextDay: Long = LocalDate.of(2026, 11, 20).toEpochDay()

    private val src = "WEARABLE|huawei-watch|watch-1|sleep"
    private val otherSrc = "WEARABLE|jring|ring-1|sleep"

    /** 一夜（来源可换）。 */
    private fun night(
        epochDay: Long = day,
        sourceId: String = src,
        totalSleepMs: Long = 3_600_000L,
        fallAsleepAtMs: Long = 1_000L,
        wakeUpAtMs: Long = 3_601_000L,
    ) = SleepNightEntity(
        localDateEpochDay = epochDay,
        fallAsleepAtMs = fallAsleepAtMs,
        wakeUpAtMs = wakeUpAtMs,
        totalSleepMs = totalSleepMs,
        tzOffsetMinutes = 480,
        sourceId = sourceId,
        sourceName = "华为手表",
        updatedAtMs = 1L,
    )

    /** 一段（`stage` 默认 null ⇒ 表侧拿不到阶段的情形）。 */
    private fun segment(
        startMs: Long = 1_000L,
        endMs: Long = 2_000L,
        stage: String? = null,
    ) = SleepSegmentEntity(
        nightId = 0L,
        startMs = startMs,
        endMs = endMs,
        durationMs = endMs - startMs,
        stage = stage,
    )

    /** 某个绝对时刻的 epoch 毫秒（UTC ⇒ 单测不受机器时区影响）。 */
    private fun msOf(date: LocalDate, hour: Int, minute: Int): Long =
        LocalDateTime.of(date, LocalTime.of(hour, minute)).toInstant(ZoneOffset.UTC).toEpochMilli()

    // ------------------------------------------------------------------ ① B1 替换语义

    /**
     * ⚠⚠ **B1：同 `(来源, 首段起点)` 写两次 ⇒ 库里只有一夜**。
     *
     * ⚠ 去重键 = **(来源, 本夜首段起点)**（不是「(归属日, 来源)」⇒ 那会把同一天的第二觉吞掉）。
     */
    @Test
    fun `B1 同一来源同一入睡时刻写两次只有一夜`() = runBlocking {
        dao.replaceNight(night(), listOf(segment()))
        dao.replaceNight(
            night(totalSleepMs = 7_200_000L),
            listOf(segment(startMs = 5_000L, endMs = 6_000L)),
        )

        val nights = dao.nightsBetween(day, day)
        assertEquals("同一 (来源, 入睡时刻) 只应有一夜", 1, nights.size)
        // ⚠ 行被**更新**了（不是插了第二行）⇒ 总时长是第二份的值
        assertEquals(7_200_000L, nights.single().totalSleepMs)
    }

    /**
     * ⚠⚠ **B1 续：替换后分段是第二份**（旧的被删掉）。
     *
     * ⚠ 若旧段残留 ⇒ 同一夜会有两套分段 ⇒ 界面画出两段重叠的条、总时长翻倍 ⇒ **伪数据**。
     */
    @Test
    fun `B1 替换后分段是第二份且旧分段不残留`() = runBlocking {
        dao.replaceNight(night(), listOf(segment(startMs = 1_000L, endMs = 2_000L)))
        dao.replaceNight(night(), listOf(segment(startMs = 5_000L, endMs = 6_000L)))

        val nightId = requireNotNull(dao.nightByKey(src, 1_000L)).id
        val segments = dao.segmentsOf(listOf(nightId))
        assertEquals("只应剩第二份的一段", 1, segments.size)
        assertEquals(5_000L, segments.single().startMs)
        assertEquals(6_000L, segments.single().endMs)
    }

    // ------------------------------------------------------------------ ② B2~B5 重叠语义

    /**
     * ⚠⚠ **B2：同源、区间**重叠** ⇒ 库里只剩 1 夜**（不重复计时）。
     *
     * ⚠ 判据 = **半开区间**：`old.fall < new.wake && old.wake > new.fall`
     *   ⇒ `[1000,2000)` 与 `[1500,2500)` **相交** ⇒ ⇒ 旧夜被整行删掉。
     */
    @Test
    fun `B2 同源区间重叠只留一夜`() = runBlocking {
        dao.replaceNight(night(fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L), listOf(segment()))
        dao.replaceNight(night(fallAsleepAtMs = 1_500L, wakeUpAtMs = 2_500L), listOf(segment()))

        val nights = dao.nightsBetween(day, day)
        assertEquals("重叠的同源两夜只应剩一夜（不重复计时）", 1, nights.size)
        assertEquals(1_500L, nights.single().fallAsleepAtMs)
        assertEquals(2_500L, nights.single().wakeUpAtMs)
    }

    /**
     * ⚠⚠ **B3：同源、区间**相接** ⇒ 2 夜都在**（白天补觉不被误删）。
     *
     * ⚠ `old.wake == new.fall` ⇒ **不算重叠** ⇒ ⇒ 前觉 07:05 醒、补觉 13:00 睡 **都留着**。
     */
    @Test
    fun `B3 同源区间相接两夜都在`() = runBlocking {
        dao.replaceNight(night(fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L), listOf(segment()))
        dao.replaceNight(night(fallAsleepAtMs = 2_000L, wakeUpAtMs = 3_000L), listOf(segment()))

        assertEquals("相接（不重叠）的两夜都要在（补觉不被误删）", 2, dao.nightsBetween(day, day).size)
    }

    /** ⚠ **B4：同源、区间不相交 ⇒ 2 夜都在**。 */
    @Test
    fun `B4 同源区间不相交两夜都在`() = runBlocking {
        dao.replaceNight(night(fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L), listOf(segment()))
        dao.replaceNight(night(fallAsleepAtMs = 5_000L, wakeUpAtMs = 6_000L), listOf(segment()))

        assertEquals(2, dao.nightsBetween(day, day).size)
    }

    /**
     * ⚠⚠ **B5：不同源、区间重叠 ⇒ 2 夜都在**（互不删）。
     *
     * ⚠ 重叠删除**只看同源** ⇒ ⇒ 表与戒指的同一段时间**互不影响**。
     */
    @Test
    fun `B5 不同源区间重叠两夜都在`() = runBlocking {
        dao.replaceNight(
            night(sourceId = src, fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L),
            listOf(segment()),
        )
        dao.replaceNight(
            night(sourceId = otherSrc, fallAsleepAtMs = 1_500L, wakeUpAtMs = 2_500L),
            listOf(segment()),
        )

        assertEquals("不同源互不删", 2, dao.nightsBetween(day, day).size)
    }

    // ------------------------------------------------------------------ ③ B6 唯一索引兜底

    /**
     * ⚠⚠ **B6：直接 `insertNight` 两次同 `(来源, 入睡时刻)` ⇒ 抛异常**。
     *
     * ⚠ 这条唯一索引是「去重键」的**最后一道防线** ⇒ 逼调用方走「替换」语义而不是「追加」。
     */
    @Test
    fun `B6 唯一索引拦重复夜行`() = runBlocking {
        dao.insertNight(night())
        var thrown = false
        try {
            dao.insertNight(night())
        } catch (e: Exception) {
            thrown = true
        }
        assertTrue("同一 (来源, 入睡时刻) 不该能插第二行", thrown)
    }

    // ------------------------------------------------------------------ ④ B7~B10 区间读法

    /**
     * ⚠⭐ **B7：跨午夜的夜在「区间窗口」里仍命中**。
     *
     * ⚠ 这就是为什么要「区间读法」：按**归属日**查 D 那天**查不到**这觉（它归在 D-1）。
     */
    @Test
    fun `B7 区间窗口命中跨午夜的夜`() = runBlocking {
        val previousDay = day - 1
        val fall = msOf(LocalDate.of(2026, 11, 18), 23, 10)
        val wake = msOf(LocalDate.of(2026, 11, 19), 7, 5)
        val windowStart = msOf(LocalDate.of(2026, 11, 19), 0, 0)
        val windowEnd = windowStart + 86_400_000L

        dao.replaceNight(
            night(epochDay = previousDay, fallAsleepAtMs = fall, wakeUpAtMs = wake),
            listOf(segment(startMs = fall, endMs = wake)),
        )

        val hit = dao.nightsOverlapping(windowStart, windowEnd)
        assertEquals("跨午夜的夜必须命中（否则界面会说「昨晚明明睡了却查不到」）", 1, hit.size)
        assertEquals(fall, hit.single().fallAsleepAtMs)
    }

    /** ⚠ **B8：夜完全在窗口外 ⇒ 不命中**。 */
    @Test
    fun `B8 夜完全在窗口外不命中`() = runBlocking {
        val windowStart = msOf(LocalDate.of(2026, 11, 19), 0, 0)
        val windowEnd = windowStart + 86_400_000L

        dao.replaceNight(
            night(
                fallAsleepAtMs = windowEnd + 86_400_000L,
                wakeUpAtMs = windowEnd + 90_000_000L,
            ),
            listOf(segment()),
        )

        assertTrue(dao.nightsOverlapping(windowStart, windowEnd).isEmpty())
    }

    /**
     * ⚠⚠ **B9：边界相接 ⇒ 不命中**（**半开区间**）。
     *
     * ⚠ 两种边界都要钉死：
     * - 夜的**结束**恰好 == 窗口的**开始** ⇒ 不命中；
     * - 夜的**开始**恰好 == 窗口的**结束** ⇒ 不命中。
     *
     * ⚠⚠ **为什么用「边界相接」而不是「窗口与夜完全相同」**：
     *   按**指定的 SQL**（`fall < windowEnd AND wake > windowStart`），
     *   两个**完全相同**的区间是**相交**的（交集非空）⇒ 命中；
     *   而「半开区间」真正排除的是**边界相接**（交集为空）⇒ ⇒ 那才是「不命中」的那一档。
     */
    @Test
    fun `B9 边界相接不命中`() = runBlocking {
        val windowStart = msOf(LocalDate.of(2026, 11, 19), 0, 0)
        val windowEnd = windowStart + 86_400_000L

        // 夜的结束 == 窗口的开始
        dao.replaceNight(
            night(fallAsleepAtMs = windowStart - 3_600_000L, wakeUpAtMs = windowStart),
            listOf(segment()),
        )
        // 夜的开始 == 窗口的结束
        dao.replaceNight(
            night(fallAsleepAtMs = windowEnd, wakeUpAtMs = windowEnd + 3_600_000L),
            listOf(segment()),
        )

        assertTrue("边界相接的两夜都不该命中（半开区间）", dao.nightsOverlapping(windowStart, windowEnd).isEmpty())
    }

    /**
     * ⚠⚠ **B10：`nightsOverlapping` 的排序键钉死** = `(入睡时刻 ASC, 来源 ASC, id ASC)`。
     *
     * ⚠ 少了第二键 ⇒ 同一时刻的多来源顺序不作保证 ⇒ 界面会「跳动」。
     * ⚠ 第三键 `id ASC` 是**兜底**（⚠ `(来源, 入睡时刻)` 上有唯一索引 ⇒ 同来源同入睡时刻
     *   **不可能**有两行 ⇒ 第三键在数据上恒不生效 ⇒ 但**必须写上** ⇒ 否则将来索引一改就漂)。
     */
    @Test
    fun `B10 区间查询排序确定`() = runBlocking {
        // ⚠ 窗口用**小数值**（⚠ 夜的时间戳也是小数值 ⇒ 两者同一量纲 ⇒ 才会相交）
        val windowStart = 0L
        val windowEnd = 100_000L

        // ⚠ 故意乱序写入 ⇒ 排序必须由 SQL 保证
        // ⚠ 四夜的区间**互不重叠**（同源的会互删 ⇒ 那样就测不到排序了）
        dao.replaceNight(
            night(sourceId = src, fallAsleepAtMs = 5_000L, wakeUpAtMs = 6_000L),
            listOf(segment(startMs = 5_000L, endMs = 6_000L)),
        )
        dao.replaceNight(
            night(sourceId = otherSrc, fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L),
            listOf(segment(startMs = 1_000L, endMs = 2_000L)),
        )
        dao.replaceNight(
            night(sourceId = src, fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L),
            listOf(segment(startMs = 1_000L, endMs = 2_000L)),
        )
        dao.replaceNight(
            night(sourceId = otherSrc, fallAsleepAtMs = 3_000L, wakeUpAtMs = 4_000L),
            listOf(segment(startMs = 3_000L, endMs = 4_000L)),
        )

        val ordered = dao.nightsOverlapping(windowStart, windowEnd)
        assertEquals(4, ordered.size)
        // ⚠ `(入睡时刻 ASC, 来源 ASC)`：⚠ "huawei…" < "jring…" ⇒ src 在 otherSrc 之前
        assertEquals(
            listOf(
                1_000L to src,
                1_000L to otherSrc,
                3_000L to otherSrc,
                5_000L to src,
            ),
            ordered.map { it.fallAsleepAtMs to it.sourceId },
        )
    }

    // ------------------------------------------------------------------ ⑤ B11 级联

    /**
     * ⚠⚠ **B11：删夜 ⇒ 段被级联删除**（无孤儿段）。
     *
     * ⚠ 外键 CASCADE（`onDelete = CASCADE`）⇒ 段不会变成「指向不存在的一夜的孤儿」。
     */
    @Test
    fun `B11 删夜时段被级联删除`() = runBlocking {
        val nightId = dao.replaceNight(night(), listOf(segment(), segment(startMs = 3_000L)))
        assertEquals(2, dao.segmentsOf(listOf(nightId)).size)

        dao.deleteNight(nightId)

        assertTrue("不该有孤儿段", dao.segmentsOf(listOf(nightId)).isEmpty())
    }

    // ------------------------------------------------------------------ ⑥ B12 起始日 + 来源

    /**
     * ⚠⭐ **B12：`nightsAt(起始日, 来源)`：同一天同来源可以有两夜**（夜里一觉 + 白天补一觉）。
     *
     * ⚠⚠ 这正是**旧去重键**（(归属日, 来源)）会吞掉的那一觉 ⇒ ⇒ 新键下**两夜都在**。
     */
    @Test
    fun `B12 同一天同来源两夜都能取回`() = runBlocking {
        dao.replaceNight(night(fallAsleepAtMs = 13_000L, wakeUpAtMs = 14_500L), listOf(segment()))
        dao.replaceNight(night(fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_500L), listOf(segment()))

        val found = dao.nightsAt(day, src)
        assertEquals("同一天同来源的两夜都要在（补觉不被吞）", 2, found.size)
        assertEquals(listOf(1_000L, 13_000L), found.map { it.fallAsleepAtMs })
    }

    // ------------------------------------------------------------------ ⑦ 既有口径（回归）

    /** ⚠ **按归属日范围取回**（**闭区间**：含两端）。 */
    @Test
    fun `按日期范围取回且含端点`() = runBlocking {
        // ⚠⚠ 三夜必须**入睡时刻各不相同**且**区间互不重叠**
        //   （⚠ 新去重键 = `(来源, 入睡时刻)` ⇒ 同来源同入睡时刻 = **同一觉** ⇒ 会被「替换」掉；
        //    ⚠ 同源区间重叠 ⇒ 也会被「整行删掉」）
        dao.replaceNight(night(epochDay = day - 1, fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L), listOf(segment()))
        dao.replaceNight(night(epochDay = day, fallAsleepAtMs = 3_000L, wakeUpAtMs = 4_000L), listOf(segment()))
        dao.replaceNight(night(epochDay = nextDay, fallAsleepAtMs = 5_000L, wakeUpAtMs = 6_000L), listOf(segment()))

        val inRange = dao.nightsBetween(day, nextDay)
        assertEquals("范围两端都要含", 2, inRange.size)
        assertEquals(listOf(day, nextDay), inRange.map { it.localDateEpochDay })
    }

    /** ⚠ **夜的排序确定** = `(归属日 ASC, 来源 ASC, id ASC)`。 */
    @Test
    fun `夜的排序确定 归属日升序来源升序`() = runBlocking {
        // ⚠ 同来源的夜必须**入睡时刻各不相同**且**区间互不重叠**（⚠ 否则会被替换 / 被删）
        dao.replaceNight(
            night(epochDay = nextDay, sourceId = src, fallAsleepAtMs = 1_000L, wakeUpAtMs = 2_000L),
            listOf(segment()),
        )
        dao.replaceNight(
            night(epochDay = day, sourceId = otherSrc, fallAsleepAtMs = 3_000L, wakeUpAtMs = 4_000L),
            listOf(segment()),
        )
        dao.replaceNight(
            night(epochDay = day, sourceId = src, fallAsleepAtMs = 5_000L, wakeUpAtMs = 6_000L),
            listOf(segment()),
        )

        val nights = dao.nightsBetween(day - 1, nextDay + 1)
        assertEquals(
            listOf(day to src, day to otherSrc, nextDay to src),
            nights.map { it.localDateEpochDay to it.sourceId },
        )
    }

    /** ⚠ **段的排序确定**：`startMs ASC`（同一开始时刻再按 id）。 */
    @Test
    fun `分段按开始时刻升序`() = runBlocking {
        val nightId = dao.replaceNight(
            night(),
            listOf(
                segment(startMs = 5_000L, endMs = 6_000L),
                segment(startMs = 1_000L, endMs = 2_000L),
                segment(startMs = 3_000L, endMs = 4_000L),
            ),
        )
        val segments = dao.segmentsOf(listOf(nightId))
        assertEquals(listOf(1_000L, 3_000L, 5_000L), segments.map { it.startMs })
    }

    /** ⚠ **查不到时是空列表**（不是 null、也不报错）。 */
    @Test
    fun `查不到时返回空列表`() = runBlocking {
        assertTrue(dao.nightsBetween(day, nextDay).isEmpty())
        assertTrue(dao.nightsAt(day, src).isEmpty())
    }

    /** ⚠ **`stage` 可空**：NULL 原样存 / 读回（表侧拿不到阶段 ⇒ 不许编）。 */
    @Test
    fun `阶段可空且原样往返`() = runBlocking {
        val nightId = dao.replaceNight(
            night(),
            listOf(segment(stage = null), segment(startMs = 3_000L, endMs = 4_000L, stage = "DEEP")),
        )
        val segments = dao.segmentsOf(listOf(nightId))
        assertNull("NULL 阶段必须原样往返", segments.first { it.startMs == 1_000L }.stage)
        assertEquals("DEEP", segments.first { it.startMs == 3_000L }.stage)
    }

    /** ⚠ **一夜查回来时，时区偏移原样带出**（界面还原「那一晚的本地时刻」要用）。 */
    @Test
    fun `时区偏移原样带出`() = runBlocking {
        dao.replaceNight(night(), listOf(segment()))
        val stored = dao.nightByKey(src, 1_000L)
        assertNotNull(stored)
        assertEquals(480, requireNotNull(stored).tzOffsetMinutes)
    }
}
