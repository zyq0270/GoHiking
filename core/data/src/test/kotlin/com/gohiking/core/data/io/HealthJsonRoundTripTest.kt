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
 * - ⭐ **数据来源往返保留**（PRD F-WEAR-25）：sourceId / sourceName 原样带回；
 * - 老备份（没有 health 段）仍能解析；**老备份的样本没有来源字段**时填 "unknown" / null。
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

    /** 带数据来源的样本（PRD F-WEAR-25） */
    private fun sourcedSample(
        capability: String,
        timestamp: Long,
        value: Double,
        sourceId: String,
        sourceName: String?,
    ) = sample(capability, timestamp, value).copy(sourceId = sourceId, sourceName = sourceName)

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

    // —— 数据来源（PRD F-WEAR-25）——

    @Test
    fun `来源标识与显示名往返保留`() {
        val sourced = listOf(
            sourcedSample(
                capability = "HEART_RATE",
                timestamp = 1_758_240_723_000,
                value = 82.0,
                sourceId = "WEARABLE|jring|ring-1|heart-rate",
                sourceName = "指环 3 Pro",
            ),
            sourcedSample(
                capability = "HEART_RATE",
                timestamp = 1_758_240_733_000,
                value = 76.0,
                sourceId = "PHONE_SENSOR|phone||heart-rate",
                sourceName = "本机心率",
            ),
        )
        val bundle = importBack(export(sourced))
        assertEquals(
            listOf("WEARABLE|jring|ring-1|heart-rate", "PHONE_SENSOR|phone||heart-rate"),
            bundle.health.map { it.sourceId },
        )
        assertEquals(listOf("指环 3 Pro", "本机心率"), bundle.health.map { it.sourceName })
    }

    @Test
    fun `导出的json带来源字段`() {
        val json = export(
            listOf(
                sourcedSample(
                    capability = "HEART_RATE",
                    timestamp = 1_758_240_723_000,
                    value = 82.0,
                    sourceId = "WEARABLE|jring|ring-1|heart-rate",
                    sourceName = "指环 3 Pro",
                ),
            ),
        )
        assertTrue(json.contains("\"sourceId\":\"WEARABLE|jring|ring-1|heart-rate\""))
        assertTrue(json.contains("\"sourceName\":\"指环 3 Pro\""))
    }

    @Test
    fun `没有来源的样本往返后是unknown与null`() {
        val bundle = importBack(export(samples))
        assertTrue(bundle.health.all { it.sourceId == "unknown" })
        assertTrue(bundle.health.all { it.sourceName == null })
    }

    @Test
    fun `老备份的样本没有来源字段仍能导入`() {
        // 老备份的健康样本只有 capability / t / v 三个键（来源字段是后加的）
        val legacy = """
            {
              "schema": "gohiking.trip",
              "schemaVersion": "1.0",
              "trip": {
                "id": "trip-health",
                "name": "老备份",
                "startTime": "2026-01-01T08:00:00+08:00",
                "endTime": "2026-01-01T09:00:00+08:00",
                "status": "FINISHED",
                "hasBarometer": false,
                "stats": {
                  "durationSec": 3600, "movingDurationSec": 3600, "pausedDurationSec": 0,
                  "distanceM": 5000.0, "totalAscentM": 100.0, "totalDescentM": 90.0,
                  "steps": 8000, "stepSource": "SENSOR_COUNTER"
                },
                "health": {
                  "schema": "gohiking.health",
                  "samples": [
                    {"capability": "HEART_RATE", "t": 1758240723000, "v": 82.0},
                    {"capability": "SPO2", "t": 1758240733000, "v": 97.0}
                  ]
                }
              }
            }
        """.trimIndent()
        val bundle = importBack(legacy)
        assertEquals(2, bundle.health.size)
        assertTrue("缺来源字段的老备份应填 unknown", bundle.health.all { it.sourceId == "unknown" })
        assertTrue("缺来源字段的老备份显示名应为 null", bundle.health.all { it.sourceName == null })
    }

    @Test
    fun `老备份的样本来源为null时也填unknown`() {
        // 显式写 null（而不是缺键）⇒ 同样归一成 "unknown"，不崩
        val legacy = export(samples)
            .replace("\"sourceId\":\"unknown\"", "\"sourceId\":null")
        val bundle = importBack(legacy)
        assertTrue(bundle.health.all { it.sourceId == "unknown" })
        assertTrue(bundle.health.all { it.sourceName == null })
    }

    // —— 窗口五列（审查修复：SPC-6-03 —— PRD F-WEAR-42 ③）——

    @Test
    fun `窗口五列往返保留`() {
        // ⚠ 落库行 = **一个窗口的聚合结果** ⇒ 导出必须带窗口口径 ⇒ 导入还原回来仍是窗口行
        val windowed = listOf(
            sample("HEART_RATE", 1_758_240_720_000, 75.0).copy(
                sourceId = "WEARABLE|jring|ring-1|heart-rate",
                sourceName = "指环 3 Pro",
                windowStartMs = 1_758_240_720_000,
                windowEndMs = 1_758_240_780_000,
                minValue = 70.0,
                maxValue = 80.0,
                sampleCount = 12,
            ),
        )
        val bundle = importBack(export(windowed))
        val row = bundle.health.single()
        assertEquals(1_758_240_720_000L, row.windowStartMs)
        assertEquals(1_758_240_780_000L, row.windowEndMs)
        assertEquals(70.0, requireNotNull(row.minValue), 1e-9)
        assertEquals(80.0, requireNotNull(row.maxValue), 1e-9)
        assertEquals(12, row.sampleCount)
        // ⚠ 时间戳 = 窗口起点（窗口内的值代表整段）
        assertEquals(1_758_240_720_000L, row.timestamp)
    }

    @Test
    fun `导出的json带窗口字段`() {
        val json = export(
            listOf(
                sample("HEART_RATE", 1_758_240_720_000, 75.0).copy(
                    windowStartMs = 1_758_240_720_000,
                    windowEndMs = 1_758_240_780_000,
                    sampleCount = 12,
                ),
            ),
        )
        assertTrue(json.contains("\"windowStartMs\":1758240720000"))
        assertTrue(json.contains("\"windowEndMs\":1758240780000"))
        assertTrue(json.contains("\"sampleCount\":12"))
    }

    @Test
    fun `老备份没有窗口列时按原始行导入`() {
        // ⚠ 老导出文件**没有**窗口列 ⇒ **按原始行处理**（**绝不静默编造窗口值**）
        val legacy = """
            {
              "schema": "gohiking.trip",
              "schemaVersion": "1.0",
              "trip": {
                "id": "trip-health",
                "name": "老备份",
                "startTime": "2026-01-01T08:00:00+08:00",
                "endTime": "2026-01-01T09:00:00+08:00",
                "status": "FINISHED",
                "hasBarometer": false,
                "health": {
                  "schema": "gohiking.health",
                  "samples": [
                    {"capability": "HEART_RATE", "t": 1758240723000, "v": 82.0}
                  ]
                }
              }
            }
        """.trimIndent()
        val row = importBack(legacy).health.single()
        assertNull("老备份的行没有窗口起点", row.windowStartMs)
        assertNull("老备份的行没有窗口终点", row.windowEndMs)
        assertNull(row.minValue)
        assertNull(row.maxValue)
        assertNull(row.sampleCount)
    }

    @Test
    fun `窗口起止不成对时按原始行处理`() {
        // ⚠ 只有窗口起点、没有窗口终点 ⇒ **半截窗口** ⇒ 不编造缺失的那一半 ⇒ 当原始行
        val legacy = """
            {
              "schema": "gohiking.trip",
              "schemaVersion": "1.0",
              "trip": {
                "id": "trip-health",
                "name": "半截窗口",
                "startTime": "2026-01-01T08:00:00+08:00",
                "endTime": "2026-01-01T09:00:00+08:00",
                "status": "FINISHED",
                "hasBarometer": false,
                "health": {
                  "schema": "gohiking.health",
                  "samples": [
                    {"capability": "HEART_RATE", "t": 1758240723000, "v": 82.0,
                     "windowStartMs": 1758240720000}
                  ]
                }
              }
            }
        """.trimIndent()
        val row = importBack(legacy).health.single()
        assertNull("半截窗口不落窗口起点", row.windowStartMs)
        assertNull(row.windowEndMs)
    }
}
