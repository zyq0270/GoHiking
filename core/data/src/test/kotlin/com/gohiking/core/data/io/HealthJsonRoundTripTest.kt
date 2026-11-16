package com.gohiking.core.data.io

import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.database.entity.TripEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 健康数据的导出 / 导入往返（可穿戴健康设备落到「运动记录」；DEV §9.3 D-78）。
 *
 * 验收要点：
 * - 没有健康数据时整段为 `null`（**不是空数组**）；
 * - 样本的 capability / 时间轴 / 数值往返一致；
 * - 多能力（心率 / 血氧）分组聚合正确（详情页的汇总据此渲染）；
 * - 老备份（没有 health 段）仍能解析。
 */
class HealthJsonRoundTripTest {

    private val trip = TripEntity(
        id = "trip-health",
        name = "梧桐山 · 戴设备",
        note = null,
        plannedRouteId = null,
        startTime = 1_758_240_723_000,
        endTime = 1_758_255_115_000,
        durationSec = 19_792,
        movingDurationSec = 17_230,
        pausedDurationSec = 2_562,
        distanceM = 8_234.5,
        totalAscentM = 620.3,
        totalDescentM = 615.8,
        maxAltitudeM = 943.7,
        minAltitudeM = 120.3,
        avgSpeedMps = 0.478,
        avgPaceSecPerKm = 2_093,
        maxSpeedMps = 2.41,
        steps = 15_230,
        stepSource = "SENSOR_COUNTER",
        caloriesKcal = 850.0,
        altitudeSource = "BAROMETER_FUSED",
        hasBarometer = true,
        status = "FINISHED",
        createdAt = 1_758_255_200_000,
    )

    /** 心率 3 条（76 / 82 / 90）+ 血氧 2 条（97 / 96） */
    private val samples = listOf(
        sample("HEART_RATE", 1_758_240_723_000, 82.0),
        sample("HEART_RATE", 1_758_240_733_000, 76.0),
        sample("HEART_RATE", 1_758_240_743_000, 90.0),
        sample("SPO2", 1_758_240_753_000, 97.0),
        sample("SPO2", 1_758_240_763_000, 96.0),
    )

    private fun sample(capability: String, timestamp: Long, value: Double) = HealthSampleEntity(
        id = 0,
        tripId = trip.id,
        capability = capability,
        timestamp = timestamp,
        value = value,
    )

    private fun export(health: List<HealthSampleEntity>?): String {
        val envelope = TripJsonExporter.export(
            trip = trip,
            points = emptyList(),
            markers = emptyList(),
            media = emptyList(),
            crs = "GCJ-02",
            health = health,
        )
        return IoCodecs.json.encodeToString(TripEnvelope.serializer(), envelope)
    }

    private fun importBack(json: String): TripBundle {
        val parsed = IoParser.parse("t.json", json.toByteArray())
        assertTrue(parsed is ParsedFile.TripFile)
        return ImportEngine(FakeSink()).toTripBundle((parsed as ParsedFile.TripFile).envelope)
    }

    @Test
    fun `没有健康数据时健康段为null`() {
        val envelope = TripJsonExporter.export(
            trip = trip,
            points = emptyList(),
            markers = emptyList(),
            media = emptyList(),
            crs = "GCJ-02",
            health = emptyList(),
        )
        assertNull(envelope.trip.health)
    }

    @Test
    fun `没有健康数据时不输出空数组`() {
        val json = export(emptyList())
        assertTrue(json.contains("\"health\":null"))
    }

    @Test
    fun `健康样本往返一致`() {
        val bundle = importBack(export(samples))
        val actual = bundle.health.map { Triple(it.capability, it.timestamp, it.value) }
        val expected = samples.map { Triple(it.capability, it.timestamp, it.value) }
        assertEquals(expected, actual)
    }

    @Test
    fun `导入的样本挂在正确行程上`() {
        val bundle = importBack(export(samples))
        assertTrue(bundle.health.all { it.tripId == trip.id })
    }

    @Test
    fun `多能力分组条数正确`() {
        val bundle = importBack(export(samples))
        val counts = bundle.health.groupingBy { it.capability }.eachCount()
        assertEquals(mapOf("HEART_RATE" to 3, "SPO2" to 2), counts)
    }

    @Test
    fun `心率分组平均值正确`() {
        val bundle = importBack(export(samples))
        val hr = bundle.health.filter { it.capability == "HEART_RATE" }.map { it.value }
        assertEquals(82.66666666666667, hr.average(), 1e-9)
    }

    @Test
    fun `血氧分组最高最低正确`() {
        val bundle = importBack(export(samples))
        val spo2 = bundle.health.filter { it.capability == "SPO2" }.map { it.value }
        assertEquals(97.0, spo2.max(), 1e-9)
        assertEquals(96.0, spo2.min(), 1e-9)
    }

    @Test
    fun `老备份没有健康段仍能解析`() {
        // 老备份里根本没有 health 这个键（导出时没有健康数据 → 整段为 null → 删掉该键）
        val legacy = export(emptyList()).replace(Regex("\"health\":null,?"), "")
        val bundle = importBack(legacy)
        assertTrue(bundle.health.isEmpty())
    }

    @Test
    fun `老备份的健康段默认为null`() {
        val legacy = export(emptyList()).replace(Regex("\"health\":null,?"), "")
        val parsed = IoParser.parse("t.json", legacy.toByteArray())
        assertTrue(parsed is ParsedFile.TripFile)
        assertNull((parsed as ParsedFile.TripFile).envelope.trip.health)
    }
}
