package com.gohiking.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.PlannedLegEntity
import com.gohiking.core.database.entity.PlannedRouteEntity
import com.gohiking.core.database.entity.PlannedWaypointEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 计划详情编辑的真实 Room 事务：legs/waypoints 一起替换，失败整体回滚，关联只认 legId。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlannedRouteDaoReplaceWaypointsTest {

    private lateinit var db: GhDatabase
    private lateinit var dao: PlannedRouteDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            GhDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = db.plannedRouteDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `原子替换主表 legs 和 waypoints 且旧级联数据不残留`() = runBlocking {
        val oldOut = leg("old-out", "OUTBOUND")
        val oldReturn = leg("old-return", "RETURN")
        dao.saveWithLegs(route(), listOf(oldOut, oldReturn))
        dao.insertWaypoints(
            listOf(
                waypoint("old-wp-out", oldOut.id, 0, 30.1),
                waypoint("old-wp-return", oldReturn.id, 0, 30.2),
            ),
        )
        val newOut = leg("new-out", "OUTBOUND", 2_000.0)
        val newReturn = leg("new-return", "RETURN", 1_800.0)
        val newWaypoints = listOf(
            waypoint("new-wp-out", newOut.id, 0, 31.1),
            waypoint("new-wp-return", newReturn.id, 0, 31.2),
        )

        dao.replaceLegsWaypointsAndSave(
            route().copy(totalDistanceM = 3_800.0, totalAscentM = 120.0),
            listOf(newOut, newReturn),
            newWaypoints,
        )

        val saved = requireNotNull(dao.withLegs("route-1"))
        assertEquals(3_800.0, saved.route.totalDistanceM, 0.0)
        assertEquals(120.0, requireNotNull(saved.route.totalAscentM), 0.0)
        assertEquals(setOf(newOut.id, newReturn.id), saved.legs.map { it.id }.toSet())
        assertEquals(newWaypoints.toSet(), dao.waypointsOfLegs(saved.legs.map { it.id }).toSet())
        assertTrue("旧 leg 上的级联途经点不应残留", dao.waypointsOfLegs(listOf(oldOut.id, oldReturn.id)).isEmpty())
    }

    @Test
    fun `途经点外键失败时整个替换回滚到旧路线`() = runBlocking {
        val oldOut = leg("old-out", "OUTBOUND")
        dao.saveWithLegs(route(), listOf(oldOut))
        val oldWaypoint = waypoint("old-wp", oldOut.id, 0, 30.1)
        dao.insertWaypoints(listOf(oldWaypoint))
        val newOut = leg("new-out", "OUTBOUND", 2_000.0)
        var failed = false

        try {
            dao.replaceLegsWaypointsAndSave(
                route().copy(totalDistanceM = 2_000.0),
                listOf(newOut),
                listOf(waypoint("bad-wp", "missing-leg", 0, 31.1)),
            )
        } catch (_: Exception) {
            failed = true
        }

        assertTrue("外键失败必须向上抛出", failed)
        val saved = requireNotNull(dao.withLegs("route-1"))
        assertEquals(route(), saved.route)
        assertEquals(listOf(oldOut), saved.legs)
        assertEquals(listOf(oldWaypoint), dao.waypointsOfLegs(listOf(oldOut.id)))
        assertTrue("失败事务不得留下新 leg", saved.legs.none { it.id == newOut.id })
    }

    @Test
    fun `重复 legType 的途经点严格按 legId 挂载`() = runBlocking {
        dao.insert(route())
        val outA = leg("out-a", "OUTBOUND")
        val outB = leg("out-b", "OUTBOUND")
        val returnLeg = leg("return", "RETURN")
        dao.insertLegs(listOf(outA, outB, returnLeg))
        dao.insertWaypoints(
            listOf(
                waypoint("wp-a", outA.id, 0, 30.1, "A"),
                waypoint("wp-b", outB.id, 0, 30.2, "B"),
                waypoint("wp-return", returnLeg.id, 0, 30.3, "R"),
            ),
        )

        val newOutA = leg("new-out-a", "OUTBOUND", 2_000.0)
        val newOutB = leg("new-out-b", "OUTBOUND", 2_100.0)
        val newReturn = leg("new-return", "RETURN", 1_900.0)
        dao.replaceLegsWaypointsAndSave(
            route(),
            listOf(newOutA, newOutB, newReturn),
            listOf(
                waypoint("new-wp-a", newOutA.id, 0, 31.1, "A"),
                waypoint("new-wp-b", newOutB.id, 0, 31.2, "B"),
                waypoint("new-wp-return", newReturn.id, 0, 31.3, "R"),
            ),
        )

        assertEquals("A", dao.waypointsOfLegs(listOf(newOutA.id)).single().name)
        assertEquals("B", dao.waypointsOfLegs(listOf(newOutB.id)).single().name)
        assertEquals("R", dao.waypointsOfLegs(listOf(newReturn.id)).single().name)
        assertEquals(newOutA.id, dao.waypointsOfLegs(listOf(newOutA.id, newOutB.id)).single { it.name == "A" }.legId)
        assertEquals(newOutB.id, dao.waypointsOfLegs(listOf(newOutA.id, newOutB.id)).single { it.name == "B" }.legId)
        assertTrue(dao.waypointsOfLegs(listOf(outA.id, outB.id, returnLeg.id)).isEmpty())
    }

    private fun route() = PlannedRouteEntity(
        id = "route-1",
        name = "事务测试",
        note = null,
        source = "MANUAL",
        createdAt = 1L,
        totalDistanceM = 1_000.0,
        totalAscentM = null,
        totalDescentM = null,
    )

    private fun leg(id: String, legType: String, distanceM: Double = 1_000.0) = PlannedLegEntity(
        id = id,
        plannedRouteId = "route-1",
        legType = legType,
        distanceM = distanceM,
        ascentM = null,
        descentM = null,
        estimatedMin = 20,
        difficulty = null,
        polylineJson = "[[30.0,120.0],[30.1,120.1]]",
    )

    private fun waypoint(
        id: String,
        legId: String,
        orderIndex: Int,
        latitude: Double,
        name: String? = null,
    ) = PlannedWaypointEntity(
        id = id,
        legId = legId,
        orderIndex = orderIndex,
        latitude = latitude,
        longitude = 120.0,
        name = name,
        source = "MANUAL",
    )
}
