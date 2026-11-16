package com.gohiking.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room 迁移测试（DEV §3.1 红线：每次加表/字段必须 +1 版本、写 Migration、配本测试）。
 *
 * 用旧版本的 schema JSON 建库 → 执行迁移 → 断言数据未丢 + 新列默认值正确 + 新表/索引齐全。
 * 需要真机/模拟器（`connectedAndroidTest`），CI 与发布前跑。
 *
 * ⚠ schema JSON 必须进 androidTest 的 assets（core/database/build.gradle.kts 的 sourceSets 已配），
 * 否则 MigrationTestHelper 读不到 schema 直接抛 "Cannot find the schema file in the assets folder"。
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        GhDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val dbName = "migration-test.db"

    /** MIGRATION_3_4：trip 加 walkType 列 + 建 blind_walk 表 */
    @Test
    fun migrate3to4_existingTripsKeepData() {
        helper.createDatabase(dbName, 3).apply {
            execSQL(
                "INSERT INTO trip (id, name, note, plannedRouteId, startTime, endTime, durationSec, " +
                    "movingDurationSec, pausedDurationSec, distanceM, totalAscentM, totalDescentM, " +
                    "maxAltitudeM, minAltitudeM, avgSpeedMps, avgPaceSecPerKm, maxSpeedMps, steps, " +
                    "stepSource, caloriesKcal, altitudeSource, hasBarometer, status, createdAt) " +
                    "VALUES ('t1','徒步1',NULL,NULL,1000,2000,10,10,0,1000.0,10.0,5.0,NULL,NULL,NULL,NULL," +
                    "NULL,-1,'UNAVAILABLE',NULL,'GPS_ONLY',0,'FINISHED',1000)",
            )
            execSQL(
                "INSERT INTO trip (id, name, note, plannedRouteId, startTime, endTime, durationSec, " +
                    "movingDurationSec, pausedDurationSec, distanceM, totalAscentM, totalDescentM, " +
                    "maxAltitudeM, minAltitudeM, avgSpeedMps, avgPaceSecPerKm, maxSpeedMps, steps, " +
                    "stepSource, caloriesKcal, altitudeSource, hasBarometer, status, createdAt) " +
                    "VALUES ('t2','徒步2',NULL,NULL,2000,3000,20,20,0,2000.0,20.0,8.0,NULL,NULL,NULL,NULL," +
                    "NULL,-1,'UNAVAILABLE',NULL,'GPS_ONLY',0,'FINISHED',2000)",
            )
            execSQL(
                "INSERT INTO trip (id, name, note, plannedRouteId, startTime, endTime, durationSec, " +
                    "movingDurationSec, pausedDurationSec, distanceM, totalAscentM, totalDescentM, " +
                    "maxAltitudeM, minAltitudeM, avgSpeedMps, avgPaceSecPerKm, maxSpeedMps, steps, " +
                    "stepSource, caloriesKcal, altitudeSource, hasBarometer, status, createdAt) " +
                    "VALUES ('t3','徒步3',NULL,NULL,3000,4000,30,30,0,3000.0,30.0,9.0,NULL,NULL,NULL,NULL," +
                    "NULL,-1,'UNAVAILABLE',NULL,'GPS_ONLY',0,'FINISHED',3000)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4)

        val rows = mutableListOf<Triple<String, String, String>>()
        db.query("SELECT id, name, walkType FROM trip ORDER BY startTime").use { c ->
            while (c.moveToNext()) {
                rows += Triple(c.getString(0), c.getString(1), c.getString(2))
            }
        }
        // 既有 3 条记录全部保留，且 walkType 一律 NORMAL
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.third == "NORMAL" })
        assertEquals(listOf("t1", "t2", "t3"), rows.map { it.first })

        // 新表 blind_walk 可写（外键生效）
        db.execSQL(
            "INSERT INTO blind_walk (tripId, targetLat, targetLng, targetLabel, targetKind, startLat, " +
                "startLng, plannedDistM, plannedPathM, seed, mode, createdAt, revealedAt) " +
                "VALUES ('t1', 39.9, 116.4, '目标', 'COORDINATE', 39.89, 116.39, 1500.0, NULL, 42, 'WALK', 1000, NULL)",
        )
        db.query("SELECT COUNT(*) FROM blind_walk").use { c ->
            c.moveToFirst()
            assertEquals(1, c.getInt(0))
        }
        db.close()
    }

    /** MIGRATION_4_5：recording_state 加盲步上下文与播报基准两列 */
    @Test
    fun migrate4to5_recordingStateKeepsData() {
        helper.createDatabase(dbName, 4).apply {
            execSQL(
                "INSERT INTO recording_state (id, tripId, status, startedAt, lastPausedAt, accumulatedPausedMs, " +
                    "currentSegment, distanceM, ascentAccumM, descentAccumM, lastDistanceMarkM, lastAscentMarkM, " +
                    "lastDescentMarkM, stepAtStart, stepSourceUsed, hasBarometer, altitudeRefM, pressureRefHpa, " +
                    "statAnchorM, markAnchorM, movingSecBySegmentJson, updatedAt) " +
                    "VALUES (1,'t9','RECORDING',1000,NULL,0,0,1234.5,10.0,5.0,0,0,0,-1,'UNAVAILABLE',0,NULL,NULL," +
                    "NULL,NULL,'{}',1000)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 5, true, MIGRATION_4_5)

        db.query("SELECT tripId, distanceM, blindContextJson, blindSpokenMarksJson FROM recording_state")
            .use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("t9", c.getString(0))
                assertEquals(1234.5, c.getDouble(1), 0.001)
                // 新列为 null（普通记录没有盲步上下文）
                assertNull(c.getString(2))
                assertNull(c.getString(3))
            }
        db.close()
    }

    /** 盲步行走中被杀进程：快照里必须有目标上下文与播报基准，恢复后目标不变 */
    @Test
    fun migrate4to5_blindContextRoundTrip() {
        helper.createDatabase(dbName, 4).close()
        val db = helper.runMigrationsAndValidate(dbName, 5, true, MIGRATION_4_5)

        val ctx = """{"targetLat":39.9,"targetLng":116.4,"targetLabel":"老鹰崖","targetKind":"POI",""" +
            """"startLat":39.89,"startLng":116.39,"straightDistanceM":1500.0,"pathDistanceM":1700.0,""" +
            """"seed":12345,"mode":"WALK"}"""
        val marks = """{"spoken200m":true,"spoken50m":false,"spokenArrived":false,""" +
            """"lastDirectionAtMs":1000,"lastDirectionDeg":30.0}"""
        db.execSQL(
            "INSERT INTO recording_state (id, tripId, status, startedAt, lastPausedAt, accumulatedPausedMs, " +
                "currentSegment, distanceM, ascentAccumM, descentAccumM, lastDistanceMarkM, lastAscentMarkM, " +
                "lastDescentMarkM, stepAtStart, stepSourceUsed, hasBarometer, altitudeRefM, pressureRefHpa, " +
                "statAnchorM, markAnchorM, movingSecBySegmentJson, blindContextJson, blindSpokenMarksJson, updatedAt) " +
                "VALUES (1,'tb','RECORDING',1000,NULL,0,0,100.0,0,0,0,0,0,-1,'UNAVAILABLE',0,NULL,NULL," +
                "NULL,NULL,'{}','$ctx','$marks',1000)",
        )
        db.query("SELECT blindContextJson, blindSpokenMarksJson FROM recording_state").use { c ->
            assertTrue(c.moveToFirst())
            val restoredCtx = c.getString(0)
            val restoredMarks = c.getString(1)
            assertNotNull(restoredCtx)
            assertTrue(restoredCtx.contains("老鹰崖"))
            assertTrue(restoredCtx.contains("12345"))
            // 200m 节点已播过 → 恢复后不重复播
            assertTrue(restoredMarks.contains("\"spoken200m\":true"))
        }
        db.close()
    }

    /**
     * MIGRATION_5_6：media_index 加 scanTrusted 列（媒体位置结论可信度）。
     *
     * 旧行一律迁移为 0（不可信）—— 这正是修复「用户手机里的照片都有 GPS，
     * 照片地图却显示『未找到带位置信息的照片或视频』」的关键：升级后第一次扫描
     * 会把这些行全部重读 EXIF，把当初没权限时缓存下来的空位置修正掉。
     */
    @Test
    fun migrate5to6_mediaIndexScanTrustedDefaultsToUntrusted() {
        helper.createDatabase(dbName, 5).apply {
            execSQL(
                "INSERT INTO media_index (mediaStoreId, mediaType, dateModifiedMs, uri, dateTakenMs, " +
                    "latWgs84, lngWgs84, latGcj02, lngGcj02, isApproximate, durationMs, sizeBytes, indexedAt) " +
                    "VALUES (1,'IMAGE',100,'content://media/1',90,39.9,116.4,39.9,116.4,0,NULL,1000,1000)",
            )
            execSQL(
                "INSERT INTO media_index (mediaStoreId, mediaType, dateModifiedMs, uri, dateTakenMs, " +
                    "latWgs84, lngWgs84, latGcj02, lngGcj02, isApproximate, durationMs, sizeBytes, indexedAt) " +
                    "VALUES (2,'VIDEO',200,'content://media/2',NULL,NULL,NULL,NULL,NULL,0,5000,2000,2000)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 6, true, MIGRATION_5_6)

        db.query("SELECT mediaStoreId, mediaType, latGcj02, scanTrusted FROM media_index ORDER BY mediaStoreId")
            .use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
                assertEquals("IMAGE", c.getString(1))
                // 旧行的坐标原样保留（不丢数据）
                assertEquals(39.9, c.getDouble(2), 0.001)
                // 但可信度一律为 0（不可信）→ 下次扫描必须重读 EXIF
                assertEquals(0, c.getInt(3))
                assertTrue(c.moveToNext())
                assertEquals(2, c.getInt(0))
                assertEquals("VIDEO", c.getString(1))
                assertTrue("latGcj02 应仍为 null", c.isNull(2))
                assertEquals(0, c.getInt(3))
            }
        db.close()
    }

    /**
     * MIGRATION_6_7：新建 health_sample 表（健康数据落到「运动记录」；DEV §9.3 D-78）。
     *
     * 迁移只做「建表 + 两条索引」，trip 表不动 ⇒ 既有行程必须原样保留。
     */
    @Test
    fun `迁移6到7_既有行程数据保留`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        db.query("SELECT id, name, walkType FROM trip").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("t6", c.getString(0))
            assertEquals("徒步6", c.getString(1))
            assertEquals("NORMAL", c.getString(2))
        }
        db.close()
    }

    /** MIGRATION_6_7：health_sample 表可写（外键生效，样本能落到行程上） */
    @Test
    fun `迁移6到7_健康样本表可写`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value) " +
                "VALUES ('t6','HEART_RATE',1000,72.0)",
        )
        db.query("SELECT capability, timestamp, value FROM health_sample").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("HEART_RATE", c.getString(0))
            assertEquals(1000L, c.getLong(1))
            assertEquals(72.0, c.getDouble(2), 0.001)
        }
        db.close()
    }

    /** MIGRATION_6_7：两条索引都在（tripId 与 tripId+timestamp；Room 命名规则敏感） */
    @Test
    fun `迁移6到7_健康样本索引齐全`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='health_sample' " +
                "ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        assertEquals(
            listOf("index_health_sample_tripId", "index_health_sample_tripId_timestamp"),
            names,
        )
        db.close()
    }

    /** MIGRATION_6_7：删行程 ⇒ 健康样本级联删除（外键 CASCADE） */
    @Test
    fun `迁移6到7_删除行程级联删除样本`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        // SQLite 默认关闭外键约束，测试里显式打开（否则级联行为测不出来）
        db.execSQL("PRAGMA foreign_keys=ON")
        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value) " +
                "VALUES ('t6','SPO2',2000,97.0)",
        )
        db.execSQL("DELETE FROM trip WHERE id='t6'")

        db.query("SELECT COUNT(*) FROM health_sample").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        db.close()
    }

    private companion object {
        /** v6 的 trip 表列（v6 = v3 列 + walkType + media_index.scanTrusted 无关） */
        const val TRIP_INSERT_V6 =
            "INSERT INTO trip (id, name, note, plannedRouteId, startTime, endTime, durationSec, " +
                "movingDurationSec, pausedDurationSec, distanceM, totalAscentM, totalDescentM, " +
                "maxAltitudeM, minAltitudeM, avgSpeedMps, avgPaceSecPerKm, maxSpeedMps, steps, " +
                "stepSource, caloriesKcal, altitudeSource, hasBarometer, status, createdAt, walkType) " +
                "VALUES ('t6','徒步6',NULL,NULL,1000,2000,10,10,0,1000.0,10.0,5.0,NULL,NULL,NULL,NULL," +
                "NULL,-1,'UNAVAILABLE',NULL,'GPS_ONLY',0,'FINISHED',1000,'NORMAL')"
    }
}
