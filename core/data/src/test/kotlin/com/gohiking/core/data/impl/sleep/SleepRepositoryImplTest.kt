package com.gohiking.core.data.impl.sleep

import com.gohiking.core.data.repository.SleepNightRecord
import com.gohiking.core.database.dao.SleepNightDao
import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠仓储**的单测（PRD `F-WEAR-44` ㉔）。
 *
 * ## ⭐⭐ 去重键 = **(来源, 本夜首段起点)**
 *
 * ⚠⚠ 旧的「(归属日, 来源)」会把**同一天的第二觉（补觉）**整段吞掉（**数据丢失**）
 *   ⇒ ⇒ 新键下「同一天、同来源」可以有多夜 ⇒ ⇒ 仓储的替换语义也随之改成
 *   「**同源 + 区间精确重叠** ⇒ 旧夜整行删掉」（⚠ 相接不删 ⇒ 补觉安全）。
 *
 * ## 钉死什么（逐条对应任务规格）
 *
 * | # | 钉死的点 |
 * |---|---|
 * | C1 | `persist(空夜)` ⇒ 库里**没有**这一行 |
 * | C2 | `persist(同源、区间重叠的两夜)` ⇒ 库里**只剩 1 夜**、无重复时长 |
 * | C3 | `persist(不同源、同一天)` ⇒ 2 夜都在 |
 * | C4 | `nightsOverlapping` ⇒ 记录**各自带** `tzOffsetMinutes` 与 `updatedAtMs` |
 * | C5 | 阶段 `null` / `DEEP` 往返 ⇒ 原样 |
 * | C6 | `persist` 后 `nightsBetween(起始日, 起始日)` ⇒ 能按**起始日**取回 |
 *
 * ## ⚠ 假 DAO 继承 [SleepNightDao]（而不是另写一个接口）
 *
 * ⇒ 「替换」那套逻辑（**DAO 的 `@Transaction` 方法**）**是生产代码本身** ⇒ 这里测的就是真逻辑。
 */
class SleepRepositoryImplTest {

    private val date: LocalDate = LocalDate.of(2026, 11, 19)
    private val nextDate: LocalDate = LocalDate.of(2026, 11, 20)

    private val src = "WEARABLE|huawei-watch|watch-1|sleep"
    private val otherSrc = "WEARABLE|jring|ring-1|sleep"

    private val dao = FakeSleepNightDao()
    private val repository = SleepRepositoryImpl(dao)

    /** 一夜（阶段默认 null ⇒ 表侧拿不到阶段的情形）。 */
    private fun night(
        localDate: LocalDate = date,
        sourceId: String = src,
        segments: List<SleepSegment> = emptyList(),
    ): SleepNight = SleepNight.of(
        localDate = localDate,
        segments = segments,
        sourceId = sourceId,
        sourceName = "华为手表",
    )

    /** 一段。 */
    private fun segment(startMs: Long, endMs: Long, stage: SleepStage? = null) =
        SleepSegment(startMs = startMs, endMs = endMs, stage = stage)

    // ------------------------------------------------------------------ ① C1 空夜不落库

    /**
     * ⚠⚠ **C1：`persist(空夜)` ⇒ 库里没有这一行**。
     *
     * ⚠ 「一夜」必须有段 ⇒ ⇒ 没有合法段就没有「一夜」⇒ ⇒ 落下来的只会是**死行**
     *   （区间读法永远读不到它）⇒ ⇒ 仓储**直接不落**。
     */
    @Test
    fun `C1 persist空夜库里没有这一行`() = runBlocking {
        repository.persist(night(segments = emptyList()), tzOffsetMinutes = 480)

        assertTrue("空夜不该落库", repository.nightsBetween(date, date).isEmpty())
        assertTrue("空夜不该落库（区间口径同样读不到）", repository.nightsOverlapping(0L, 86_400_000L).isEmpty())
    }

    // ------------------------------------------------------------------ ② C2 同源重叠

    /**
     * ⚠⚠ **C2：`persist(同源、区间重叠的两夜)` ⇒ 库里只剩 1 夜**（无重复时长）。
     *
     * ⚠ 半开区间判据：`[1000,2000)` 与 `[1500,2500)` **相交** ⇒ ⇒ 旧夜被整行删掉。
     */
    @Test
    fun `C2 persist同源区间重叠的两夜只剩一夜`() = runBlocking {
        repository.persist(
            night(segments = listOf(segment(1_000L, 2_000L))),
            tzOffsetMinutes = 480,
        )
        repository.persist(
            night(segments = listOf(segment(1_500L, 2_500L))),
            tzOffsetMinutes = 480,
        )

        val records = repository.nightsBetween(date, date)
        assertEquals("重叠的同源两夜只应剩一夜（不重复计时）", 1, records.size)
        // ⚠ 时长是**剩下的那一夜**的（不是两份加起来 ⇒ 那会重复计时）
        assertEquals(1_000L, records.single().night.totalSleepMs)
    }

    /**
     * ⚠⚠ **同源、区间相接 ⇒ 两夜都在**（补觉不被误删）。
     */
    @Test
    fun `persist同源区间相接的两夜都在`() = runBlocking {
        repository.persist(
            night(segments = listOf(segment(1_000L, 2_000L))),
            tzOffsetMinutes = 480,
        )
        repository.persist(
            night(segments = listOf(segment(2_000L, 3_000L))),
            tzOffsetMinutes = 480,
        )

        assertEquals("相接（不重叠）的两夜都要在（补觉不被误删）", 2, repository.nightsBetween(date, date).size)
    }

    /**
     * ⚠⚠ **同源、入睡时刻相同 ⇒ 走「替换」**（库里只有一夜、分段是第二份）。
     */
    @Test
    fun `persist同源同一入睡时刻只有一夜且分段是第二份`() = runBlocking {
        repository.persist(
            night(segments = listOf(segment(1_000L, 2_000L))),
            tzOffsetMinutes = 480,
        )
        repository.persist(
            night(segments = listOf(segment(1_000L, 5_000L))),
            tzOffsetMinutes = 480,
        )

        val record = repository.nightsBetween(date, date).single()
        assertEquals("同一 (来源, 入睡时刻) 只应有一夜", 1, repository.nightsBetween(date, date).size)
        assertEquals("只应剩第二份的一段", 1, record.night.segments.size)
        assertEquals(5_000L, record.night.segments.single().endMs)
    }

    // ------------------------------------------------------------------ ③ C3 多源并存

    /**
     * ⚠⚠ **C3：`persist(不同源、同一天)` ⇒ 2 夜都在**（多源并存，互不覆盖）。
     */
    @Test
    fun `C3 persist不同源同一天两夜都在`() = runBlocking {
        repository.persist(night(sourceId = src, segments = listOf(segment(1_000L, 2_000L))), 480)
        repository.persist(night(sourceId = otherSrc, segments = listOf(segment(9_000L, 10_000L))), 480)

        val nights = repository.nightsBetween(date, date)
        assertEquals(2, nights.size)
        assertEquals(listOf(src, otherSrc), nights.map { it.night.sourceId })
    }

    // ------------------------------------------------------------------ ④ C4 区间读法

    /**
     * ⚠⭐ **C4：`nightsOverlapping` 返回的记录各自带 `tzOffsetMinutes` 与 `updatedAtMs`**。
     *
     * ⚠ 时区偏移 = 界面还原「那一晚的本地时刻」要用（⚠ `SleepNight` 里没有 ⇒ 靠包装类）。
     * ⚠ 落库时刻 = 同一天多条夜时挑「最新落库那条」要用。
     */
    @Test
    fun `C4 区间查询的记录带时区偏移与落库时刻`() = runBlocking {
        repository.persist(
            night(sourceId = src, segments = listOf(segment(1_000L, 2_000L))),
            tzOffsetMinutes = 480,
        )
        repository.persist(
            night(sourceId = otherSrc, segments = listOf(segment(9_000L, 10_000L))),
            tzOffsetMinutes = -300,
        )

        val records = repository.nightsOverlapping(0L, 86_400_000L)
        assertEquals(2, records.size)
        assertEquals(listOf(480, -300), records.map { it.tzOffsetMinutes })
        assertTrue("落库时刻必须原样带出", records.all { it.updatedAtMs > 0L })
    }

    /**
     * ⚠⭐ **跨午夜的夜在「区间窗口」里仍命中**（界面口径）。
     */
    @Test
    fun `区间窗口命中跨午夜的夜`() = runBlocking {
        repository.persist(
            night(segments = listOf(segment(23_000L, 25_000L))),
            tzOffsetMinutes = 480,
        )

        val hit = repository.nightsOverlapping(24_000L, 48_000L)
        assertEquals("跨午夜的夜必须命中", 1, hit.size)
    }

    // ------------------------------------------------------------------ ⑤ C5 阶段往返

    /**
     * ⚠ **C5：阶段 `null` / `DEEP` 往返 ⇒ 原样**。
     *
     * ⚠ 表侧（华为表）拿不到阶段 ⇒ NULL 必须**原样**往返（⚠ 编一个「浅睡」出来就是在骗用户）。
     */
    @Test
    fun `C5 阶段原样往返`() = runBlocking {
        repository.persist(
            night(segments = listOf(segment(1_000L, 2_000L, null), segment(3_000L, 4_000L, SleepStage.DEEP))),
            tzOffsetMinutes = 480,
        )

        val segments = repository.nightsBetween(date, date).single().night.segments
        assertEquals(2, segments.size)
        assertNull("NULL 阶段必须原样往返", segments.first { it.startMs == 1_000L }.stage)
        assertEquals(SleepStage.DEEP, segments.first { it.startMs == 3_000L }.stage)
    }

    // ------------------------------------------------------------------ ⑥ C6 起始日口径

    /**
     * ⚠ **C6：`persist` 后 `nightsBetween(起始日, 起始日)` ⇒ 能按起始日取回**。
     */
    @Test
    fun `C6 persist后能按起始日取回`() = runBlocking {
        repository.persist(
            night(localDate = date, segments = listOf(segment(1_000L, 2_000L))),
            tzOffsetMinutes = 480,
        )

        val record = repository.nightsBetween(date, date).single()
        assertEquals(date, record.night.localDate)
        assertEquals(1, record.night.segments.size)
    }

    // ------------------------------------------------------------------ ⑦ 既有口径（回归）

    /**
     * ⚠ **按日期范围取回**（**闭区间**：含两端）。
     */
    @Test
    fun `按日期范围取回且含端点`() = runBlocking {
        // ⚠⚠ 三夜必须**入睡时刻各不相同**且**区间互不重叠**
        //   （⚠ 去重键 = `(来源, 入睡时刻)` ⇒ 同来源同入睡时刻 = **同一觉** ⇒ 会被「替换」；
        //    ⚠ 同源区间重叠 ⇒ 也会被「整行删掉」）
        repository.persist(
            night(localDate = date.minusDays(1), segments = listOf(segment(1_000L, 2_000L))),
            480,
        )
        repository.persist(
            night(localDate = date, segments = listOf(segment(3_000L, 4_000L))),
            480,
        )
        repository.persist(
            night(localDate = nextDate, segments = listOf(segment(5_000L, 6_000L))),
            480,
        )

        val nights = repository.nightsBetween(date, nextDate)
        assertEquals("范围两端都要含", 2, nights.size)
        assertEquals(listOf(date, nextDate), nights.map { it.night.localDate })
    }

    /**
     * ⚠⚠ **排序确定**：`(归属日 ASC, 来源 ASC, id ASC)`。
     */
    @Test
    fun `排序确定归属日升序来源升序`() = runBlocking {
        // ⚠ 同来源的夜必须**入睡时刻各不相同**且**区间互不重叠**（⚠ 否则会被替换 / 被删）
        repository.persist(
            night(localDate = nextDate, sourceId = src, segments = listOf(segment(1_000L, 2_000L))),
            480,
        )
        repository.persist(
            night(localDate = date, sourceId = otherSrc, segments = listOf(segment(3_000L, 4_000L))),
            480,
        )
        repository.persist(
            night(localDate = date, sourceId = src, segments = listOf(segment(5_000L, 6_000L))),
            480,
        )

        val nights = repository.nightsBetween(date.minusDays(1), nextDate.plusDays(1))
        assertEquals(
            listOf(date to src, date to otherSrc, nextDate to src),
            nights.map { it.night.localDate to it.night.sourceId },
        )
    }

    /**
     * ⚠ **`nightsAt`** 精确取「(起始日, 来源)」的那些夜；没有 ⇒ 空列表。
     *
     * ⚠⚠ 新去重键下**同一天同来源可以有多夜**（补觉）⇒ ⇒ **返回 List**（单条语义失效）。
     */
    @Test
    fun `nightsAt取回且没有时为空列表`() = runBlocking {
        repository.persist(night(segments = listOf(segment(1_000L, 2_000L))), 480)
        repository.persist(night(segments = listOf(segment(13_000L, 14_000L))), 480)

        val found = repository.nightsAt(date, src)
        assertEquals("同一天同来源的两夜都要在（补觉不被吞）", 2, found.size)
        assertEquals(listOf(1_000L, 13_000L), found.map { it.night.fallAsleepAtMs })

        assertTrue(repository.nightsAt(date, otherSrc).isEmpty())
        assertTrue(repository.nightsAt(nextDate, src).isEmpty())
    }

    /**
     * ⚠ **`observeNightsBetween`** 发出记录（且带时区偏移）。
     */
    @Test
    fun `observeNightsBetween发出记录`() = runBlocking {
        repository.persist(night(segments = listOf(segment(1_000L, 2_000L))), tzOffsetMinutes = 480)

        val emitted = repository.observeNightsBetween(date, date).first()
        assertEquals(1, emitted.size)
        assertEquals(480, emitted.single().tzOffsetMinutes)
        assertEquals(1, emitted.single().night.segments.size)
    }

    /**
     * ⚠⭐ **`observeNightsOverlapping`** 发出记录（区间口径）。
     */
    @Test
    fun `observeNightsOverlapping发出记录`() = runBlocking {
        repository.persist(night(segments = listOf(segment(1_000L, 2_000L))), tzOffsetMinutes = 480)

        val emitted = repository.observeNightsOverlapping(0L, 86_400_000L).first()
        assertEquals(1, emitted.size)
        assertEquals(480, emitted.single().tzOffsetMinutes)
    }

    /**
     * ⚠⭐ **时区偏移随记录带出**（`SleepNight` 里没有 ⇒ 必须靠包装类）。
     *
     * ⚠ 界面要用「**那一晚的**偏移」渲染「入睡 23:44」⇒ 事后改时区也不能篡改历史。
     */
    @Test
    fun `时区偏移随记录带出`() = runBlocking {
        repository.persist(night(segments = listOf(segment(1_000L, 2_000L))), tzOffsetMinutes = -300)

        val record: SleepNightRecord = repository.nightsBetween(date, date).single()
        assertEquals(-300, record.tzOffsetMinutes)
        // ⚠ 领域类型本身**没有**偏移字段 ⇒ 这就是包装类的意义
        assertTrue(record.night.localDate == date)
    }

    /** ⚠ 库里没有时是空列表（不是 null）。 */
    @Test
    fun `库里没有时返回空列表`() = runBlocking {
        assertTrue(repository.nightsBetween(date, date).isEmpty())
    }

    /** ⚠ **查得到时非 null**（包装类非空返回 ⇒ 调用方不必判 null）。 */
    @Test
    fun `查得到时记录非空`() = runBlocking {
        repository.persist(night(segments = listOf(segment(1_000L, 2_000L))), 480)
        assertNotNull(repository.nightsBetween(date, date).single())
    }
}

/**
 * **假 DAO**（内存实现）。
 *
 * ⚠ **继承** [SleepNightDao] ⇒ 「替换」那套逻辑（`replaceNight`）用的是**生产代码本身**
 *   ⇒ 这里测到的就是真语义。
 */
private class FakeSleepNightDao : SleepNightDao() {

    private val nights = mutableListOf<SleepNightEntity>()
    private val segments = mutableListOf<SleepSegmentEntity>()
    private var nextId = 1L

    /** 观察流（模拟 Room 的 `Flow`）。 */
    private val flow = MutableStateFlow<List<SleepNightEntity>>(emptyList())

    override suspend fun insertNight(entity: SleepNightEntity): Long {
        // ⚠⚠ 模拟**唯一索引**（`(sourceId, fallAsleepAtMs)`）⇒ 逼调用方走「替换」语义
        check(nights.none { it.sourceId == entity.sourceId && it.fallAsleepAtMs == entity.fallAsleepAtMs }) {
            "唯一索引冲突：同一 (来源, 入睡时刻) 不该能插第二行"
        }
        val id = nextId++
        nights += entity.copy(id = id)
        emit()
        return id
    }

    override suspend fun updateNight(entity: SleepNightEntity) {
        val index = nights.indexOfFirst { it.id == entity.id }
        if (index >= 0) {
            nights[index] = entity
            emit()
        }
    }

    override suspend fun deleteNight(nightId: Long) {
        nights.removeAll { it.id == nightId }
        // ⚠ 外键 CASCADE（真库由 SQLite 做 ⇒ 这里手动模拟）
        segments.removeAll { it.nightId == nightId }
        emit()
    }

    override suspend fun deleteSegmentsOf(nightId: Long) {
        segments.removeAll { it.nightId == nightId }
    }

    override suspend fun insertSegments(list: List<SleepSegmentEntity>) {
        list.forEach { segments += it.copy(id = nextId++) }
    }

    override suspend fun nightByKey(sourceId: String, fallAsleepAtMs: Long): SleepNightEntity? =
        nights.firstOrNull { it.sourceId == sourceId && it.fallAsleepAtMs == fallAsleepAtMs }

    override suspend fun nightsOverlappingSameSource(
        sourceId: String,
        newFallAsleepAtMs: Long,
        newWakeUpAtMs: Long,
    ): List<SleepNightEntity> = nights
        .filter {
            it.sourceId == sourceId &&
                it.fallAsleepAtMs < newWakeUpAtMs &&
                it.wakeUpAtMs > newFallAsleepAtMs
        }
        .sortedWith(compareBy({ it.fallAsleepAtMs }, { it.id }))

    override suspend fun nightsOverlapping(
        windowStartMs: Long,
        windowEndMs: Long,
    ): List<SleepNightEntity> = nights
        .filter { it.fallAsleepAtMs < windowEndMs && it.wakeUpAtMs > windowStartMs }
        .sortedWith(OVERLAP_ORDER)

    override fun observeNightsOverlapping(
        windowStartMs: Long,
        windowEndMs: Long,
    ): Flow<List<SleepNightEntity>> = flow.map { list ->
        list.filter { it.fallAsleepAtMs < windowEndMs && it.wakeUpAtMs > windowStartMs }
            .sortedWith(OVERLAP_ORDER)
    }

    override suspend fun nightsAt(
        localDateEpochDay: Long,
        sourceId: String,
    ): List<SleepNightEntity> = nights
        .filter { it.localDateEpochDay == localDateEpochDay && it.sourceId == sourceId }
        .sortedWith(compareBy({ it.fallAsleepAtMs }, { it.id }))

    override suspend fun nightsBetween(startEpochDay: Long, endEpochDay: Long): List<SleepNightEntity> =
        nights.filter { it.localDateEpochDay in startEpochDay..endEpochDay }.sortedWith(NIGHT_ORDER)

    override suspend fun segmentsOf(nightIds: List<Long>): List<SleepSegmentEntity> =
        segments.filter { it.nightId in nightIds }.sortedWith(SEGMENT_ORDER)

    override fun observeNightsBetween(
        startEpochDay: Long,
        endEpochDay: Long,
    ): Flow<List<SleepNightEntity>> = flow.map { list ->
        list.filter { it.localDateEpochDay in startEpochDay..endEpochDay }.sortedWith(NIGHT_ORDER)
    }

    private fun emit() {
        flow.value = nights.toList()
    }

    private companion object {
        /** 与 DAO 的 SQL 排序口径一致：`(归属日 ASC, 来源 ASC, id ASC)`。 */
        val NIGHT_ORDER = compareBy<SleepNightEntity>({ it.localDateEpochDay }, { it.sourceId }, { it.id })

        /** 与 DAO 的 SQL 排序口径一致：`(入睡时刻 ASC, 来源 ASC, id ASC)`。 */
        val OVERLAP_ORDER = compareBy<SleepNightEntity>({ it.fallAsleepAtMs }, { it.sourceId }, { it.id })

        /** 与 DAO 的 SQL 排序口径一致：`startMs ASC, id ASC`。 */
        val SEGMENT_ORDER = compareBy<SleepSegmentEntity>({ it.startMs }, { it.id })
    }
}
