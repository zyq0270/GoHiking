package com.gohiking.feature.recording

import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.pickEffectiveEntry
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 指标全集的**选源**判定（PRD `F-WEAR-25` / `F-WEAR-34`）。
 *
 * 同一项指标可能同时有「设备侧」与「手机侧」两个候选 ⇒ 界面显示的那一条
 * **必须**是仲裁缺省优先级选出的**生效源**，且它的来源名就是要显示的那一个。
 */
class WearMetricSelectionTest {

    private val phoneBarometer = wearPhoneSourceId(WearPhoneChannel.BAROMETER)
    private val phoneSteps = wearPhoneSourceId(WearPhoneChannel.STEP_COUNTER)

    @Test
    fun `气压手机优先`() {
        val device = WearMetricEntry(MetricClass.PRESSURE, "1013", source = "手表", sourceId = null)
        val phone = WearMetricEntry(MetricClass.PRESSURE, "1011", source = "本机气压计", sourceId = phoneBarometer)
        val picked = pickEffectiveEntry(listOf(device, phone), MetricClass.PRESSURE)
        assertEquals("本机气压计", picked?.source)
    }

    @Test
    fun `步数设备优先`() {
        val device = WearMetricEntry(MetricClass.STEPS, "1234", source = "手表", sourceId = null)
        val phone = WearMetricEntry(MetricClass.STEPS, "1200", source = "本机计步器", sourceId = phoneSteps)
        val picked = pickEffectiveEntry(listOf(device, phone), MetricClass.STEPS)
        assertEquals("手表", picked?.source)
    }

    @Test
    fun `手机没带步数时步数来自设备`() {
        // 所有者场景：「手机没有随身携带（没有手机步数），但手表或戒指一直戴着」
        val device = WearMetricEntry(MetricClass.STEPS, "8123", source = "JRing", sourceId = null)
        val phone = WearMetricEntry(MetricClass.STEPS, null, source = "本机计步器", sourceId = phoneSteps)
        val picked = pickEffectiveEntry(listOf(device, phone), MetricClass.STEPS)
        assertEquals("JRing", picked?.source)
        assertEquals("8123", picked?.value)
    }

    @Test
    fun `只有手机有步数时步数来自手机`() {
        val device = WearMetricEntry(MetricClass.STEPS, null, source = "JRing")
        val phone = WearMetricEntry(MetricClass.STEPS, "1200", source = "本机计步器", sourceId = phoneSteps)
        val picked = pickEffectiveEntry(listOf(device, phone), MetricClass.STEPS)
        assertEquals("本机计步器", picked?.source)
    }

    @Test
    fun `候选都没数据时不选任何一条`() {
        val device = WearMetricEntry(MetricClass.HEART_RATE, null, source = "手表")
        val phone = WearMetricEntry(MetricClass.HEART_RATE, null, source = "本机心率传感器")
        assertNull(pickEffectiveEntry(listOf(device, phone), MetricClass.HEART_RATE))
    }

    @Test
    fun `只有一个候选有数据时选它`() {
        val device = WearMetricEntry(MetricClass.SPO2, null, source = "手表")
        val phone = WearMetricEntry(MetricClass.SPO2, "96", source = "本机心率传感器")
        val picked = pickEffectiveEntry(listOf(device, phone), MetricClass.SPO2)
        assertEquals("96", picked?.value)
    }
}
