package com.gohiking.feature.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IoContentNoteTest {

    @Test
    fun flags_none() {
        assertEquals(emptyList<IoContentFlag>(), IoContentNote.flags(false, false))
        assertFalse(IoContentNote.hasNote(false, false))
    }

    @Test
    fun flags_gpxOnly() {
        assertEquals(listOf(IoContentFlag.GPX), IoContentNote.flags(true, false))
        assertTrue(IoContentNote.hasNote(true, false))
    }

    @Test
    fun flags_mediaOnly() {
        assertEquals(listOf(IoContentFlag.MEDIA), IoContentNote.flags(false, true))
        assertTrue(IoContentNote.hasNote(false, true))
    }

    @Test
    fun flags_both_orderIsGpxThenMedia() {
        assertEquals(
            listOf(IoContentFlag.GPX, IoContentFlag.MEDIA),
            IoContentNote.flags(true, true),
        )
        assertTrue(IoContentNote.hasNote(true, true))
    }
}
