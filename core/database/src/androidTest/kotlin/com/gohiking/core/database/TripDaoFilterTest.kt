package com.gohiking.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.AndroidJUnit4
import com.gohiking.core.database.entity.TripEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TripDao 按记录类型筛选（盲步 F-BLIND-18，验收项 A-8）。
 *
 * 需要仪器化环境（Room 真实 SQLite）。
 */
@RunWith(AndroidJUnit4::class)
class TripDaoFilterTest {

    private lateinit var db: GhDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GhDatabase::class.java,
        ).allowMainThreadQueries().build()
        runBlocking {
            db.tripDao().insert(trip("n1", "NORMAL", 1_000L))
            db.tripDao().insert(trip("n2", "NORMAL", 2_000L))
            db.tripDao().insert(trip("n3", "NORMAL", 3_000L))
            db.tripDao().insert(trip("b1", "BLIND", 4_000L))
            db.tripDao().insert(trip("b2", "BLIND", 5_000L))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun trip(id: String, walkType: String, start: Long) = TripEntity(
        id = id,
        name = "行程 $id",
        note = null,
        plannedRouteId = null,
        startTime = start,
        endTime = start + 1000,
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
        createdAt = start,
        walkType = walkType,
    )

    @Test
    fun 按类型筛选_只返回盲步记录且按开始时间倒序() = runBlocking {
        val list = db.tripDao().observeFinishedByType("BLIND").first()
        assertEquals(2, list.size)
        assertEquals(listOf("b2", "b1"), list.map { it.id })
    }

    @Test
    fun 按类型筛选_全部返回5条() = runBlocking {
        val list = db.tripDao().observeFinishedByType(null).first()
        assertEquals(5, list.size)
    }

    @Test
    fun 汇总统计与列表同口径() = runBlocking {
        val blindTrips = db.tripDao().observeFinishedByType("BLIND").first()
        val summary = db.tripDao().observeSummaryByType("BLIND").first()
        // 列表条数与汇总统计的条数必须一致（A-8）
        assertEquals(blindTrips.size, summary.c)
        assertEquals(blindTrips.sumOf { it.distanceM }, summary.d, 0.001)
    }
}
