package com.gohiking.core.data.io

import com.gohiking.core.location.crs.CoordinateConverter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannedRouteImportTest {
    private fun envelope(crs: String? = "WGS-84") = PlannedRouteEnvelope(
        crs = crs,
        plannedRoute = PlannedRouteJson(
            id = "route-1",
            legs = listOf(
                PlannedLegJson(
                    legType = "OUTBOUND",
                    polyline = listOf(listOf(39.9, 116.4)),
                    waypoints = listOf(WaypointJson(order = 0, lat = 39.91, lng = 116.41)),
                ),
                PlannedLegJson(
                    legType = "OUTBOUND",
                    polyline = listOf(listOf(39.92, 116.42)),
                    waypoints = listOf(WaypointJson(order = 0, lat = 39.93, lng = 116.43)),
                ),
            ),
        ),
    )

    @Test
    fun `WGS84 route coordinates and waypoints convert to GCJ02`() {
        val bundle = ImportEngine(FakeSink()).toRouteBundle(envelope())
        val expectedLine = CoordinateConverter.wgs84ToGcj02(39.9, 116.4)
        val line = IoCodecs.decodePolyline(bundle.legs.first().polylineJson).first()
        assertEquals(expectedLine.first, line.first, 1e-7)
        assertEquals(expectedLine.second, line.second, 1e-7)
        val expectedWaypoint = CoordinateConverter.wgs84ToGcj02(39.91, 116.41)
        assertEquals(expectedWaypoint.first, bundle.waypoints.first().latitude, 1e-7)
        assertEquals(expectedWaypoint.second, bundle.waypoints.first().longitude, 1e-7)
    }

    @Test
    fun `GCJ02 route coordinates remain unchanged`() {
        val bundle = ImportEngine(FakeSink()).toRouteBundle(envelope("GCJ-02"))
        assertEquals(39.9, IoCodecs.decodePolyline(bundle.legs.first().polylineJson).first().first, 0.0)
        assertEquals(116.4, IoCodecs.decodePolyline(bundle.legs.first().polylineJson).first().second, 0.0)
    }

    @Test
    fun `repeated leg type keeps waypoints attached to their own leg`() {
        val bundle = ImportEngine(FakeSink()).toRouteBundle(envelope())
        assertEquals(bundle.legs[0].id, bundle.waypoints[0].legId)
        assertEquals(bundle.legs[1].id, bundle.waypoints[1].legId)
        assertNotEquals(bundle.waypoints[0].legId, bundle.waypoints[1].legId)
    }

    @Test
    fun `duplicate route import regenerates complete id hierarchy`() = runTest {
        val sink = FakeSink()
        sink.seedRouteId("route-1")
        val engine = ImportEngine(sink)
        val report = engine.execute(
            listOf(ParsedFile.RouteFile("route.json", envelope())),
            ConflictPolicy.DUPLICATE,
        )
        assertEquals(1, report.imported)
        assertEquals(2, sink.routes.size)
        val imported = sink.routes.values.single { it.route.id != "route-1" }
        assertTrue(imported.legs.all { it.plannedRouteId == imported.route.id })
        assertTrue(imported.waypoints.all { wp -> imported.legs.any { it.id == wp.legId } })
    }
}
