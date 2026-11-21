// 审查修复 STD-4-03（静态检查基线接线前清理）：本文件已按 DEV §1.2 代码规范基线清理
package com.gohiking.feature.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IoContentNoteTest {

    @Test
    fun flags_none(): Unit {
        assertEquals(emptyList<IoContentFlag>(), IoContentNote.flags(false, false))
        assertFalse(IoContentNote.hasNote(false, false))
    }

    @Test
    fun flags_gpxOnly(): Unit {
        assertEquals(listOf(IoContentFlag.GPX), IoContentNote.flags(true, false))
        assertTrue(IoContentNote.hasNote(true, false))
    }

    @Test
    fun flags_mediaOnly(): Unit {
        assertEquals(listOf(IoContentFlag.MEDIA), IoContentNote.flags(false, true))
        assertTrue(IoContentNote.hasNote(false, true))
    }

    @Test
    fun flags_both_orderIsGpxThenMedia(): Unit {
        assertEquals(
            listOf(IoContentFlag.GPX, IoContentFlag.MEDIA),
            IoContentNote.flags(true, true),
        )
        assertTrue(IoContentNote.hasNote(true, true))
    }
}
