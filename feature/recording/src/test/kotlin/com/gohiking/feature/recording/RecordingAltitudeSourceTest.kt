package com.gohiking.feature.recording

import com.gohiking.core.model.AltitudeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **记录页的海拔来源**（审查修复：**STD-7-08**）。
 *
 * ## ⭐ 钉死什么
 *
 * ⚠⚠ **来源不许猜** —— 界面**只读数据层如实发布的** `AltitudeFuser.source`
 *   （`SessionState.Active.altitudeSource`）⇒ ⇒ **不再按「本机有没有气压计」推**。
 *   ⚠ 本仓红线：「**来源说谎了（比数值本身更糟）**」；CONTRIBUTING §2.6「数据不编造」。
 *
 * ⚠⚠ **此前这条测试钉的正是「猜的那套规则」**（`hasBarometer` ⇒ 气压融合）
 *   ⇒ ⇒ 那套规则本身就是要修的东西 ⇒ ⇒ 本轮**整体改写**。
 */
class RecordingAltitudeSourceTest {

    @Test
    fun `数据层发布什么就显示什么`() {
        assertEquals(AltitudeSource.BAROMETER_FUSED, altitudeSourceOf("BAROMETER_FUSED"))
        assertEquals(AltitudeSource.GPS_ONLY, altitudeSourceOf("GPS_ONLY"))
        assertEquals(AltitudeSource.MANUAL_CALIBRATED, altitudeSourceOf("MANUAL_CALIBRATED"))
    }

    @Test
    fun `还没标定时来源未知而不是猜一个`() {
        // ⚠ `AltitudeFuser.source` 在标定完成前是 `null`（PRD 4.4 降级链）
        assertNull("还没标定 ⇒ 来源未知", altitudeSourceOf(null))
    }

    @Test
    fun `认不出来的来源名一律当未知而不是猜`() {
        assertNull("不认识的 wire 名 ⇒ 未知", altitudeSourceOf("SOMETHING_ELSE"))
        assertNull("空串 ⇒ 未知", altitudeSourceOf(""))
    }
}
