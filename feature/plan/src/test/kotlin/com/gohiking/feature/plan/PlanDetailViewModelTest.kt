package com.gohiking.feature.plan

import com.amap.api.maps.model.LatLng
import com.gohiking.core.common.geo.PolylineJson
import com.gohiking.core.common.result.GhResult
import com.gohiking.core.database.dao.PlannedRouteDao
import com.gohiking.core.database.entity.PlannedLegEntity
import com.gohiking.core.database.entity.PlannedRouteEntity
import com.gohiking.core.database.entity.PlannedRouteWithLegs
import com.gohiking.core.database.entity.PlannedWaypointEntity
import com.gohiking.core.map.route.PlannedPath
import com.gohiking.core.model.LatLngValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlanDetailViewModelTest {

    private lateinit var dispatcher: TestDispatcher

    @Before
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `加载恢复途经点_保存按当前端点重规划并完整重挂 legs`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao()
        val start = LatLng(30.0, 120.0)
        val waypoint = LatLng(30.1, 120.1)
        val end = LatLng(30.2, 120.2)
        val outLeg = leg("out-old", "OUTBOUND", listOf(start, waypoint, end))
        val retLeg = leg("ret-old", "RETURN", listOf(end, waypoint, start))
        dao.saveWithLegs(route(), listOf(outLeg, retLeg))
        dao.insertWaypoints(
            listOf(
                waypoint("wp-out", outLeg.id, 0, waypoint, "途经点"),
                waypoint("wp-ret", retLeg.id, 0, waypoint, "返程点"),
            ),
        )
        val requests = mutableListOf<Pair<LatLng, LatLng>>()
        val viewModel = viewModel(dao) { from, to ->
            requests += from to to
            listOf(path(from, to))
        }
        advanceUntilIdle()

        assertEquals(
            listOf(waypoint.latitude to waypoint.longitude),
            viewModel.state.value.waypoints.map { it.latitude to it.longitude },
        )

        val newStart = LatLng(30.01, 120.01)
        val newEnd = LatLng(30.21, 120.21)
        val added = LatLng(30.11, 120.11)
        viewModel.moveStart(newStart)
        viewModel.moveEnd(newEnd)
        viewModel.addWaypoint(added)
        viewModel.save()
        advanceUntilIdle()

        assertFalse(viewModel.state.value.dirty)
        val savedOut = dao.legs.single { it.legType == "OUTBOUND" }
        val savedRet = dao.legs.single { it.legType == "RETURN" }
        assertEquals(newStart.latitude to newStart.longitude, endpoints(savedOut).first)
        assertEquals(newEnd.latitude to newEnd.longitude, endpoints(savedOut).second)
        assertEquals(newEnd.latitude to newEnd.longitude, endpoints(savedRet).first)
        assertEquals(newStart.latitude to newStart.longitude, endpoints(savedRet).second)
        assertEquals(3, requests.size)
        assertEquals(
            listOf(waypoint.latitude to waypoint.longitude, added.latitude to added.longitude),
            dao.waypoints.filter { it.legId == savedOut.id }.sortedBy { it.orderIndex }
                .map { it.latitude to it.longitude },
        )
        assertEquals("途经点", dao.waypoints.single { it.legId == savedOut.id && it.orderIndex == 0 }.name)
        assertEquals(savedRet.id, dao.waypoints.single { it.name == "返程点" }.legId)

        val reloaded = viewModel(dao) { from, to -> listOf(path(from, to)) }
        advanceUntilIdle()
        assertEquals(
            newStart.latitude to newStart.longitude,
            reloaded.state.value.start?.latitude to reloaded.state.value.start?.longitude,
        )
        assertEquals(
            newEnd.latitude to newEnd.longitude,
            reloaded.state.value.end?.latitude to reloaded.state.value.end?.longitude,
        )
        assertEquals(2, reloaded.state.value.waypoints.size)
    }

    @Test
    fun `端点编辑后保存规划失败时保留旧库且不标记保存成功`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao()
        val start = LatLng(30.0, 120.0)
        val end = LatLng(30.2, 120.2)
        val oldLeg = leg("out-old", "OUTBOUND", listOf(start, end))
        dao.saveWithLegs(route(), listOf(oldLeg))
        val viewModel = viewModel(dao) { _, _ -> emptyList() }
        advanceUntilIdle()

        viewModel.moveStart(LatLng(31.0, 121.0))
        viewModel.save()
        advanceUntilIdle()

        assertEquals(oldLeg, dao.legs.single())
        assertTrue(viewModel.state.value.dirty)
        assertTrue(viewModel.state.value.planFailed)
        assertFalse(viewModel.state.value.saveFailed)
        assertFalse(viewModel.state.value.saving)
        assertFalse(viewModel.state.value.planning)
    }

    @Test
    fun `数据库保存失败时 dirty 保留且暴露 saveFailed`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao().apply { failSave = true }
        val start = LatLng(30.0, 120.0)
        val end = LatLng(30.2, 120.2)
        val oldLeg = leg("out-old", "OUTBOUND", listOf(start, end))
        dao.saveWithLegs(route(), listOf(oldLeg))
        val viewModel = viewModel(dao) { from, to -> listOf(path(from, to)) }
        advanceUntilIdle()

        viewModel.moveEnd(LatLng(30.3, 120.3))
        viewModel.save()
        advanceUntilIdle()

        assertEquals(oldLeg, dao.legs.single())
        assertTrue(viewModel.state.value.dirty)
        assertTrue(viewModel.state.value.saveFailed)
        assertFalse(viewModel.state.value.saving)
    }

    @Test
    fun `保存协程取消不吞掉取消也不落库`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao()
        val start = LatLng(30.0, 120.0)
        val end = LatLng(30.2, 120.2)
        val oldLeg = leg("out-old", "OUTBOUND", listOf(start, end))
        dao.saveWithLegs(route(), listOf(oldLeg))
        val viewModel = viewModel(dao) { _, _ -> throw CancellationException("cancelled") }
        advanceUntilIdle()

        viewModel.moveStart(LatLng(31.0, 121.0))
        viewModel.save()
        advanceUntilIdle()

        assertEquals(oldLeg, dao.legs.single())
        assertTrue(viewModel.state.value.dirty)
        assertFalse(viewModel.state.value.saveFailed)
        assertFalse(viewModel.state.value.saving)
        assertFalse(viewModel.state.value.planning)
    }

    @Test
    fun `保存保留详情未编辑的重复 legType 及其 waypoints`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao()
        val start = LatLng(30.0, 120.0)
        val end = LatLng(30.2, 120.2)
        val out = leg("out-old", "OUTBOUND", listOf(start, end))
        val extraOut = leg("out-extra", "OUTBOUND", listOf(start, end))
        val extraWaypoint = waypoint("wp-extra", extraOut.id, 0, LatLng(30.1, 120.1), "额外段")
        dao.saveWithLegs(route(), listOf(out, extraOut))
        dao.insertWaypoints(listOf(extraWaypoint))
        val viewModel = viewModel(dao) { from, to -> listOf(path(from, to)) }
        advanceUntilIdle()

        viewModel.addWaypoint(LatLng(30.11, 120.11))
        viewModel.save()
        advanceUntilIdle()

        assertEquals(extraOut, dao.legs.single { it.id == extraOut.id })
        assertEquals(extraWaypoint, dao.waypoints.single { it.id == extraWaypoint.id })
        val savedOut = dao.legs.single { it.legType == "OUTBOUND" && it.id != extraOut.id }
        assertEquals(savedOut.id, dao.waypoints.single { it.id != extraWaypoint.id }.legId)
        val reloaded = viewModel(dao) { from, to -> listOf(path(from, to)) }
        advanceUntilIdle()
        assertEquals(1, reloaded.state.value.waypoints.size)
    }

    @Test
    fun `先重规划去程再保存时原路返回跟随新折线`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao()
        val start = LatLng(30.0, 120.0)
        val end = LatLng(30.2, 120.2)
        val out = leg("out-old", "OUTBOUND", listOf(start, end))
        val ret = leg("ret-old", "RETURN", listOf(end, start))
        dao.saveWithLegs(route(), listOf(out, ret))
        val viewModel = viewModel(dao) { from, to -> listOf(path(from, to)) }
        advanceUntilIdle()

        viewModel.replanOutbound()
        advanceUntilIdle()
        viewModel.save()
        advanceUntilIdle()

        val savedOut = dao.legs.single { it.legType == "OUTBOUND" }
        val savedRet = dao.legs.single { it.legType == "RETURN" }
        assertEquals(
            PolylineJson.decode(savedOut.polylineJson).reversed(),
            PolylineJson.decode(savedRet.polylineJson),
        )
        assertFalse(viewModel.state.value.dirty)
    }

    @Test
    fun `保存中重复点击不会发起第二次规划`() = runTest(dispatcher) {
        val dao = FakePlannedRouteDao()
        val start = LatLng(30.0, 120.0)
        val end = LatLng(30.2, 120.2)
        dao.saveWithLegs(route(), listOf(leg("out-old", "OUTBOUND", listOf(start, end))))
        var calls = 0
        val viewModel = viewModel(dao) { from, to ->
            calls++
            kotlinx.coroutines.delay(1_000)
            listOf(path(from, to))
        }
        advanceUntilIdle()

        viewModel.moveStart(LatLng(31.0, 121.0))
        viewModel.save()
        viewModel.save()
        runCurrent()

        assertEquals(1, calls)
        assertTrue(viewModel.state.value.saving)
        advanceUntilIdle()
        assertFalse(viewModel.state.value.dirty)
    }

    private fun viewModel(
        dao: FakePlannedRouteDao,
        walkRoutes: suspend (LatLng, LatLng) -> List<PlannedPath>,
    ) = PlanDetailViewModel(
        routeId = "route-1",
        routeDao = dao,
        walkRoutes = walkRoutes,
        queryElevation = { points -> GhResult.Ok(points.map { 100.0 }) },
    )

    private fun route() = PlannedRouteEntity(
        id = "route-1",
        name = "测试路线",
        note = null,
        source = "AUTO",
        createdAt = 1L,
        totalDistanceM = 1_000.0,
        totalAscentM = null,
        totalDescentM = null,
    )

    private fun leg(id: String, type: String, points: List<LatLng>) = PlannedLegEntity(
        id = id,
        plannedRouteId = "route-1",
        legType = type,
        distanceM = 1_000.0,
        ascentM = null,
        descentM = null,
        estimatedMin = 20,
        difficulty = null,
        polylineJson = PolylineJson.encode(points.map { LatLngValue(it.latitude, it.longitude) }),
    )

    private fun waypoint(
        id: String,
        legId: String,
        order: Int,
        point: LatLng,
        name: String? = null,
    ) = PlannedWaypointEntity(
        id = id,
        legId = legId,
        orderIndex = order,
        latitude = point.latitude,
        longitude = point.longitude,
        name = name,
        source = "MANUAL",
    )

    private fun path(from: LatLng, to: LatLng) = PlannedPath(
        distanceM = 500f,
        durationS = 600L,
        points = listOf(from, LatLng((from.latitude + to.latitude) / 2, (from.longitude + to.longitude) / 2), to),
    )

    private fun endpoints(leg: PlannedLegEntity): Pair<Pair<Double, Double>, Pair<Double, Double>> {
        val points = PolylineJson.decode(leg.polylineJson)
        return (points.first().latitude to points.first().longitude) to
            (points.last().latitude to points.last().longitude)
    }
}

private class FakePlannedRouteDao : PlannedRouteDao {
    var route: PlannedRouteEntity? = null
    var legs: List<PlannedLegEntity> = emptyList()
    var waypoints: List<PlannedWaypointEntity> = emptyList()
    var failSave: Boolean = false

    override suspend fun insert(route: PlannedRouteEntity) {
        this.route = route
    }

    override suspend fun insertLegs(legs: List<PlannedLegEntity>) {
        this.legs = this.legs + legs
    }

    override fun observeAllWithLegs(): Flow<List<PlannedRouteWithLegs>> = flowOf(listOfNotNull(withAll()))

    override suspend fun withLegs(id: String): PlannedRouteWithLegs? =
        route?.takeIf { it.id == id }?.let { PlannedRouteWithLegs(it, legs.filter { leg -> leg.plannedRouteId == id }) }

    override suspend fun allWithLegs(): List<PlannedRouteWithLegs> = listOfNotNull(withAll())

    override suspend fun update(route: PlannedRouteEntity) {
        this.route = route
    }

    override suspend fun deleteLegsOf(routeId: String) {
        val deletedIds = legs.filter { it.plannedRouteId == routeId }.map { it.id }.toSet()
        legs = legs.filter { it.plannedRouteId != routeId }
        waypoints = waypoints.filterNot { it.legId in deletedIds }
    }

    override suspend fun deleteById(id: String) {
        deleteLegsOf(id)
        if (route?.id == id) route = null
    }

    override suspend fun polylineOf(legId: String): String? = legs.firstOrNull { it.id == legId }?.polylineJson

    override suspend fun allIds(): List<String> = listOfNotNull(route?.id)

    override suspend fun insertWaypoints(items: List<PlannedWaypointEntity>) {
        waypoints = waypoints + items
    }

    override suspend fun waypointsOfLegs(legIds: List<String>): List<PlannedWaypointEntity> =
        waypoints.filter { it.legId in legIds }
            .sortedWith(compareBy<PlannedWaypointEntity> { it.orderIndex }.thenBy { it.id })

    override suspend fun replaceLegsWaypointsAndSave(
        route: PlannedRouteEntity,
        legs: List<PlannedLegEntity>,
        waypoints: List<PlannedWaypointEntity>,
    ) {
        if (failSave) error("database failure")
        deleteLegsOf(route.id)
        update(route)
        insertLegs(legs)
        if (waypoints.isNotEmpty()) insertWaypoints(waypoints)
    }

    private fun withAll(): PlannedRouteWithLegs? =
        route?.let { PlannedRouteWithLegs(it, legs.filter { leg -> leg.plannedRouteId == it.id }) }
}
