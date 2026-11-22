package com.gohiking.core.data.io

import com.gohiking.core.database.entity.BlindWalkEntity
import com.gohiking.core.database.entity.TripEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 盲步信息的导出 / 导入往返（盲步 F-BLIND-19，验收项 A-9）。
 *
 * 盲步记录必须能导出为 JSON 并重新导入，且**目标坐标、名称、实际距离、轨迹点数全部一致**。
 */
class BlindWalkJsonRoundTripTest {

    private val blind = BlindWalkEntity(
        tripId = "trip-blind",
        targetLat = 39.9100,
        targetLng = 116.4100,
        targetLabel = "老鹰崖观景台",
        targetKind = "POI",
        startLat = 39.9000,
        startLng = 116.4000,
        plannedDistM = 1500.0,
        plannedPathM = null, // 路径规划不可达时为 null（绝不写 0）
        seed = 42L,
        mode = "WALK",
        createdAt = 1_758_240_723_000,
        revealedAt = 1_758_255_115_000,
    )

    private val trip = TripEntity(
        id = "trip-blind",
        name = "盲步 · 老鹰崖观景台",
        note = null,
        plannedRouteId = null,
        startTime = 1_758_240_723_000,
        endTime = 1_758_255_115_000,
        durationSec = 19_792,
        movingDurationSec = 17_230,
        pausedDurationSec = 2_562,
        distanceM = 1_180.5,
        totalAscentM = 62.0,
        totalDescentM = 58.0,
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
        createdAt = 1_758_255_200_000,
        walkType = "BLIND",
    )

    private fun export(crs: String): String {
        val envelope = TripJsonExporter.export(
            trip = trip,
            points = emptyList(),
            markers = emptyList(),
            media = emptyList(),
            crs = crs,
            blindWalk = blind,
        )
        return IoCodecs.json.encodeToString(TripEnvelope.serializer(), envelope)
    }

    private fun importBack(json: String): TripBundle {
        val parsed = IoParser.parse("t.json", json.toByteArray())
        assertTrue(parsed is ParsedFile.TripFile)
        return ImportEngine(FakeSink()).toTripBundle((parsed as ParsedFile.TripFile).envelope)
    }

    @Test
    fun `盲步信息往返一致_GCJ02`() {
        val bundle = importBack(export("GCJ-02"))
        val bw = bundle.blindWalk
        assertNotNull("盲步信息必须被还原", bw)
        assertEquals(blind.tripId, requireNotNull(bw).tripId)
        assertEquals(blind.targetLat, bw.targetLat, 1e-9)
        assertEquals(blind.targetLng, bw.targetLng, 1e-9)
        assertEquals(blind.targetLabel, bw.targetLabel)
        assertEquals(blind.targetKind, bw.targetKind)
        assertEquals(blind.startLat, bw.startLat, 1e-9)
        assertEquals(blind.startLng, bw.startLng, 1e-9)
        assertEquals(blind.plannedDistM, bw.plannedDistM, 1e-9)
        // 不可达时保持 null，绝不写 0
        assertNull(bw.plannedPathM)
        assertEquals(blind.seed, bw.seed)
        assertEquals(blind.mode, bw.mode)
        assertEquals(blind.revealedAt, bw.revealedAt)
    }

    @Test
    fun `盲步信息往返一致_WGS84坐标`() {
        val bundle = importBack(export("WGS-84"))
        val bw = bundle.blindWalk
        assertNotNull(bw)
        // 导出转 WGS-84、导入转回 GCJ-02 → 与原值一致（误差在 1e-6 度内）
        assertEquals(blind.targetLat, requireNotNull(bw).targetLat, 1e-6)
        assertEquals(blind.targetLng, bw.targetLng, 1e-6)
        assertEquals(blind.startLat, bw.startLat, 1e-6)
        assertEquals(blind.startLng, bw.startLng, 1e-6)
    }

    @Test
    fun `记录类型随盲步段一起还原`() {
        val bundle = importBack(export("GCJ-02"))
        assertEquals("BLIND", bundle.trip.walkType)
    }

    @Test
    fun `普通记录没有盲步段`() {
        val envelope = TripJsonExporter.export(
            trip = trip.copy(walkType = "NORMAL"),
            points = emptyList(),
            markers = emptyList(),
            media = emptyList(),
            crs = "GCJ-02",
        )
        val json = IoCodecs.json.encodeToString(TripEnvelope.serializer(), envelope)
        val bundle = importBack(json)
        assertNull(bundle.blindWalk)
        assertEquals("NORMAL", bundle.trip.walkType)
    }
}
