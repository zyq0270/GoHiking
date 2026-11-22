package com.gohiking.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.TripEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `health_sample` 的 **DAO 层**插桩测试（真机 / 模拟器跑 `connectedAndroidTest`）。
 *
 * 覆盖两件 A2 关心的事：
 * 1. **按来源分组统计不混算**（PRD `F-WEAR-25`）：两个来源的心率 ⇒ 两组，avg 各自独立；
 * 2. **常态采集样本**（`tripId IS NULL`）：写得了、**删行程动不了它**、行程样本仍被级联删除
 *    （可空列不参与外键检查）。
 */
@RunWith(AndroidJUnit4::class)
class HealthSampleDaoTest {

    private lateinit var db: GhDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GhDatabase::class.java,
        ).allowMainThreadQueries().build()
        runBlocking {
            db.tripDao().insert(trip("t1"))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** ① 按来源分组统计：两个来源的心率 ⇒ **两组**，avg/max/min 各自独立（**不混算**）。 */
    @Test
    fun summaryBySource_doesNotMixSources() = runBlocking {
        val dao = db.healthSampleDao()
        dao.insertAll(
            listOf(
                sample("t1", "HEART_RATE", 1_000, 60.0, "PHONE_SENSOR|phone||heart-rate", "本机心率"),
                sample("t1", "HEART_RATE", 2_000, 80.0, "WEARABLE|jring|ring-1|heart-rate", "指环 3 Pro"),
                sample("t1", "HEART_RATE", 3_000, 90.0, "WEARABLE|jring|ring-1|heart-rate", "指环 3 Pro"),
            ),
        )

        val rows = dao.summaryBySource("t1")
        assertEquals(2, rows.size)

        val phone = rows.first { it.sourceId == "PHONE_SENSOR|phone||heart-rate" }
        assertEquals("HEART_RATE", phone.capability)
        assertEquals(60.0, requireNotNull(phone.avg), 0.001)
        assertEquals(1, phone.cnt)

        val device = rows.first { it.sourceId == "WEARABLE|jring|ring-1|heart-rate" }
        assertEquals("指环 3 Pro", device.sourceName)
        // 设备源的 avg = (80 + 90) / 2 = 85（**没有**把手机的 60 混进来）
        assertEquals(85.0, requireNotNull(device.avg), 0.001)
        assertEquals(90.0, requireNotNull(device.max), 0.001)
        assertEquals(80.0, requireNotNull(device.min), 0.001)
        assertEquals(2, device.cnt)
        assertEquals(3_000L, requireNotNull(device.lastAtMs))
    }

    /** ② 常态采集样本（`tripId IS NULL`）：能写入、能按时间范围查。 */
    @Test
    fun ambientSample_isWritableAndQueryableByTimeRange() = runBlocking {
        val dao = db.healthSampleDao()
        dao.insert(sample(null, "HEART_RATE", 5_000, 72.0, "WEARABLE|jring|ring-1|heart-rate", "指环 3 Pro"))

        val inRange = dao.ambientBetween(4_000, 6_000)
        assertEquals(1, inRange.size)
        assertNull(inRange.single().tripId)

        // 范围之外 ⇒ 查不到
        assertEquals(0, dao.ambientBetween(6_001, 8_000).size)

        // 分组统计也覆盖常态样本
        val summary = dao.ambientSummaryBySource(0, 10_000)
        assertEquals(1, summary.size)
        assertEquals("WEARABLE|jring|ring-1|heart-rate", summary.single().sourceId)
    }

    /** ③ **删行程不动常态样本**；行程样本仍被级联删除。 */
    @Test
    fun deleteTrip_keepsAmbientSamplesButCascadesTripSamples() = runBlocking {
        val dao = db.healthSampleDao()
        dao.insert(sample("t1", "SPO2", 1_000, 97.0))
        dao.insert(sample(null, "HEART_RATE", 2_000, 72.0))

        db.tripDao().deleteById("t1")

        val left = dao.observeAmbient().first()
        assertEquals(1, left.size)
        assertNull("常态样本不该被删行程带走", left.single().tripId)
        assertEquals("HEART_RATE", left.single().capability)
    }

    /**
     * ④ 审查修复：SPC-6-02 —— **原始行不参与聚合**（avg/max/min 不与窗口行混算）。
     *
     * ⚠ 原始行与窗口行混算 ⇒ 出来的平均值**用户从没测过**（伪数据）
     *   ⇒ 与 PRD `F-WEAR-42` ③「导出与记录详情统计**同一口径**（都读聚合行）」对齐。
     */
    @Test
    fun aggregateQueries_ignoreRawRows() = runBlocking {
        val dao = db.healthSampleDao()
        // ⚠ 一条**原始行**（窗口列全空）+ 一条**窗口行**（值不同 ⇒ 混算就能看出来）
        dao.insert(rawSample("t1", "HEART_RATE", 1_000, 10.0))
        dao.insert(sample("t1", "HEART_RATE", 1_000, 80.0))

        val rows = dao.summaryBySource("t1")
        assertEquals(1, rows.size)
        assertEquals("只有窗口行参与统计", 1, rows.single().cnt)
        assertEquals(80.0, requireNotNull(rows.single().avg), 0.001)
    }

    private fun trip(id: String) = TripEntity(
        id = id,
        name = "行程 $id",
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
    )

    private fun sample(
        tripId: String?,
        capability: String,
        timestamp: Long,
        value: Double,
        sourceId: String = "WEARABLE|jring|ring-1|heart-rate",
        sourceName: String? = "指环 3 Pro",
    ) = HealthSampleEntity(
        id = 0,
        tripId = tripId,
        capability = capability,
        timestamp = timestamp,
        value = value,
        sourceId = sourceId,
        sourceName = sourceName,
        // ⚠ 审查修复：SPC-6-02 聚合查询**只读窗口行**（`windowStartMs IS NOT NULL`）
        //   ⇒ 这里造的是**窗口行**（生产落库形状：PRD `F-WEAR-42`「落库只存聚合行」）。
        windowStartMs = timestamp,
        windowEndMs = timestamp + 60_000,
        minValue = value,
        maxValue = value,
        sampleCount = 1,
    )

    /**
     * 一条**原始行**（老版本落下的：窗口五列全空）。
     *
     * ⚠ 审查修复：SPC-6-02 ⇒ 原始行**不参与聚合**（avg/max/min 不与窗口行混算）。
     */
    private fun rawSample(
        tripId: String?,
        capability: String,
        timestamp: Long,
        value: Double,
        sourceId: String = "WEARABLE|jring|ring-1|heart-rate",
        sourceName: String? = "指环 3 Pro",
    ) = HealthSampleEntity(
        id = 0,
        tripId = tripId,
        capability = capability,
        timestamp = timestamp,
        value = value,
        sourceId = sourceId,
        sourceName = sourceName,
    )
}
