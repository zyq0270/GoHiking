package com.gohiking.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** MIGRATION_1_2：高程与难度改可空时，计划线路、腿和途经点均不得被外键级联删除。 */
    @Test
    fun migrate1to2_plannedRouteHierarchyKeepsData() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("PRAGMA foreign_keys=ON")
            execSQL(
                "INSERT INTO planned_route (id, name, note, source, createdAt, totalDistanceM, " +
                    "totalAscentM, totalDescentM) VALUES ('r1','旧线路','备注','MANUAL',1000,5000.0,300.0,280.0)",
            )
            execSQL(
                "INSERT INTO planned_leg (id, plannedRouteId, legType, distanceM, ascentM, descentM, " +
                    "estimatedMin, difficulty, polylineJson) " +
                    "VALUES ('l1','r1','OUTBOUND',2500.0,180.0,160.0,45,'MODERATE','[[39.9,116.4]]')",
            )
            execSQL(
                "INSERT INTO planned_waypoint (id, legId, orderIndex, latitude, longitude, name, source) " +
                    "VALUES ('w1','l1',0,39.9,116.4,'山口','MANUAL')",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 2, true, MIGRATION_1_2)

        db.query("SELECT COUNT(*) FROM planned_route").use { c ->
            c.moveToFirst()
            assertEquals(1, c.getInt(0))
        }
        db.query("SELECT plannedRouteId, ascentM, descentM, difficulty FROM planned_leg").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("r1", c.getString(0))
            assertEquals(180.0, c.getDouble(1), 0.0)
            assertEquals(160.0, c.getDouble(2), 0.0)
            assertEquals("MODERATE", c.getString(3))
        }
        db.query("SELECT legId, name FROM planned_waypoint").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("l1", c.getString(0))
            assertEquals("山口", c.getString(1))
        }
        db.close()
    }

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
                "statAnchorM, markAnchorM, movingSecBySegmentJson, blindContextJson, blindSpokenMarksJson, updatedAt) "
                    +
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

    /**
     * MIGRATION_6_7：两条索引都在（tripId、tripId+timestamp；Room 命名规则敏感）。
     *
     * ⚠ **第三条索引（tripId+capability+sourceId）不在这里** —— 它随来源两列一起在
     * **MIGRATION_7_8** 才建（v7 已发布 ⇒ 形状不可改，见 Migrations.kt）。
     */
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
            listOf(
                "index_health_sample_tripId",
                "index_health_sample_tripId_timestamp",
            ),
            names,
        )
        db.close()
    }

    /**
     * MIGRATION_7_8：旧样本**原样保留**，但来源**不编造**（PRD `F-WEAR-25`）。
     *
     * ⚠ 迁移要**重建表**（SQLite 不能去掉列的 NOT NULL）⇒ 最怕「重建时丢行 / 串列」。
     * ⚠ v7 的样本**本来就没有来源** ⇒ `sourceId` 一律写哨兵 `'unknown'`、`sourceName` 留 null
     *   ⇒ **不倒推**一个设备名上去（历史样本显示为「来源未知」是诚实的）。
     */
    @Test
    fun `迁移7到8_旧样本保留且来源不编造`() {
        helper.createDatabase(dbName, 7).apply {
            execSQL(TRIP_INSERT_V6)
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value) " +
                    "VALUES ('t6','HEART_RATE',1000,72.0)",
            )
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value) " +
                    "VALUES ('t6','SPO2',1000,98.0)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 8, true, MIGRATION_7_8)

        db.query(
            "SELECT tripId, capability, timestamp, value, sourceId, sourceName " +
                "FROM health_sample ORDER BY id",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("t6", c.getString(0))
            assertEquals("HEART_RATE", c.getString(1))
            assertEquals(1000L, c.getLong(2))
            assertEquals(72.0, c.getDouble(3), 0.001)
            assertEquals("unknown", c.getString(4))
            assertTrue("sourceName 应仍为 null", c.isNull(5))
            assertTrue(c.moveToNext())
            assertEquals("SPO2", c.getString(1))
            assertEquals(98.0, c.getDouble(3), 0.001)
            assertEquals("unknown", c.getString(4))
        }
        db.close()
    }

    /**
     * MIGRATION_7_8：`tripId` 改**可空** ⇒ 常态采集样本（不挂行程）写得进去（PRD `F-WEAR-35`）。
     */
    @Test
    fun `迁移7到8_常态样本可不挂行程`() {
        helper.createDatabase(dbName, 7).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 8, true, MIGRATION_7_8)

        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId) " +
                "VALUES (NULL,'STEPS',2000,1234.0,'WEARABLE|huawei-watch|watch-1|steps')",
        )
        db.query("SELECT tripId, value, sourceId FROM health_sample WHERE capability='STEPS'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue("tripId 应为 null（常态采集样本不挂行程）", c.isNull(0))
            assertEquals(1234.0, c.getDouble(1), 0.001)
            assertEquals("WEARABLE|huawei-watch|watch-1|steps", c.getString(2))
        }
        db.close()
    }

    /** MIGRATION_7_8：三条索引齐全（含按来源分组统计用的 tripId+capability+sourceId） */
    @Test
    fun `迁移7到8_健康样本索引齐全`() {
        helper.createDatabase(dbName, 7).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 8, true, MIGRATION_7_8)

        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='health_sample' " +
                "ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        assertEquals(
            listOf(
                "index_health_sample_tripId",
                "index_health_sample_tripId_capability_sourceId",
                "index_health_sample_tripId_timestamp",
            ),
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

    /**
     * MIGRATION_6_7：数据来源两列存在（PRD F-WEAR-25）。
     *
     * - `sourceId`：**非空**且带默认值 `'unknown'`（没来源的样本也要有明确哨兵，不能是空串）；
     * - `sourceName`：**可空**（显示名快照；没有就是 null）。
     */
    @Test
    fun `迁移6到7_健康样本有来源两列`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        // 列存在 + 类型 + 可空性 + 默认值
        db.query("PRAGMA table_info(`health_sample`)").use { c ->
            val columns = mutableMapOf<String, Triple<Int, Boolean, String?>>()
            while (c.moveToNext()) {
                columns[c.getString(1)] = Triple(c.getInt(2), c.getInt(3) == 1, c.getString(4))
            }
            assertTrue("应有 sourceId 列", columns.containsKey("sourceId"))
            assertTrue("应有 sourceName 列", columns.containsKey("sourceName"))
            // sourceId：TEXT / NOT NULL / DEFAULT 'unknown'
            val (sourceIdType, sourceIdNotNull, sourceIdDefault) = columns.getValue("sourceId")
            assertEquals("TEXT", sourceIdType)
            assertTrue("sourceId 必须非空", sourceIdNotNull)
            assertEquals("'unknown'", sourceIdDefault)
            // sourceName：TEXT / 可空 / 无默认值
            val (sourceNameType, sourceNameNotNull, _) = columns.getValue("sourceName")
            assertEquals("TEXT", sourceNameType)
            assertTrue("sourceName 必须可空", !sourceNameNotNull)
        }
        db.close()
    }

    /**
     * MIGRATION_6_7：带来源的样本能写入并读回（sourceId / sourceName 原样往返）。
     *
     * 缺来源的样本（不写这两列）⇒ `sourceId` 落 `'unknown'`、`sourceName` 落 null。
     */
    @Test
    fun `迁移6到7_带来源的样本能写入并读回`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                "VALUES ('t6','HEART_RATE',1000,72.0,'WEARABLE|jring|ring-1|heart-rate','指环 3 Pro')",
        )
        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value) " +
                "VALUES ('t6','SPO2',2000,97.0)",
        )

        db.query("SELECT capability, sourceId, sourceName FROM health_sample ORDER BY timestamp").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("HEART_RATE", c.getString(0))
            assertEquals("WEARABLE|jring|ring-1|heart-rate", c.getString(1))
            assertEquals("指环 3 Pro", c.getString(2))
            assertTrue(c.moveToNext())
            assertEquals("SPO2", c.getString(0))
            // 缺来源 ⇒ 落默认哨兵（不是空串）
            assertEquals("unknown", c.getString(1))
            assertTrue("sourceName 应为 null", c.isNull(2))
        }
        db.close()
    }

    /**
     * MIGRATION_6_7：按来源分组统计**不混算**（PRD F-WEAR-25）。
     *
     * 同一能力（心率）两个来源 ⇒ 两个组，avg/max/min 各自独立。
     */
    @Test
    fun `迁移6到7_按来源分组统计不混算`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                "VALUES ('t6','HEART_RATE',1000,60.0,'PHONE_SENSOR|phone||heart-rate','本机心率')",
        )
        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                "VALUES ('t6','HEART_RATE',2000,80.0,'WEARABLE|jring|ring-1|heart-rate','指环 3 Pro')",
        )

        db.query(
            "SELECT capability, sourceId, MIN(sourceName) AS sourceName, AVG(value) AS avg, " +
                "MAX(value) AS max, MIN(value) AS min, COUNT(*) AS cnt " +
                "FROM health_sample WHERE tripId='t6' GROUP BY capability, sourceId " +
                "ORDER BY sourceId",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("HEART_RATE", c.getString(0))
            assertEquals("PHONE_SENSOR|phone||heart-rate", c.getString(1))
            assertEquals("本机心率", c.getString(2))
            assertEquals(60.0, c.getDouble(3), 0.001)
            assertEquals(1, c.getInt(6))
            assertTrue(c.moveToNext())
            assertEquals("WEARABLE|jring|ring-1|heart-rate", c.getString(1))
            assertEquals("指环 3 Pro", c.getString(2))
            assertEquals(80.0, c.getDouble(3), 0.001)
            assertEquals(1, c.getInt(6))
            // 只有两组（没有把两个来源混成一组）
            assertTrue("不应有第三组", !c.moveToNext())
        }
        db.close()
    }

    /**
     * MIGRATION_6_7：`tripId` **可空**（PRD `F-WEAR-35`「健康数据常态采集」）。
     *
     * - 列仍是 TEXT，但**不再 NOT NULL**（null = 常态采集样本）；
     * - 外键**仍是** `ON DELETE CASCADE`（非空的那部分照旧级联）。
     */
    @Test
    fun `迁移6到7_tripId可空`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        db.query("PRAGMA table_info(`health_sample`)").use { c ->
            val columns = mutableMapOf<String, Triple<Int, Boolean, String?>>()
            while (c.moveToNext()) {
                columns[c.getString(1)] = Triple(c.getInt(2), c.getInt(3) == 1, c.getString(4))
            }
            assertTrue("应有 tripId 列", columns.containsKey("tripId"))
            val (_, tripIdNotNull, _) = columns.getValue("tripId")
            assertFalse("tripId 必须可空（常态采集样本不挂行程）", tripIdNotNull)
        }
        db.close()
    }

    /**
     * MIGRATION_6_7：**常态采集样本**（`tripId = null`）能写入。
     */
    @Test
    fun `迁移6到7_常态样本可写入`() {
        helper.createDatabase(dbName, 6).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 7, true, MIGRATION_6_7)

        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId) " +
                "VALUES (NULL,'HEART_RATE',1000,72.0,'WEARABLE|jring|ring-1|heart-rate')",
        )
        db.query("SELECT tripId, capability, value FROM health_sample").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue("常态样本的 tripId 应为 null", c.isNull(0))
            assertEquals("HEART_RATE", c.getString(1))
            assertEquals(72.0, c.getDouble(2), 0.001)
        }
        db.close()
    }

    /**
     * MIGRATION_6_7：删行程 ⇒ **只**删该行程的样本；**常态样本（tripId IS NULL）不动**。
     *
     * ⚠ **可空列不参与外键检查**（SQLite：NULL 不等于任何值 ⇒ 外键匹配不上 ⇒ 不检查）
     *   ⇒ 一张表覆盖「运动期间」与「常态」两种用途，且删行程不会误伤常态数据。
     */
    @Test
    fun `迁移6到7_删行程不动常态样本`() {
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
        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value) " +
                "VALUES (NULL,'HEART_RATE',3000,72.0)",
        )

        db.execSQL("DELETE FROM trip WHERE id='t6'")

        db.query("SELECT tripId, capability FROM health_sample").use { c ->
            assertTrue(c.moveToFirst())
            // 行程样本被级联删除 ⇒ 只剩常态样本
            assertTrue("常态样本的 tripId 应为 null", c.isNull(0))
            assertEquals("HEART_RATE", c.getString(1))
            assertTrue("不应有第二行（行程样本已被级联删除）", !c.moveToNext())
        }
        db.close()
    }

    /**
     * MIGRATION_8_9：v8 的**旧数据完整保留**，且五个窗口列**一律为 null**。
     *
     * ⚠ 语义：窗口列全为 null ⇒「这一行不是聚合行」（原始样本行）。
     * ⚠ 迁移只做 `ALTER TABLE ... ADD COLUMN` ⇒ 不重建表 ⇒ 索引/行/既有列值都不受影响。
     */
    @Test
    fun `迁移8到9_旧样本完整保留且窗口列为空`() {
        helper.createDatabase(dbName, 8).apply {
            execSQL(TRIP_INSERT_V6)
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                    "VALUES ('t6','HEART_RATE',1000,72.0,'WEARABLE|jring|ring-1|heart-rate','指环 3 Pro')",
            )
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                    "VALUES (NULL,'STEPS',2000,1234.0,'WEARABLE|huawei-watch|watch-1|steps','HUAWEI WATCH GT 3 Pro')",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 9, true, MIGRATION_8_9)

        db.query(
            "SELECT tripId, capability, timestamp, value, sourceId, sourceName, " +
                "windowStartMs, windowEndMs, minValue, maxValue, sampleCount " +
                "FROM health_sample ORDER BY id",
        ).use { c ->
            assertTrue(c.moveToFirst())
            // 既有列的值**一字不变**
            assertEquals("t6", c.getString(0))
            assertEquals("HEART_RATE", c.getString(1))
            assertEquals(1000L, c.getLong(2))
            assertEquals(72.0, c.getDouble(3), 0.001)
            assertEquals("WEARABLE|jring|ring-1|heart-rate", c.getString(4))
            assertEquals("指环 3 Pro", c.getString(5))
            // 五个窗口列一律 null（原始样本行）
            assertTrue("windowStartMs 应为 null", c.isNull(6))
            assertTrue("windowEndMs 应为 null", c.isNull(7))
            assertTrue("minValue 应为 null", c.isNull(8))
            assertTrue("maxValue 应为 null", c.isNull(9))
            assertTrue("sampleCount 应为 null", c.isNull(10))

            assertTrue(c.moveToNext())
            // 常态采集样本（tripId = null）也没被迁移动到
            assertTrue("tripId 应仍为 null", c.isNull(0))
            assertEquals("STEPS", c.getString(1))
            assertEquals(1234.0, c.getDouble(3), 0.001)
            assertTrue("windowStartMs 应为 null", c.isNull(6))
            assertTrue("sampleCount 应为 null", c.isNull(10))
            assertTrue("不应有第三行", !c.moveToNext())
        }
        db.close()
    }

    /**
     * MIGRATION_8_9：**聚合行**能写入并原样读回窗口字段（PRD `F-WEAR-42` 落库形态）。
     *
     * 一行 = 一个时间窗口：指标 + 来源 + 窗口起止 + 聚合值 + 最低/最高 + 样本条数。
     */
    @Test
    fun `迁移8到9_聚合行能写入并读回窗口字段`() {
        helper.createDatabase(dbName, 8).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 9, true, MIGRATION_8_9)

        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName, " +
                "windowStartMs, windowEndMs, minValue, maxValue, sampleCount) " +
                "VALUES ('t6','HEART_RATE',60000,72.5,'WEARABLE|jring|ring-1|heart-rate','指环 3 Pro'," +
                "60000,120000,60.0,85.0,12)",
        )
        db.query(
            "SELECT capability, timestamp, value, sourceId, sourceName, " +
                "windowStartMs, windowEndMs, minValue, maxValue, sampleCount " +
                "FROM health_sample",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("HEART_RATE", c.getString(0))
            assertEquals(60000L, c.getLong(1))
            assertEquals(72.5, c.getDouble(2), 0.001)
            assertEquals("WEARABLE|jring|ring-1|heart-rate", c.getString(3))
            assertEquals("指环 3 Pro", c.getString(4))
            assertEquals(60000L, c.getLong(5))
            assertEquals(120000L, c.getLong(6))
            assertEquals(60.0, c.getDouble(7), 0.001)
            assertEquals(85.0, c.getDouble(8), 0.001)
            assertEquals(12, c.getInt(9))
        }
        db.close()
    }

    /**
     * MIGRATION_8_9：三条索引仍齐全（Room 命名规则敏感，顺序敏感）。
     *
     * ⚠ 迁移走 `ALTER TABLE ... ADD COLUMN` ⇒ **不重建表** ⇒ 索引一个都不该丢。
     */
    @Test
    fun `迁移8到9_健康样本索引齐全`() {
        helper.createDatabase(dbName, 8).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 9, true, MIGRATION_8_9)

        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='health_sample' " +
                "ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        assertEquals(
            listOf(
                "index_health_sample_tripId",
                "index_health_sample_tripId_capability_sourceId",
                "index_health_sample_tripId_timestamp",
            ),
            names,
        )
        db.close()
    }

    /**
     * MIGRATION_8_9：窗口五列的类型与可空性符合 Room 导出的 9.json。
     *
     * - `windowStartMs` / `windowEndMs` / `sampleCount`：INTEGER / 可空；
     * - `minValue` / `maxValue`：REAL / 可空。
     */
    @Test
    fun `迁移8到9_窗口五列类型与可空性正确`() {
        helper.createDatabase(dbName, 8).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 9, true, MIGRATION_8_9)

        db.query("PRAGMA table_info(`health_sample`)").use { c ->
            val columns = mutableMapOf<String, Pair<String, Boolean>>()
            while (c.moveToNext()) {
                columns[c.getString(1)] = Pair(c.getString(2), c.getInt(3) == 1)
            }
            assertEquals("INTEGER" to false, columns.getValue("windowStartMs"))
            assertEquals("INTEGER" to false, columns.getValue("windowEndMs"))
            assertEquals("REAL" to false, columns.getValue("minValue"))
            assertEquals("REAL" to false, columns.getValue("maxValue"))
            assertEquals("INTEGER" to false, columns.getValue("sampleCount"))
        }
        db.close()
    }

    /**
     * MIGRATION_9_10：**新建睡眠两表**（夜 + 段；PRD `F-WEAR-44` ㉔）。
     *
     * ⚠ 迁移只做「建表 + 建索引」，不动任何既有表 ⇒ 既有行程必须原样保留。
     */
    @Test
    fun `迁移9到10_既有行程数据保留`() {
        helper.createDatabase(dbName, 9).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 10, true, MIGRATION_9_10)

        db.query("SELECT id, name FROM trip").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("t6", c.getString(0))
            assertEquals("徒步6", c.getString(1))
        }
        db.close()
    }

    /**
     * MIGRATION_9_10：睡眠两表**可写、字段原样读回**。
     *
     * ⚠ `stage` **必须是 NULL**（表侧拿不到阶段 ⇒ 不许编一个「浅睡」出来）。
     */
    @Test
    fun `迁移9到10_睡眠两表可写且字段原样读回`() {
        helper.createDatabase(dbName, 9).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 10, true, MIGRATION_9_10)

        db.execSQL(
            "INSERT INTO sleep_night (localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                "tzOffsetMinutes, sourceId, sourceName, updatedAtMs) " +
                "VALUES (20716,1000,2000,1000,480,'WEARABLE|huawei-watch|w1|sleep','华为手表',3000)",
        )
        db.execSQL(
            "INSERT INTO sleep_segment (nightId, startMs, endMs, durationMs, stage) " +
                "VALUES (1,1000,2000,1000,NULL)",
        )

        db.query(
            "SELECT localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                "tzOffsetMinutes, sourceId, sourceName, updatedAtMs FROM sleep_night",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(20716L, c.getLong(0))
            assertEquals(1000L, c.getLong(1))
            assertEquals(2000L, c.getLong(2))
            assertEquals(1000L, c.getLong(3))
            // ⚠ 时区偏移必须落库（事后改时区也能还原那晚的本地时刻）
            assertEquals(480, c.getInt(4))
            assertEquals("WEARABLE|huawei-watch|w1|sleep", c.getString(5))
            assertEquals("华为手表", c.getString(6))
            assertEquals(3000L, c.getLong(7))
        }

        db.query("SELECT nightId, startMs, endMs, durationMs, stage FROM sleep_segment").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1L, c.getLong(0))
            assertEquals(1000L, c.getLong(1))
            assertEquals(2000L, c.getLong(2))
            assertEquals(1000L, c.getLong(3))
            // ⚠ 阶段可空 ⇒ NULL 合法（表侧拿不到阶段）
            assertTrue("stage 应为 null（表侧拿不到阶段）", c.isNull(4))
        }
        db.close()
    }

    /**
     * MIGRATION_9_10：**睡眠索引齐全**（Room 命名规则敏感，顺序敏感）。
     *
     * ⚠ `sleep_night` 三条：按归属日、**去重键（唯一）**、按入睡时刻；
     *   `sleep_segment` 一条：按夜查段。
     */
    @Test
    fun `迁移9到10_睡眠索引齐全`() {
        helper.createDatabase(dbName, 9).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 10, true, MIGRATION_9_10)

        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='sleep_night' ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        assertEquals(
            listOf(
                "index_sleep_night_fallAsleepAtMs",
                "index_sleep_night_localDateEpochDay",
                "index_sleep_night_sourceId_fallAsleepAtMs",
            ),
            names,
        )

        val segNames = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='sleep_segment' ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) segNames += c.getString(0)
        }
        assertEquals(listOf("index_sleep_segment_nightId"), segNames)
        db.close()
    }

    /**
     * MIGRATION_9_10：**去重键**是唯一索引 **(来源, 首段起点)**。
     *
     * ⚠⚠ **为什么不是「(归属日, 来源)」**：一天可以睡多次（夜里一觉 + 白天补一觉）
     *   ⇒ 旧键会把**同一天的第二觉整段吞掉**（**数据丢失**）⇒ ⇒ 改成 `(sourceId, fallAsleepAtMs)`。
     *
     * ⚠ 两条断言都钉死：
     * - **同 (来源, 入睡时刻)** ⇒ 撞键（哪怕归属日不同）；
     * - **同 (归属日, 来源)**、但**入睡时刻不同** ⇒ **不撞键**（补觉要能并存）。
     */
    @Test
    fun `迁移9到10_唯一索引拦重复夜行`() {
        helper.createDatabase(dbName, 9).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 10, true, MIGRATION_9_10)

        db.execSQL(
            "INSERT INTO sleep_night (localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                "tzOffsetMinutes, sourceId, sourceName, updatedAtMs) " +
                "VALUES (20716,1000,2000,1000,480,'WEARABLE|huawei-watch|w1|sleep','华为手表',3000)",
        )
        var thrown = false
        try {
            // ⚠⚠ **归属日不同**、来源相同、入睡时刻相同 ⇒ 照样撞键
            //   （这正是「(归属日, 来源)」旧键做不到、新键能做到的那一条）
            db.execSQL(
                "INSERT INTO sleep_night (localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                    "tzOffsetMinutes, sourceId, sourceName, updatedAtMs) " +
                    "VALUES (20717,1000,2000,1000,480,'WEARABLE|huawei-watch|w1|sleep','华为手表',3000)",
            )
        } catch (e: Exception) {
            thrown = true
        }
        assertTrue("同一 (来源, 入睡时刻) 不该能插第二行", thrown)

        // ⚠ **同一天、同来源、入睡时刻不同** ⇒ **不撞键**（补觉要能并存 ⇒ 旧键会吞掉它）
        db.execSQL(
            "INSERT INTO sleep_night (localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                "tzOffsetMinutes, sourceId, sourceName, updatedAtMs) " +
                "VALUES (20716,20000,21000,1000,480,'WEARABLE|huawei-watch|w1|sleep','华为手表',3000)",
        )
        db.query("SELECT COUNT(*) FROM sleep_night").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("同一天同来源的两觉都要在（补觉不被吞）", 2, c.getInt(0))
        }
        db.close()
    }

    /**
     * MIGRATION_9_10：**区间重叠**的窗口查询能命中**跨午夜**的夜。
     *
     * ⚠ 归属日是「**起始日**」⇒ 23:10 → 07:05 的夜归在 **D-1**
     *   ⇒ ⇒ 按**归属日**查 D 那天查不到它 ⇒ ⇒ 必须有**区间**读法。
     * ⚠ 半开区间：`fallAsleepAtMs < windowEndMs AND wakeUpAtMs > windowStartMs`。
     */
    @Test
    fun `迁移9到10_区间窗口能命中跨午夜的夜`() {
        helper.createDatabase(dbName, 9).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 10, true, MIGRATION_9_10)

        // ⚠ 一觉 23:10 → 次日 07:05（绝对毫秒；跨午夜 ⇒ 归属日是前一天）
        db.execSQL(
            "INSERT INTO sleep_night (localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                "tzOffsetMinutes, sourceId, sourceName, updatedAtMs) " +
                "VALUES (20715,1000,3000,2000,480,'WEARABLE|huawei-watch|w1|sleep','华为手表',3000)",
        )

        // ⚠ 窗口 = [2000, 4000)（与这觉**相交**）⇒ 必须命中
        db.query(
            "SELECT COUNT(*) FROM sleep_night " +
                "WHERE fallAsleepAtMs < 4000 AND wakeUpAtMs > 2000",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("跨午夜的夜必须被区间窗口命中", 1, c.getInt(0))
        }

        // ⚠ 窗口 = [3000, 4000)（**边界相接** ⇒ 半开区间 ⇒ 不命中）
        db.query(
            "SELECT COUNT(*) FROM sleep_night " +
                "WHERE fallAsleepAtMs < 4000 AND wakeUpAtMs > 3000",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("边界相接不该命中（半开区间）", 0, c.getInt(0))
        }
        db.close()
    }

    /**
     * MIGRATION_9_10：删夜 ⇒ 段被**级联删除**（外键 CASCADE ⇒ 无孤儿段）。
     */
    @Test
    fun `迁移9到10_删夜时段被级联删除`() {
        helper.createDatabase(dbName, 9).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 10, true, MIGRATION_9_10)

        // SQLite 默认关闭外键约束，测试里显式打开（否则级联行为测不出来）
        db.execSQL("PRAGMA foreign_keys=ON")
        db.execSQL(
            "INSERT INTO sleep_night (localDateEpochDay, fallAsleepAtMs, wakeUpAtMs, totalSleepMs, " +
                "tzOffsetMinutes, sourceId, sourceName, updatedAtMs) " +
                "VALUES (20716,1000,2000,1000,480,'WEARABLE|huawei-watch|w1|sleep','华为手表',3000)",
        )
        db.execSQL(
            "INSERT INTO sleep_segment (nightId, startMs, endMs, durationMs, stage) " +
                "VALUES (1,1000,2000,1000,NULL)",
        )
        db.execSQL("DELETE FROM sleep_night WHERE id = 1")

        db.query("SELECT COUNT(*) FROM sleep_segment").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        db.close()
    }

    /**
     * MIGRATION_10_11：**重复的窗口行被清掉**（每组保留最早的那条）+ **唯一索引建成**。
     *
     * ⚠ 老库的落库是「先查后插」（非原子）⇒ 可能已经留下同窗口的重复行
     *   ⇒ 不清 ⇒ 建唯一索引会失败 ⇒ 升级即崩溃。
     * ⚠ **原始行（`windowStartMs IS NULL`）一律不动**（不参与去重、也不撞键）。
     */
    @Test
    fun `迁移10到11_重复窗口行被清掉且唯一索引建成`() {
        helper.createDatabase(dbName, 10).apply {
            execSQL(TRIP_INSERT_V6)
            // ⚠ 同一 (能力, 来源, 窗口起点) 的**三条**窗口行
            execSQL(WINDOW_ROW_INSERT_V10.format(1, 70.0))
            execSQL(WINDOW_ROW_INSERT_V10.format(2, 71.0))
            execSQL(WINDOW_ROW_INSERT_V10.format(3, 72.0))
            // ⚠ 别的能力（同一来源、同一窗口）⇒ **不该**被清
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName, " +
                    "windowStartMs, windowEndMs, minValue, maxValue, sampleCount) " +
                    "VALUES (NULL,'SPO2',1000,98.0,'S1','手表',1000,2000,NULL,NULL,5)",
            )
            // ⚠ **原始行**（窗口列全空）⇒ **一条都不该被清**
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                    "VALUES (NULL,'HEART_RATE',1000,70.0,'S1','手表')",
            )
            execSQL(
                "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName) " +
                    "VALUES (NULL,'HEART_RATE',1000,70.0,'S1','手表')",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 11, true, MIGRATION_10_11)

        // ⚠ 重复的窗口行只剩**最早落库**的那条（id = 1）
        db.query(
            "SELECT id, value FROM health_sample WHERE windowStartMs IS NOT NULL " +
                "AND capability='HEART_RATE' ORDER BY id",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1L, c.getLong(0))
            assertEquals(70.0, c.getDouble(1), 0.001)
            assertTrue("重复的窗口行必须只剩一条", !c.moveToNext())
        }
        // ⚠ 别的能力**不受影响**
        db.query("SELECT COUNT(*) FROM health_sample WHERE capability='SPO2'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        // ⚠ **原始行一条都不少**
        db.query("SELECT COUNT(*) FROM health_sample WHERE windowStartMs IS NULL").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2, c.getInt(0))
        }
        db.close()
    }

    /**
     * MIGRATION_10_11：**唯一索引拦重复窗口行**（去重键 = 能力 + 来源 + 窗口起点）。
     *
     * ⚠ 索引名 / 列序 / 唯一性必须与 Room 导出的 11.json 逐字一致（Room 运行期会逐项比对）。
     */
    @Test
    fun `迁移10到11_唯一索引拦重复窗口行`() {
        helper.createDatabase(dbName, 10).apply {
            execSQL(TRIP_INSERT_V6)
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 11, true, MIGRATION_10_11)

        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='health_sample' " +
                "ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        assertEquals(
            listOf(
                "index_health_sample_capability_sourceId_windowStartMs",
                "index_health_sample_tripId",
                "index_health_sample_tripId_capability_sourceId",
                "index_health_sample_tripId_timestamp",
            ),
            names,
        )

        db.execSQL(WINDOW_ROW_INSERT_V10.format(1, 70.0))
        var thrown = false
        try {
            // ⚠⚠ 同一 (能力, 来源, 窗口起点) ⇒ **撞唯一键** ⇒ 必须被拦下
            db.execSQL(WINDOW_ROW_INSERT_V10.format(2, 71.0))
        } catch (e: Exception) {
            thrown = true
        }
        assertTrue("同一窗口不该能插第二行", thrown)
        db.close()
    }

    /**
     * MIGRATION_11_12：去重索引换成**含归属域 `tripId`** 的版本（审查修复：**D-147**）。
     *
     * ⚠⚠ **旧索引 `(capability, sourceId, windowStartMs)` 是全局的**
     *   ⇒ 同一时刻同一指标的**行程行与常态行互相撞键**
     *   ⇒ 记录期 1 分钟窗口与常态 30 分钟窗口（:00/:30 起点相同）**常态那半小时被静默丢弃**。
     * ⚠ **新索引** `(tripId, capability, sourceId, windowStartMs)` 带归属域
     *   ⇒ 两个域**互不撞键** ⇒ 两行都能落进去。
     *
     * ⚠ 本迁移是**纯 DDL** ⇒ 行数不变 ⇒ 换索引不丢数据。
     */
    @Test
    fun `迁移11到12_去重索引换成含归属域的版本`() {
        helper.createDatabase(dbName, 11).apply {
            execSQL(TRIP_INSERT_V6)
            execSQL(WINDOW_ROW_INSERT_V10.format(1, 70.0))
            close()
        }

        val db = helper.runMigrationsAndValidate(dbName, 12, true, MIGRATION_11_12)

        // ⚠ 索引集合 = Room 导出的 12.json（名 / 列序 / 唯一性逐字一致）
        val names = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='health_sample' " +
                "ORDER BY name",
        ).use { c ->
            while (c.moveToNext()) names += c.getString(0)
        }
        assertEquals(
            listOf(
                "index_health_sample_tripId",
                "index_health_sample_tripId_capability_sourceId",
                "index_health_sample_tripId_capability_sourceId_windowStartMs",
                "index_health_sample_tripId_timestamp",
            ),
            names,
        )

        // ⚠ **换索引不丢行**（纯 DDL）
        db.query("SELECT COUNT(*) FROM health_sample").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }

        // ⚠⚠ **迁移后：行程行与常态行同窗口可以共存**（旧索引下常态行会被撞键丢掉）
        db.execSQL(
            "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName, " +
                "windowStartMs, windowEndMs, minValue, maxValue, sampleCount) " +
                "VALUES ('t6','HEART_RATE',1000,71.0,'S1','手表',1000,2000,60.0,80.0,10)",
        )
        db.query(
            "SELECT COUNT(*) FROM health_sample WHERE capability='HEART_RATE' AND windowStartMs=1000",
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("行程行与常态行各一行，谁都不该挡谁", 2, c.getInt(0))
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

        /** v10 的一条**窗口行**（`{0}` = id，`{1}` = 值）。 */
        const val WINDOW_ROW_INSERT_V10 =
            "INSERT INTO health_sample (id, tripId, capability, timestamp, value, sourceId, sourceName, " +
                "windowStartMs, windowEndMs, minValue, maxValue, sampleCount) " +
                "VALUES ({0},NULL,'HEART_RATE',1000,{1},'S1','手表',1000,2000,60.0,80.0,10)"
    }
}
