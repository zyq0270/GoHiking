package com.gohiking.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import com.gohiking.core.database.entity.MediaIndexEntity
import com.gohiking.core.database.entity.TripEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * v0.7.0 插桩测试基线补 6 条（沿用 MigrationTest.kt / TripDaoFilterTest.kt 的写法）。
 *
 * 迁移类用例用 MigrationTestHelper（旧 schema JSON 建库 → 迁移 → 断言），
 * DAO 类用例用 Room.inMemoryDatabaseBuilder（真实 SQLite）。需要真机 / 模拟器执行
 * connectedAndroidTest —— 本轮**只补齐用例，未运行**（CI instrumentation job 默认禁用）。
 */
@RunWith(AndroidJUnit4::class)
class RoomContractInstrumentedTest {

    private val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        GhDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val dbName = "room-contract-test.db"
    private lateinit var db: GhDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GhDatabase::class.java,
        ).allowMainThreadQueries().build()
        runBlocking {
            db.tripDao().insert(trip("n1", "NORMAL", "FINISHED", 1_000L, 100.0))
            db.tripDao().insert(trip("n2", "NORMAL", "FINISHED", 2_000L, 200.0))
            db.tripDao().insert(trip("b1", "BLIND", "FINISHED", 4_000L, 400.0))
            db.tripDao().insert(trip("b2", "BLIND", "FINISHED", 5_000L, 500.0))
            // 非 FINISHED：不得进历史列表 / 汇总统计
            db.tripDao().insert(trip("r1", "NORMAL", "RECORDING", 6_000L, 600.0))
            db.tripDao().insert(trip("p1", "BLIND", "PAUSED", 7_000L, 700.0))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** ① MIGRATION_5_6：旧行 scanTrusted 默认 0，且新列可写（v6 加列）。 */
    @Test
    fun migrate5to6_scanTrustedDefaultsToUntrustedAndAcceptsWrites() {
        helper.createDatabase(dbName, 5).apply {
            execSQL(
                "INSERT INTO media_index (mediaStoreId, mediaType, dateModifiedMs, uri, dateTakenMs, " +
                    "latWgs84, lngWgs84, latGcj02, lngGcj02, isApproximate, durationMs, sizeBytes, indexedAt) " +
                    "VALUES (1,'IMAGE',100,'content://media/1',90,39.9,116.4,39.9,116.4,0,NULL,1000,1000)",
            )
            close()
        }

        val upgraded = helper.runMigrationsAndValidate(dbName, 6, true, MIGRATION_5_6)

        upgraded.query("SELECT mediaStoreId, scanTrusted FROM media_index").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
            // 旧行一律迁移为 0（不可信）→ 升级后第一次扫描必须重读 EXIF
            assertEquals(0, c.getInt(1))
        }
        upgraded.execSQL("UPDATE media_index SET scanTrusted = 1 WHERE mediaStoreId = 1")
        upgraded.query("SELECT scanTrusted FROM media_index WHERE mediaStoreId = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        upgraded.close()
    }

    /** ② v3 → v5 链式迁移：一次过 MIGRATION_3_4 + MIGRATION_4_5，数据不丢、列/表齐全。 */
    @Test
    fun migrate3to5_chainedMigrationsPreserveDataAndAddColumns() {
        helper.createDatabase(dbName, 3).apply {
            execSQL(
                "INSERT INTO trip (id, name, note, plannedRouteId, startTime, endTime, durationSec, " +
                    "movingDurationSec, pausedDurationSec, distanceM, totalAscentM, totalDescentM, " +
                    "maxAltitudeM, minAltitudeM, avgSpeedMps, avgPaceSecPerKm, maxSpeedMps, steps, " +
                    "stepSource, caloriesKcal, altitudeSource, hasBarometer, status, createdAt) " +
                    "VALUES ('t1','徒步1',NULL,NULL,1000,2000,10,10,0,1000.0,10.0,5.0,NULL,NULL,NULL,NULL," +
                    "NULL,-1,'UNAVAILABLE',NULL,'GPS_ONLY',0,'FINISHED',1000)",
            )
            close()
        }

        val upgraded = helper.runMigrationsAndValidate(
            dbName, 5, true, MIGRATION_3_4, MIGRATION_4_5,
        )

        // MIGRATION_3_4：既有记录保留、walkType 一律默认 NORMAL
        upgraded.query("SELECT id, name, walkType FROM trip").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("t1", c.getString(0))
            assertEquals("徒步1", c.getString(1))
            assertEquals("NORMAL", c.getString(2))
        }
        // MIGRATION_3_4：blind_walk 表已建，外键（tripId → trip.id）生效
        upgraded.execSQL(
            "INSERT INTO blind_walk (tripId, targetLat, targetLng, targetLabel, targetKind, startLat, " +
                "startLng, plannedDistM, plannedPathM, seed, mode, createdAt, revealedAt) " +
                "VALUES ('t1', 39.9, 116.4, '目标', 'COORDINATE', 39.89, 116.39, 1500.0, NULL, 42, 'WALK', 1000, NULL)",
        )
        // MIGRATION_4_5：recording_state 两列已加（空表也能查列，不写数据）
        upgraded.query("PRAGMA table_info(recording_state)").use { c ->
            val columns = mutableListOf<String>()
            while (c.moveToNext()) columns += c.getString(1)
            assertTrue("blindContextJson 应存在", "blindContextJson" in columns)
            assertTrue("blindSpokenMarksJson 应存在", "blindSpokenMarksJson" in columns)
        }
        upgraded.close()
    }

    /** ③ 盲步筛选 DAO 查询：只返回 BLIND，按 startTime 倒序。 */
    @Test
    fun finishedByType_returnsOnlyBlindInDescendingOrder() = runBlocking {
        val list = db.tripDao().observeFinishedByType("BLIND").first()
        assertEquals(2, list.size)
        assertEquals(listOf("b2", "b1"), list.map { it.id })
        assertTrue(list.all { it.walkType == "BLIND" })
    }

    /** ④ FINISHED 过滤：RECORDING / PAUSED 不进列表、也不进任何类型筛选。 */
    @Test
    fun onlyFinishedTripsEnterListAndStats() = runBlocking {
        val finished = db.tripDao().observeFinished().first()
        assertEquals(4, finished.size)
        assertTrue(finished.all { it.status == "FINISHED" })

        val all = db.tripDao().observeFinishedByType(null).first()
        assertEquals(4, all.size)
        assertTrue(all.none { it.id == "r1" || it.id == "p1" })

        // 盲步筛选也必须排除仍处于 PAUSED 的 p1
        val blind = db.tripDao().observeFinishedByType("BLIND").first()
        assertTrue(blind.none { it.id == "p1" })
        assertEquals(4, db.tripDao().finishedAll().size)
    }

    /** ⑤ walkType 汇总一致性：列表与汇总统计对每种筛选口径都必须同源。 */
    @Test
    fun walkTypeSummaryMatchesFilteredListForEveryFilter() = runBlocking {
        for (type in listOf(null, "NORMAL", "BLIND")) {
            val list = db.tripDao().observeFinishedByType(type).first()
            val summary = db.tripDao().observeSummaryByType(type).first()
            assertEquals("count for $type", list.size, summary.c)
            assertEquals("distance for $type", list.sumOf { it.distanceM }, summary.d, 0.001)
            assertEquals("duration for $type", list.sumOf { it.durationSec }, summary.t)
            assertEquals("ascent for $type", list.sumOf { it.totalAscentM }, summary.a, 0.001)
        }
    }

    /** ⑥ 媒体索引复合主键 (mediaStoreId, mediaType)：同 id 不同 type 两行都保留，同键 upsert 更新。 */
    @Test
    fun mediaIndexCompositePrimaryKeyAllowsSameIdDifferentType() = runBlocking {
        val dao = db.mediaDao()
        dao.upsertIndex(
            listOf(
                mediaIndex(1L, "IMAGE", 100L, trusted = false),
                mediaIndex(1L, "VIDEO", 200L, trusted = true),
            ),
        )
        // _ID 在 images/video 两表可能重号 → 必须靠复合主键区分，不是唯一索引
        assertEquals(2, dao.countIndex())
        assertEquals(
            setOf(1L to "IMAGE", 1L to "VIDEO"),
            dao.indexKeys().map { it.mediaStoreId to it.mediaType }.toSet(),
        )

        // 同键 upsert 应更新而非新增行
        dao.upsertIndex(listOf(mediaIndex(1L, "IMAGE", 999L, trusted = true)))
        assertEquals(2, dao.countIndex())
        val imageKey = dao.indexKeys().single { it.mediaType == "IMAGE" }
        assertEquals(999L, imageKey.dateModifiedMs)
        assertTrue(imageKey.scanTrusted)
    }

    private fun trip(
        id: String,
        walkType: String,
        status: String,
        start: Long,
        distance: Double,
    ) = TripEntity(
        id = id,
        name = "行程 $id",
        note = null,
        plannedRouteId = null,
        startTime = start,
        endTime = start + 1000,
        durationSec = 10,
        movingDurationSec = 10,
        pausedDurationSec = 0,
        distanceM = distance,
        totalAscentM = 1.0,
        totalDescentM = 1.0,
        maxAltitudeM = null,
        minAltitudeM = null,
        avgSpeedMps = null,
        avgPaceSecPerKm = null,
        maxSpeedMps = null,
        steps = -1,
        stepSource = "UNAVAILABLE",
        caloriesKcal = null,
        altitudeSource = "GPS_ONLY",
        hasBarometer = false,
        status = status,
        createdAt = start,
        walkType = walkType,
    )

    private fun mediaIndex(
        id: Long,
        type: String,
        modified: Long,
        trusted: Boolean,
    ) = MediaIndexEntity(
        mediaStoreId = id,
        mediaType = type,
        dateModifiedMs = modified,
        uri = "content://media/$id/$type",
        dateTakenMs = null,
        latWgs84 = null,
        lngWgs84 = null,
        latGcj02 = null,
        lngGcj02 = null,
        isApproximate = false,
        durationMs = null,
        sizeBytes = null,
        indexedAt = modified,
        scanTrusted = trusted,
    )
}
