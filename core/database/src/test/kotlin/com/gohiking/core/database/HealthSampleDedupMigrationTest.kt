package com.gohiking.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.gohiking.core.database.dao.insertWindowRowIfAbsent
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.TripEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * **MIGRATION_11_12 的迁移测试**（审查修复：**D-147**；JVM + Robolectric）。
 *
 * ## ⭐ 为什么要有这条（androidTest 的缺口）
 *
 * ⚠ 迁移的**仪器化**测试在 `src/androidTest`（`MigrationTestHelper`）⇒ **本机跑不了**
 *   （无模拟器 / 无 self-hosted runner）⇒ 迁移的回归**本机无法验证**。
 * ⚠ 而 `tools/db-verify/verify_room_migrations.py`（发布闸门）只比对**索引 / 列 / 唯一性**，
 *   **不跑 Room 自己的 schema 校验** ⇒ 「Room 能不能接受这条迁移」本机仍是盲区。
 * ⇒ ⇒ 本测试在 **JVM 里**造一个**真的 v11 库**（按 Room 导出的 `11.json` 建表 + 写
 *   `room_master_table` 的 v11 身份哈希 + `user_version = 11`）⇒ 再用 **Room 自己**打开
 *   ⇒ ⇒ Room 会跑 [MIGRATION_11_12] 并**逐项校验**迁移后的 schema
 *   ⇒ 迁移写错 ⇒ **本机立刻红**。
 *
 * ## ⭐ 钉死什么
 *
 * 1. ⚠⚠ **旧索引被换成新索引**（去重键**含归属域 `tripId`**）⇒ 行程行 / 常态行互不挡路；
 * 2. ⚠ **索引名 / 列序 / 唯一性**与 Room 导出的 `12.json` 逐字一致
 *    （差一个字符 ⇒ Room 运行期抛 "Migration didn't properly handle ..." ⇒ 升级即崩溃）；
 * 3. ⚠ **数据一条不少**（换索引是纯 DDL ⇒ 行数不变）。
 */
@RunWith(RobolectricTestRunner::class)
// ⚠ 固定 SDK 34：Robolectric 4.11 不支持 SDK 35（会抛 "Unsupported SDK"）。
@Config(sdk = [34])
class HealthSampleDedupMigrationTest {

    private lateinit var context: Context
    private lateinit var dbFile: java.io.File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = context.getDatabasePath(DB_NAME)
    }

    @After
    fun tearDown() {
        dbFile.parentFile?.deleteRecursively()
        dbFile.delete()
    }

    /**
     * ⚠⚠ **换索引**（去重键从「能力 + 来源 + 窗口起点」改成「**归属域 + 能力 + 来源 + 窗口起点**」）。
     *
     * ⚠ 旧索引**不含归属域** ⇒ 行程行与常态行**互相挡路** ⇒ 静默丢数据（D-147 的根因）。
     */
    @Test
    fun `迁移11到12_去重索引换成含归属域的版本`() {
        createV11Database()

        // ⚠ 用 **Room 自己**打开 ⇒ 触发 onUpgrade ⇒ 跑 MIGRATION_11_12 ⇒ 再逐项校验 schema
        val db = Room.databaseBuilder(context, GhDatabase::class.java, DB_NAME)
            .addMigrations(*migrationsFrom(11))
            .allowMainThreadQueries()
            .build()

        val names = db.query(
            SimpleSQLiteQuery(
                "SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='health_sample' " +
                    "ORDER BY name",
            ),
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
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

        // ⚠ **新索引必须唯一、且键含归属域**
        db.query(
            SimpleSQLiteQuery(
                "SELECT sql FROM sqlite_master WHERE type='index' " +
                    "AND name='index_health_sample_tripId_capability_sourceId_windowStartMs'",
            ),
        ).use { c ->
            assertTrue(c.moveToFirst())
            val sql = c.getString(0)
            assertTrue("新索引必须是 UNIQUE：$sql", sql.contains("CREATE UNIQUE INDEX"))
            assertTrue("新索引的键必须含归属域 tripId：$sql", sql.contains("`tripId`"))
        }

        db.close()
    }

    /**
     * ⚠ **换索引是纯 DDL ⇒ 旧索引被删掉、新索引建上 ⇒ 行数不变**。
     */
    @Test
    fun `迁移11到12_换索引不丢行`() {
        createV11Database(sampleCount = 3)

        val db = Room.databaseBuilder(context, GhDatabase::class.java, DB_NAME)
            .addMigrations(*migrationsFrom(11))
            .allowMainThreadQueries()
            .build()

        db.query(SimpleSQLiteQuery("SELECT COUNT(*) FROM health_sample")).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(3, c.getInt(0))
        }

        db.close()
    }

    /**
     * 按 **Room 导出的 `11.json`** 造一个**真的 v11 库**。
     *
     * ⚠ 关键三件事（少一件 Room 就不会按预期走迁移）：
     * ① 按 `createSql` 建**全部表 + 全部索引**；
     * ② 写 `room_master_table` 的 **v11 身份哈希**（Room 靠它判断「这不是预置库」）；
     * ③ `user_version = 11`（Room 靠它决定**要不要跑迁移**）。
     */
    private fun createV11Database(sampleCount: Int = 0) = createDatabaseAt(SCHEMA_VERSION, sampleCount)

    /** 按**任意**导出 schema 版本造一个真库（v13 迁移测试复用同一套建库逻辑）。 */
    private fun createDatabaseAt(version: Int, sampleCount: Int = 0) {
        dbFile.parentFile?.mkdirs()
        dbFile.delete()

        val schema = readSchemaAsset(version)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(version) {
                        override fun onCreate(db: SupportSQLiteDatabase) = Unit
                        override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.use { db ->
            val entities = schema.getJSONObject("database").getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val tableName = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", tableName))
                val indices = entity.getJSONArray("indices")
                for (j in 0 until indices.length()) {
                    val index = indices.getJSONObject(j)
                    db.execSQL(index.getString("createSql").replace("\${TABLE_NAME}", tableName))
                }
            }
            // ② 写 room_master_table（Room 的固定 id = 42）
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `room_master_table` " +
                    "(`id` INTEGER PRIMARY KEY, `identity_hash` TEXT)",
            )
            db.execSQL(
                "INSERT OR REPLACE INTO `room_master_table` (`id`, `identity_hash`) VALUES (42, ?)",
                arrayOf(schema.getJSONObject("database").getString("identityHash")),
            )
            // ③ user_version 由 helper 的版本号设置（SCHEMA_VERSION = 11）
            //   ⚠ 每行的**窗口起点必须不同** ⇒ v11 的**旧**唯一索引
            //   `(capability, sourceId, windowStartMs)` 才会放行（它本来就是全局唯一的）
            repeat(sampleCount) { i ->
                val windowStart = 1000L + i * WINDOW_MS
                db.execSQL(
                    "INSERT INTO health_sample (tripId, capability, timestamp, value, sourceId, sourceName, " +
                        "windowStartMs, windowEndMs, minValue, maxValue, sampleCount) " +
                        "VALUES (NULL,'HEART_RATE',$windowStart,70.0,'S1','手表'," +
                        "$windowStart,${windowStart + 1800000},60.0,80.0,10)",
                )
            }
        }
        helper.close()
    }

    /** 读 Room 导出的 schema JSON（挂在 test assets 上，与 androidTest 同一套）。 */
    private fun readSchemaAsset(version: Int): JSONObject {
        val path = "$SCHEMA_DIR/$version.json"
        val text = context.assets.open(path).bufferedReader().use { it.readText() }
        return JSONObject(text)
    }

    /**
     * ⚠⚠ **迁移后：行程行与常态行可以共存**（这才是 D-147 的核心）。
     *
     * ⚠ **旧索引**（`capability, sourceId, windowStartMs`）是**全局**的
     *   ⇒ 同一时刻同一指标的**行程行与常态行互相撞键** ⇒ 常态那半小时被**静默丢弃**。
     * ⚠ **新索引**（`tripId, capability, sourceId, windowStartMs`）带归属域
     *   ⇒ 两个域**互不撞键** ⇒ 两行都能落进去。
     */
    @Test
    fun `迁移11到12_行程行与常态行不再互相撞键`() = runBlocking {
        createV11Database()

        // ⚠ 用 **Room 自己**打开 ⇒ 触发 onUpgrade ⇒ 跑 MIGRATION_11_12
        val db = Room.databaseBuilder(context, GhDatabase::class.java, DB_NAME)
            .addMigrations(*migrationsFrom(11))
            .allowMainThreadQueries()
            .build()

        db.tripDao().insert(
            TripEntity(
                id = "t1",
                name = "行程 t1",
                note = null,
                plannedRouteId = null,
                startTime = 1_000,
                endTime = 2_000,
                durationSec = 10,
                movingDurationSec = 10,
                pausedDurationSec = 0,
                distanceM = 100.0,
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
                status = "FINISHED",
                createdAt = 1_000,
                walkType = "NORMAL",
            ),
        )

        // ⚠ 同一时刻、同一能力、同一来源：一条挂行程、一条是常态 ⇒ **两行都要落进去**
        val dao = db.healthSampleDao()
        assertTrue("行程行必须落得进去", dao.insertWindowRowIfAbsent(windowRow(tripId = "t1")))
        assertTrue("常态行必须也落得进去（旧索引下这行会被撞键丢掉）", dao.insertWindowRowIfAbsent(windowRow(tripId = null)))

        db.query(SimpleSQLiteQuery("SELECT COUNT(*) FROM health_sample")).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("两个域各一行，谁都不该挡谁", 2, c.getInt(0))
        }

        db.close()
    }

    /** 一条窗口行（`windowStartMs` 固定 ⇒ 便于构造「同窗口不同域」）。 */
    private fun windowRow(tripId: String?) = HealthSampleEntity(
        tripId = tripId,
        capability = "HEART_RATE",
        timestamp = 1000,
        value = 70.0,
        sourceId = "S1",
        sourceName = "手表",
        windowStartMs = 1000,
        windowEndMs = 1000 + WINDOW_MS,
        minValue = 60.0,
        maxValue = 80.0,
        sampleCount = 10,
    )

    /**
     * **MIGRATION_12_13：`recording_state` 补汇总极值四列**（审查修复）。
     *
     * ⚠ 这四个值此前**不进快照** ⇒ 崩溃恢复后只覆盖「恢复之后」那段，而 `distanceM`
     *   是全程值 ⇒ 「最高海拔 < 平均海拔」这类自相矛盾的数据会真实出现。
     *
     * 本用例钉死三件事：
     * ① 迁移后新列**存在且可空**（极值）/ `pointCount` 有 `DEFAULT -1`（= 老快照「未知」）；
     * ② **既有数据不丢**（`user_version` 从 12 升到 13 后原有行仍在、原字段值不变）；
     * ③ 老行的新列为 NULL / -1（**不是 0** —— 0 是「测到 0 米」的意思，会被当真值）。
     */
    @Test
    fun `迁移12到13_补汇总极值四列且老数据不丢`() {
        createDatabaseAt(12)

        // 造一行 v12 的 recording_state（v12 的快照还没有那四列）
        dbFile.let { }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(12) {
                        override fun onCreate(db: SupportSQLiteDatabase) = Unit
                        override fun onUpgrade(db: SupportSQLiteDatabase, o: Int, n: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.use { raw ->
            raw.execSQL(
                "INSERT INTO recording_state (id, tripId, status, startedAt, lastPausedAt, " +
                    "accumulatedPausedMs, currentSegment, distanceM, ascentAccumM, descentAccumM, " +
                    "lastDistanceMarkM, lastAscentMarkM, lastDescentMarkM, stepAtStart, stepSourceUsed, " +
                    "hasBarometer, altitudeRefM, pressureRefHpa, statAnchorM, markAnchorM, " +
                    "movingSecBySegmentJson, blindContextJson, blindSpokenMarksJson, updatedAt) " +
                    "VALUES (1,'trip-1','RECORDING',1000,NULL,0,0,1234.5,88.0,77.0,0,0,0,-1," +
                    "'SENSOR_COUNTER',0,NULL,NULL,NULL,NULL,'{}',NULL,NULL,2000)",
            )
        }
        helper.close()

        val db = Room.databaseBuilder(context, GhDatabase::class.java, DB_NAME)
            .addMigrations(*migrationsFrom(12))
            .allowMainThreadQueries()
            .build()

        db.query(
            SimpleSQLiteQuery(
                "SELECT distanceM, maxAltitudeM, minAltitudeM, maxSpeedMps, pointCount " +
                    "FROM recording_state WHERE id = 1",
            ),
        ).use { c ->
            assertTrue("迁移后原有行必须还在", c.moveToFirst())
            // ① 既有数据不丢
            assertEquals(1234.5, c.getDouble(0), 1e-9)
            // ② 新列对**老行**是 NULL / -1（未知），**不是 0**
            assertTrue("maxAltitudeM 老行必须为 NULL（不冒充 0 米）", c.isNull(1))
            assertTrue("minAltitudeM 老行必须为 NULL", c.isNull(2))
            assertTrue("maxSpeedMps 老行必须为 NULL", c.isNull(3))
            assertEquals("pointCount 老行必须是 -1（未知），不是 0", -1, c.getInt(4))
        }
        db.close()
    }

    /**
     * 从 [from] 到**当前** [GhDatabase] 版本所需的全部迁移。
     *
     * ⚠ 审查修复：本测试原先把 `.addMigrations(MIGRATION_11_12)` 写死 ⇒ 数据库版本升到 v13
     *   之后，Room 找不到 12→13 的迁移 ⇒ 三条用例全部失败（「迁移路径不完整」）。
     *   改成「按起始版本自动取后续所有迁移」⇒ 以后再加迁移本测试无需改动。
     */
    private fun migrationsFrom(from: Int): Array<androidx.room.migration.Migration> =
        MIGRATIONS.filter { it.startVersion >= from }.toTypedArray()

    private companion object {
        const val DB_NAME = "migration-test.db"
        const val SCHEMA_VERSION = 11
        const val SCHEMA_DIR = "com.gohiking.core.database.GhDatabase"

        /** 窗口长度（30 分钟）。 */
        const val WINDOW_MS = 1_800_000L
    }
}
