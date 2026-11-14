package com.gohiking.feature.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HistoryLogic 纯逻辑 JVM 单测（契约 v0.7 §四.5）：
 * 盲步低精度点纳入、缩略图抽稀、GPX 开关判定、多选集合逻辑。
 */
class HistoryLogicTest {

    @Test
    fun normalTripDrawsOnlyQualityZeroPoints() {
        assertTrue(includeTrackPointForDraw(0, "NORMAL"))
        assertFalse(includeTrackPointForDraw(1, "NORMAL"))
        assertFalse(includeTrackPointForDraw(2, "NORMAL"))
    }

    @Test
    fun blindTripDrawsLowAccuracyQualityOnePointsButNotQualityTwo() {
        assertTrue(includeTrackPointForDraw(0, "BLIND"))
        assertTrue(includeTrackPointForDraw(1, "BLIND")) // 盲步整段低精度时地图不再空白
        assertFalse(includeTrackPointForDraw(2, "BLIND")) // 异常速度点仍排除
    }

    @Test
    fun unknownWalkTypeFallsBackToNormalFiltering() {
        assertTrue(includeTrackPointForDraw(0, "SOMETHING_ELSE"))
        assertFalse(includeTrackPointForDraw(1, "SOMETHING_ELSE"))
    }

    @Test
    fun gpxSwitchIsOnOnlyWhenGpxIsInExtraFormats() {
        assertTrue(isGpxExportEnabled(setOf("GPX")))
        assertTrue(isGpxExportEnabled(setOf("KML", "GPX")))
        assertFalse(isGpxExportEnabled(emptySet()))
        assertFalse(isGpxExportEnabled(setOf("gpx"))) // 与设置页写入值一致，大小写敏感
    }

    @Test
    fun thumbPointsAreDownsampledToMaxAndKeepBothEnds() {
        val pts = (0 until 100).map { i -> 30.0 + i * 0.001 to 120.0 + i * 0.002 }
        val out = buildThumbPoints(pts, 40)
        assertTrue(out.size % 2 == 0) // lat,lng 交替
        assertTrue(out.size / 2 <= 40) // 不会被几千点拖慢列表
        assertEquals(pts.first().first, out[0], 1e-9)
        assertEquals(pts.first().second, out[1], 1e-9)
        assertEquals(pts.last().first, out[out.size - 2], 1e-9)
        assertEquals(pts.last().second, out[out.size - 1], 1e-9)
    }

    @Test
    fun thumbPointsOfShortTrackAndEmptyTrack() {
        val short = listOf(30.0 to 120.0, 30.1 to 120.1, 30.2 to 120.2)
        val out = buildThumbPoints(short, 40)
        assertTrue(out.size >= 4) // 至少首尾两点（共线时 DP 会压掉中间点）
        assertTrue(out.size / 2 <= short.size) // 短轨迹不会被放大
        assertTrue(buildThumbPoints(emptyList(), 40).isEmpty()) // 空轨迹 → UI 画占位灰线
    }

    @Test
    fun selectionToggleAddsAndRemovesIds() {
        var selected = emptySet<String>()
        selected = toggleSelection(selected, "a")
        assertEquals(setOf("a"), selected)
        selected = toggleSelection(selected, "b")
        assertEquals(setOf("a", "b"), selected)
        selected = toggleSelection(selected, "a")
        assertEquals(setOf("b"), selected)
    }

    @Test
    fun selectAllBuildsDistinctIdSet() {
        assertEquals(setOf("a", "b"), selectAllIds(listOf("a", "b", "a")))
        assertEquals(emptySet<String>(), selectAllIds(emptyList()))
    }
}
