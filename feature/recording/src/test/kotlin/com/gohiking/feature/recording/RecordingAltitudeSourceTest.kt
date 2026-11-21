package com.gohiking.feature.recording

import com.gohiking.core.model.AltitudeSource
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 记录页的**真实海拔来源**（审查修复：STD-7-08「来源名不能说谎」）。
 *
 * ## 为什么这条要有单测
 *
 * 此前指标卡的来源名按「本机有没有气压计」**猜** ⇒ 本机有气压计但用户**手动校准过**海拔时，
 * 来源名仍说「本机气压计」⇒ **说谎**（本仓红线：来源说谎比数值本身更糟）。
 * ⇒ 把「真实来源」的判定**钉死**在这里。
 */
class RecordingAltitudeSourceTest {

    @Test
    fun `没有手动校准时按气压计有无判定`() {
        assertEquals(
            AltitudeSource.BAROMETER_FUSED,
            recordingAltitudeSource(hasBarometer = true, manuallyCalibrated = false),
        )
        assertEquals(
            AltitudeSource.GPS_ONLY,
            recordingAltitudeSource(hasBarometer = false, manuallyCalibrated = false),
        )
    }

    @Test
    fun `手动校准过就说手动校准（不再说气压计）`() {
        // ⚠ 有气压计 + 手动校准 ⇒ 来源是「手动校准」（基准仍是 GPS + 手动偏移）
        assertEquals(
            AltitudeSource.MANUAL_CALIBRATED,
            recordingAltitudeSource(hasBarometer = true, manuallyCalibrated = true),
        )
        assertEquals(
            AltitudeSource.MANUAL_CALIBRATED,
            recordingAltitudeSource(hasBarometer = false, manuallyCalibrated = true),
        )
    }
}
