package com.gohiking.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFormatTest {

    @Test
    fun diagSize_zeroAndNegative_areZeroBytes() {
        assertEquals("0 B", SettingsFormat.diagSizeText(0L))
        assertEquals("0 B", SettingsFormat.diagSizeText(-1L))
    }

    @Test
    fun diagSize_bytesBelowKb() {
        assertEquals("512 B", SettingsFormat.diagSizeText(512L))
        assertEquals("1023 B", SettingsFormat.diagSizeText(1023L))
    }

    @Test
    fun diagSize_kbAndFraction() {
        assertEquals("1 KB", SettingsFormat.diagSizeText(1024L))
        assertEquals("1.5 KB", SettingsFormat.diagSizeText(1536L))
    }

    @Test
    fun diagSize_mbAndGb() {
        assertEquals("1 MB", SettingsFormat.diagSizeText(1024L * 1024L))
        assertEquals("2.5 MB", SettingsFormat.diagSizeText((2.5 * 1024 * 1024).toLong()))
        assertEquals("1 GB", SettingsFormat.diagSizeText(1024L * 1024L * 1024L))
    }

    @Test
    fun ioGpxChecked_mapsFormatSet() {
        assertTrue(SettingsFormat.ioGpxChecked(setOf("GPX")))
        assertTrue(SettingsFormat.ioGpxChecked(setOf("JSON", "GPX")))
        assertFalse(SettingsFormat.ioGpxChecked(emptySet()))
        assertFalse(SettingsFormat.ioGpxChecked(setOf("gpx"))) // 大小写敏感，协议原文为大写
    }

    @Test
    fun ioGpxFormats_roundTrip() {
        assertEquals(setOf("GPX"), SettingsFormat.ioGpxFormats(true))
        assertEquals(emptySet<String>(), SettingsFormat.ioGpxFormats(false))
        assertTrue(SettingsFormat.ioGpxChecked(SettingsFormat.ioGpxFormats(true)))
        assertFalse(SettingsFormat.ioGpxChecked(SettingsFormat.ioGpxFormats(false)))
    }
}
