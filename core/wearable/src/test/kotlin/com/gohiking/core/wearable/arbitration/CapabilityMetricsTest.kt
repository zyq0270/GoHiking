package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `HealthCapability` ↔ `MetricClass` 映射的单测（PRD §6.11.6「设备能力 vs 指标全集」）。
 *
 * 这层映射是**编排层**（`:core:data`）的两把尺子：
 * - 正向：只对设备**声称支持**的数据类发起请求；
 * - 反向：仲裁选中的值要知道落成哪个 `health_sample.capability`（wire 值）。
 */
class CapabilityMetricsTest {

    @Test
    fun `心率映射到心率数据类`() {
        assertEquals(MetricClass.HEART_RATE, HealthCapability.HEART_RATE.toMetricClass())
    }

    @Test
    fun `血氧映射到血氧数据类`() {
        assertEquals(MetricClass.SPO2, HealthCapability.SPO2.toMetricClass())
    }

    @Test
    fun `体温映射到体温数据类`() {
        assertEquals(MetricClass.TEMPERATURE, HealthCapability.TEMPERATURE.toMetricClass())
    }

    @Test
    fun `压力映射到压力数据类`() {
        assertEquals(MetricClass.STRESS, HealthCapability.STRESS.toMetricClass())
    }

    @Test
    fun `睡眠映射到睡眠数据类`() {
        assertEquals(MetricClass.SLEEP, HealthCapability.SLEEP.toMetricClass())
    }

    @Test
    fun `步数映射到步数数据类`() {
        assertEquals(MetricClass.STEPS, HealthCapability.STEPS.toMetricClass())
    }

    @Test
    fun `血压映射到血压数据类且往返自洽`() {
        // ⚠ 血压**进指标体系**（所有者裁定）⇒ 映射**保留**（⚠ 本轮无产出 ⇒ 恒收起）
        assertEquals(MetricClass.BLOOD_PRESSURE, HealthCapability.BLOOD_PRESSURE.toMetricClass())
        assertEquals(HealthCapability.BLOOD_PRESSURE, MetricClass.BLOOD_PRESSURE.toHealthCapability())
    }

    @Test
    fun `电量与设备信息映射到设备属性数据类`() {
        assertEquals(MetricClass.BATTERY, HealthCapability.BATTERY.toMetricClass())
        assertEquals(MetricClass.DEVICE_INFO, HealthCapability.DEVICE_INFO.toMetricClass())
        // 设备属性 ⇒ 不混算、不回退（每台设备各出各的）
        assertTrue(MetricClass.BATTERY.isDeviceProperty)
        assertTrue(MetricClass.DEVICE_INFO.isDeviceProperty)
        assertFalse(MetricClass.HEART_RATE.isDeviceProperty)
    }

    @Test
    fun `未知能力不参与仲裁`() {
        assertNull(HealthCapability.UNKNOWN.toMetricClass())
    }

    @Test
    fun `能力集合转数据类集合是设备能力与可输出数据类的交集`() {
        val metrics = setOf(
            HealthCapability.HEART_RATE,
            HealthCapability.SPO2,
            HealthCapability.UNKNOWN,
        ).toMetricClasses()
        assertEquals(setOf(MetricClass.HEART_RATE, MetricClass.SPO2), metrics)
        assertFalse(MetricClass.STEPS in metrics)
    }

    @Test
    fun `反向映射只对有设备能力的数据类成立`() {
        assertEquals(HealthCapability.HEART_RATE, MetricClass.HEART_RATE.toHealthCapability())
        assertEquals(HealthCapability.STEPS, MetricClass.STEPS.toHealthCapability())
        // 手机侧派生量没有设备能力 ⇒ 不作为健康样本的行
        assertNull(MetricClass.PRESSURE.toHealthCapability())
        assertNull(MetricClass.ALTITUDE.toHealthCapability())
        assertNull(MetricClass.ASCENT.toHealthCapability())
        assertNull(MetricClass.PACE.toHealthCapability())
        assertNull(MetricClass.SPEED.toHealthCapability())
    }

    @Test
    fun `往返映射自洽`() {
        HealthCapability.entries.forEach { capability ->
            val metric = capability.toMetricClass()
            if (metric == null) {
                assertEquals(HealthCapability.UNKNOWN, capability)
                return@forEach
            }
            assertEquals(capability, metric.toHealthCapability())
        }
    }

    @Test
    fun `设备通道每个量一个且不为空`() {
        // ⚠ channel 是 wire 串的第四段 ⇒ 漏了会把同一台设备的两种量并成同一个源
        val channels = listOf(
            MetricClass.HEART_RATE,
            MetricClass.SPO2,
            MetricClass.TEMPERATURE,
            MetricClass.STRESS,
            MetricClass.SLEEP,
            MetricClass.STEPS,
            MetricClass.BATTERY,
            MetricClass.DEVICE_INFO,
            MetricClass.BLOOD_PRESSURE,
        ).map { it.deviceChannel }
        assertTrue(channels.none { it == null })
        assertEquals(channels.size, channels.toSet().size)
    }

    @Test
    fun `血压有独立通道不与别的量共用`() {
        val channel = MetricClass.BLOOD_PRESSURE.deviceChannel
        assertNotNull(channel)
        assertEquals("blood-pressure", channel)
        // ⚠⚠ channel 是 wire 串的第四段 ⇒ 与别的量共用 ⇒ 同一台设备的两种量会被并成同一个来源
        val others = MetricClass.entries
            .filter { it != MetricClass.BLOOD_PRESSURE }
            .mapNotNull { it.deviceChannel }
        assertFalse(others.contains(channel))
    }

    @Test
    fun `手机侧派生量没有设备通道`() {
        assertNull(MetricClass.PRESSURE.deviceChannel)
        assertNull(MetricClass.SPEED.deviceChannel)
    }

    @Test
    fun `由wire串还原候选源身份`() {
        val ref = dataSourceRefOf("WEARABLE|jring|ring-1|heart-rate", "指环 3 Pro")
        assertNotNull(ref)
        assertEquals(SourceKind.WEARABLE, requireNotNull(ref).kind)
        assertEquals("jring", ref.vendorId)
        assertEquals("ring-1", ref.deviceId)
        assertEquals("heart-rate", ref.channel)
        assertEquals("指环 3 Pro", ref.displayName)
        // 还原出来的身份再取来源两列 ⇒ 与原 wire 串**逐字相同**（不会把同一来源拆成多组）
        assertEquals("WEARABLE|jring|ring-1|heart-rate", ref.toSampleSource().sourceId)
    }

    @Test
    fun `wire串解析不出来时返回空而不是编一个假来源`() {
        assertNull(dataSourceRefOf(null, "指环"))
        assertNull(dataSourceRefOf("", "指环"))
        assertNull(dataSourceRefOf(UNKNOWN_SOURCE_ID, "指环"))
        assertNull(dataSourceRefOf("WEARABLE|jring|ring-1", "指环")) // 段数不对
        assertNull(dataSourceRefOf("WHAT|jring|ring-1|heart-rate", "指环")) // 类别不认识
    }
}
