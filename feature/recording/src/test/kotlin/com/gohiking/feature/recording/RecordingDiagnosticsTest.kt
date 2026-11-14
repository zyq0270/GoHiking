package com.gohiking.feature.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 纯 JVM 单测：主位轮换布局（8 项不重不漏）与异常状态严重度/计数。 */
class RecordingDiagnosticsTest {

    @Test
    fun `default layout exposes all eight metrics exactly once`() {
        val l = RecordingDiagnostics.layout(PrimaryMetric.DISTANCE)
        val all = listOf(l.primary, l.companion) + l.secondary
        assertEquals(8, all.size)
        assertEquals(RecMetric.values().toSet(), all.toSet())
        assertEquals(6, l.secondary.size)
        assertEquals(RecMetric.DISTANCE, l.primary)
        assertEquals(RecMetric.DURATION, l.companion)
    }

    @Test
    fun `ascent as primary demotes distance to secondary grid`() {
        val l = RecordingDiagnostics.layout(PrimaryMetric.ASCENT)
        val all = listOf(l.primary, l.companion) + l.secondary
        assertEquals(8, all.size)
        assertEquals(RecMetric.values().toSet(), all.toSet())
        assertEquals(RecMetric.ASCENT, l.primary)
        assertEquals(6, l.secondary.size)
        assertTrue(l.secondary.contains(RecMetric.DISTANCE))
        assertTrue(!l.secondary.contains(RecMetric.ASCENT))
    }

    @Test
    fun `every primary mode keeps eight distinct metrics and a six-cell grid`() {
        PrimaryMetric.values().forEach { pm ->
            val l = RecordingDiagnostics.layout(pm)
            val all = listOf(l.primary, l.companion) + l.secondary
            assertEquals(8, all.size)
            assertEquals(8, all.toSet().size)
            assertEquals(6, l.secondary.size)
        }
    }

    @Test
    fun `healthy device yields no banner`() {
        val s = RecordingDiagnostics.select(
            serviceRecovering = false,
            deviceNoFix = false,
            snapshotNoFix = false,
            networkAvailable = true,
            isLowBattery = false,
        )
        assertNull(s.primary)
        assertEquals(0, s.count)
    }

    @Test
    fun `warnings are severity ordered and counted`() {
        val s = RecordingDiagnostics.select(
            serviceRecovering = true,
            deviceNoFix = true,
            snapshotNoFix = false,
            networkAvailable = false,
            isLowBattery = true,
        )
        assertEquals(RecordingWarning.SERVICE, s.primary)
        assertEquals(4, s.count)
    }

    @Test
    fun `both no-fix sources raise no-fix warning`() {
        assertEquals(
            RecordingWarning.NO_FIX,
            RecordingDiagnostics.select(false, false, true, true, false).primary,
        )
        assertEquals(
            RecordingWarning.NO_FIX,
            RecordingDiagnostics.select(false, true, false, true, false).primary,
        )
    }

    @Test
    fun `offline alone is the lowest severity`() {
        val s = RecordingDiagnostics.select(false, false, false, false, false)
        assertEquals(RecordingWarning.OFFLINE, s.primary)
        assertEquals(1, s.count)
    }

    @Test
    fun `low battery outranks offline`() {
        val s = RecordingDiagnostics.select(false, false, false, false, true)
        assertEquals(RecordingWarning.LOW_BATTERY, s.primary)
        assertEquals(2, s.count)
    }
}
