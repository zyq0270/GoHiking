package com.gohiking.core.data.impl.sleep

import com.gohiking.core.database.dao.SleepNightDao
import com.gohiking.core.database.entity.SleepNightEntity
import com.gohiking.core.database.entity.SleepSegmentEntity
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepCoordinator
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.driver.huawei.sleepflow.HuaweiSleepRequest
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ⭐⭐ **睡眠落库接线**的单元测试（`core:data` 侧；PRD `F-WEAR-44` ㉔）。
 *
 * ## ⭐ 这条链要钉死什么
 *
 * ```
 * 协调器（core:wearable）⇒ 几夜 ⇒ [SleepNightSink] ⇒ ★ 本层 ★ ⇒ [SleepRepository] ⇒ 库
 * ```
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **协调器产出的夜真的落进库**（分段 / 来源 / 归属日都在） | 通道没接上 ⇒ 健康页永远是「无数据」 |
 * | 2 | ⚠⚠ **同一天同一来源写两次 ⇒ 库里只有一夜** | 追加 ⇒ 同一夜两套分段 ⇒ 总时长翻倍（**伪数据**） |
 * | 3 | ⚠ **多归属日 ⇒ 按夜分别落库**（两夜都在） | 只落第一夜 ⇒ 睡眠历史少一大截 |
 * | 4 | **时区偏移随夜存下来** | 不存 ⇒ 事后改时区 ⇒ 历史时刻全错 |
 * | 5 | **阶段恒为 null**（未标定 ⇒ 不许有阶段） | 塞默认阈值 ⇒ **编数据**（PRD 红线） |
 *
 * ## ⚠ 假 DAO **继承** [SleepNightDao]（而不是另写一个接口）
 *
 * ⇒ 「替换」那套逻辑（[SleepNightDao.replaceNight]）**是生产代码本身**
 * ⇒ ⇒ 这里测到的就是**真语义**（不是自己仿的一个「像替换」的实现）。
 */
class SleepRepositorySinkTest {

    // ------------------------------------------------------------------ 夹具

    /** 设备稳定 id。 */
    private val deviceId: String = "watch-device-1"

    /** 东八区（分钟）。 */
    private val tzPlus8: Int = 480

    /** 2026-11-19T00:00:00Z。 */
    private val utcMidnight1119: Long = 1795046400L

    /** 2026-11-19T15:10:00Z（= 本地 UTC+8 的 2026-11-19 23:10）。 */
    private val utc2310Local: Long = utcMidnight1119 + 15 * 3600 + 10 * 60

    private val dao = SinkFakeSleepNightDao()
    private val repository = SleepRepositoryImpl(dao)
    private val sink = SleepRepositorySink(repository)

    /** 4 字节小端。 */
    private fun u32le(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    /** 2 字节小端。 */
    private fun u16le(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
    )

    /** 一条 `sleep_state.bin` 记录（**16 字节定长**）。 */
    private fun stateRecord(start: Long, end: Long): ByteArray =
        u32le(start) + u32le(end) + u16le(0) + byteArrayOf(0, 0, 0, 0, 0, 0)

    /** **协调一次**（⇒ 与真机走**同一条路**）。 */
    private fun nightsOf(vararg segments: Pair<Long, Long>) =
        HuaweiSleepCoordinator.coordinate(
            HuaweiSleepRequest(
                stateBytes = segments.fold(ByteArray(0)) { acc, (s, e) -> acc + stateRecord(s, e) },
                dataBytes = null,
                tzOffsetMinutes = tzPlus8,
                deviceId = deviceId,
                sourceName = "HUAWEI WATCH GT 3 Pro",
            ),
        ).nights

    // ------------------------------------------------------------------ ① 通道真的通

    /**
     * ⚠⭐ **协调器产出的夜真的落进库**（分段 / 来源 / 归属日都在）。
     */
    @Test
    fun `协调器产出的夜落进库里`() = runBlocking {
        val nights = nightsOf(utc2310Local to (utc2310Local + 1800))
        assertEquals(1, nights.size)

        sink.onNights(nights, tzPlus8)

        val date = LocalDate.of(2026, 11, 19)
        val records = repository.nightsBetween(date, date)
        assertEquals(1, records.size)
        val night = records.single().night
        assertEquals(date, night.localDate)
        assertEquals("WEARABLE|huawei-watch|$deviceId|sleep", night.sourceId)
        assertEquals("HUAWEI WATCH GT 3 Pro", night.sourceName)
        assertEquals(1, night.segments.size)
        assertEquals(utc2310Local * 1000L, night.fallAsleepAtMs)
        assertEquals(1800L * 1000L, night.totalSleepMs)
    }

    // ------------------------------------------------------------------ ② 替换语义

    /**
     * ⚠⚠ **同一天同一来源写两次 ⇒ 库里只有一夜**（去重键 = `(归属日, 来源)`）。
     *
     * ⚠ 这是「通道重复投递」的兜底：驱动每连一次就会交一批 ⇒ ⇒ 必须幂等。
     */
    @Test
    fun `同一天同一来源写两次库里只有一夜`() = runBlocking {
        val first = nightsOf(utc2310Local to (utc2310Local + 1800))
        val second = nightsOf(utc2310Local to (utc2310Local + 3600))

        sink.onNights(first, tzPlus8)
        sink.onNights(second, tzPlus8)

        val date = LocalDate.of(2026, 11, 19)
        val records = repository.nightsBetween(date, date)
        assertEquals("同一 (日期, 来源) 只应有一夜", 1, records.size)
        // ⚠ 分段是**第二份**（旧的先删掉 ⇒ 不残留 ⇒ 不会画成两段重叠的条）
        assertEquals(3600L * 1000L, records.single().night.totalSleepMs)
        assertEquals(1, records.single().night.segments.size)
    }

    // ------------------------------------------------------------------ ③ 多归属日

    /**
     * ⚠ **多归属日 ⇒ 按夜分别落库**（两夜都在，各归各的日期）。
     */
    @Test
    fun `多归属日按夜分别落库`() = runBlocking {
        val nights = nightsOf(
            utc2310Local to (utc2310Local + 1800),
            (utc2310Local + 24 * 3600) to (utc2310Local + 24 * 3600 + 1800),
        )
        assertEquals(2, nights.size)

        sink.onNights(nights, tzPlus8)

        val records = repository.nightsBetween(
            LocalDate.of(2026, 11, 19),
            LocalDate.of(2026, 11, 20),
        )
        assertEquals(2, records.size)
        assertEquals(
            listOf(LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 20)),
            records.map { it.night.localDate },
        )
    }

    // ------------------------------------------------------------------ ④ 时区与阶段

    /**
     * ⚠ **时区偏移随夜存下来**（界面要还原「那一晚的本地时刻」）。
     */
    @Test
    fun `落库带上时区偏移`() = runBlocking {
        sink.onNights(nightsOf(utc2310Local to (utc2310Local + 1800)), -300)

        val record = repository.nightsBetween(LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 20)).single()
        assertEquals(-300, record.tzOffsetMinutes)
    }

    /**
     * ⚠⚠ **未标定 ⇒ 阶段 = 「睡眠中（深浅未分）」**（审查修复：**D-148**）。
     *
     * ⚠ **旧口径**：未标定 ⇒ 阶段恒 `null` ⇒ 落库后仍是 `null`
     *   ⇒ ⇒ 界面走「无阶段」降级形态 ⇒ **其实我们并非什么都不知道**
     *   （厂商给的睡眠区间是【实证】的 ⇒ **区间内必然在睡** ⇒ 只差**深浅**）。
     * ⇒ ⇒ 现在落库的是 [SleepStage.ASLEEP] ⇒ **落库后原样读回**（⚠ 不改写、不丢）。
     */
    @Test
    fun `未标定时阶段是睡眠中落库后仍是睡眠中`() = runBlocking {
        sink.onNights(nightsOf(utc2310Local to (utc2310Local + 1800)), tzPlus8)

        val night = repository.nightsBetween(
            LocalDate.of(2026, 11, 19),
            LocalDate.of(2026, 11, 19),
        ).single().night
        assertTrue(night.segments.all { it.stage == SleepStage.ASLEEP })
        assertEquals(SleepStage.ASLEEP, night.segments.first().stage)
    }

    /**
     * ⚠ **空批次 ⇒ 库里什么都不该有**（不写「空夜」）。
     */
    @Test
    fun `空批次不落库`() = runBlocking {
        sink.onNights(emptyList(), tzPlus8)

        val records = repository.nightsBetween(
            LocalDate.of(2026, 11, 19),
            LocalDate.of(2026, 11, 20),
        )
        assertTrue(records.isEmpty())
    }

    // ------------------------------------------------------------------ ⑤ 同源自重叠守卫

    /**
     * ⚠⚠ **同一批里同源且区间相交的两夜 ⇒ 跳过相交的后者**（不静默互删）。
     *
     * ⚠ 生产侧（`SleepNights.groupByConnectedComponent`）**已经**按**连通分量**分组
     *   ⇒ ⇒ 理论上不该发生 ⇒ ⇒ 这道守卫是「**防生产侧口径改错**」的兜底。
     * ⚠ 仓储的替换语义是「同源 + 区间重叠 ⇒ 旧夜整行删掉」⇒ ⇒ 若不守，两夜会**互相抹掉**。
     */
    @Test
    fun `同批同源相交的两夜只落先前者`() = runBlocking {
        val first = nightsOf(utc2310Local to (utc2310Local + 1800))
        // ⚠ 同一来源、**区间相交**（起点更晚、结束更晚）⇒ 理论上不该出现在同一批里
        val overlapping = nightsOf((utc2310Local + 600) to (utc2310Local + 3600))
        assertEquals(1, first.size)
        assertEquals(1, overlapping.size)

        sink.onNights(first + overlapping, tzPlus8)

        val records = repository.nightsBetween(
            LocalDate.of(2026, 11, 19),
            LocalDate.of(2026, 11, 20),
        )
        assertEquals("相交的后者被跳过 ⇒ 库里只有先落的那一夜", 1, records.size)
        assertEquals(1800L * 1000L, records.single().night.totalSleepMs)
    }
}

/**
 * **假 DAO**（内存实现；⚠ **继承** [SleepNightDao] ⇒ 替换逻辑用**生产代码**）。
 */
private class SinkFakeSleepNightDao : SleepNightDao() {

    private val nights = mutableListOf<SleepNightEntity>()
    private val segments = mutableListOf<SleepSegmentEntity>()
    private var nextId = 1L

    /** 观察流（模拟 Room 的 `Flow`）。 */
    private val flow = MutableStateFlow<List<SleepNightEntity>>(emptyList())

    override suspend fun insertNight(entity: SleepNightEntity): Long {
        // ⚠⚠ 模拟**唯一索引**（`(sourceId, fallAsleepAtMs)`）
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
