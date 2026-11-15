package com.gohiking.core.common.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 地图显示设置的纯逻辑（PRD 6.7「地图」分组三项）。
 *
 * 这三项在 v0.7.0 前只写 DataStore、没有任何业务读者，属于「拨了不起作用」的死开关；
 * 单测锁住「设置值 → 实际线宽」的换算，防止以后改档位时默认档（medium）偏离
 * PRD F-REC-03 的 8 dp 基线。
 */
class MapStyleTest {

    @Test
    fun `线宽档位换算 - 默认档与 PRD 8dp 基线一致`() {
        assertEquals(8f, MapStyle.trackWidthDpOf("medium"), 0.001f)
        assertEquals(8f, MapStyle().trackWidthDp, 0.001f)
    }

    @Test
    fun `线宽档位换算 - thin 与 thick 向两侧展开且不越界`() {
        assertEquals(6f, MapStyle.trackWidthDpOf("thin"), 0.001f)
        assertEquals(10f, MapStyle.trackWidthDpOf("thick"), 0.001f)
        assertTrue(MapStyle.trackWidthDpOf("thin") < MapStyle.trackWidthDpOf("medium"))
        assertTrue(MapStyle.trackWidthDpOf("medium") < MapStyle.trackWidthDpOf("thick"))
    }

    @Test
    fun `线宽档位换算 - 脏数据回落默认档而不是 0`() {
        assertEquals(8f, MapStyle.trackWidthDpOf(""), 0.001f)
        assertEquals(8f, MapStyle.trackWidthDpOf("THICK"), 0.001f) // 大小写不匹配 → 默认
        assertEquals(8f, MapStyle.trackWidthDpOf("8"), 0.001f)
    }

    @Test
    fun `默认样式 - 普通地图 聚合开 线宽 8`() {
        val s = MapStyle()
        assertEquals(MapStyle.TYPE_NORMAL, s.mapType)
        assertTrue(s.showMediaCluster)
        assertEquals(8f, s.trackWidthDp, 0.001f)
    }

    @Test
    fun `提供者 - 更新后同步可读且可复位`() {
        MapDisplayProvider.update(
            MapStyle(
                mapType = MapStyle.TYPE_SATELLITE,
                trackWidthDp = MapStyle.trackWidthDpOf("thin"),
                showMediaCluster = false,
            ),
        )
        val updated = MapDisplayProvider.current
        assertEquals(MapStyle.TYPE_SATELLITE, updated.mapType)
        assertEquals(6f, updated.trackWidthDp, 0.001f)
        assertFalse(updated.showMediaCluster)

        MapDisplayProvider.reset()
        assertEquals(MapStyle(), MapDisplayProvider.current)
    }
}
