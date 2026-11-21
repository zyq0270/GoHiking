package com.gohiking.core.designsystem.component.wear

import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **指标全集的显示元数据**（PRD §6.11.6 / `F-WEAR-34`）与「**取不到就收起**」的口径。
 *
 * ## 为什么要有这一组
 *
 * - **元数据不能漏**：新增指标若忘了补显示名 / 单位 / 图标 ⇒ 界面那一行会空着
 *   ⇒ ⇒ 遍历 `MetricClass.entries` 逐项断言（血压这一项自然被覆盖）；
 * - **「收起」的口径**：血压与其它项**同构** —— 条目**照常生成**，
 *   `value == null` ⇒ `hasData == false` ⇒ **收进**「N 项无数据」折叠行
 *   （可手动展开 ⇒ **不是**不列；⚠ 取不到就收起，不编数据）。
 *
 * ⚠ 本模块只有 JVM 单测（没有 Robolectric / Compose UI 测试）⇒ 这里断言的是
 *   **资源 id 与纯逻辑**（不是渲染结果）。
 */
class WearMetricCatalogTest {

    @Test
    fun `每个指标都有显示名与图标`() {
        MetricClass.entries.forEach { metric ->
            assertTrue("${metric.name} 缺少显示名（labelRes）", metric.labelRes() != 0)
            assertNotNull("${metric.name} 缺少图标（metricIcon）", metric.metricIcon())
        }
    }

    @Test
    fun `血压归生理量分组且有名字单位与图标`() {
        val metric = MetricClass.BLOOD_PRESSURE

        // ⚠ 血压是生理量 ⇒ **不新开分组**（分组只用于分节标题）
        assertEquals(WearMetricGroup.PHYSIOLOGY, metric.group)
        assertTrue("血压缺少显示名", metric.labelRes() != 0)
        assertNotNull("血压缺少单位（mmHg）", metric.unitRes())
        assertNotNull("血压缺少图标", metric.metricIcon())
    }

    @Test
    fun `血压的能力名与指标名是同一份`() {
        // ⚠ 同一概念**一个名字**（设备详情页与指标列表共用同一个键 ⇒ 两处不会漂移）
        assertEquals(
            MetricClass.BLOOD_PRESSURE.labelRes(),
            HealthCapability.BLOOD_PRESSURE.labelRes(),
        )
    }

    @Test
    fun `血压的图标与心率区分得开`() {
        // ⚠ 心率用「心 + 脉搏线」⇒ 血压用**实心心形** ⇒ 一眼能分辨（不靠颜色传达）
        assertFalse(MetricClass.BLOOD_PRESSURE.metricIcon() == MetricClass.HEART_RATE.metricIcon())
        assertFalse(
            HealthCapability.BLOOD_PRESSURE.capabilityIcon() == HealthCapability.HEART_RATE.capabilityIcon(),
        )
    }

    @Test
    fun `血压进数据仲裁子页`() {
        // ⚠ 仲裁子页 = 指标全集去掉睡眠 ⇒ 血压**在列**（推导式 ⇒ 自动包含）
        assertTrue(ARBITRATION_METRICS.contains(MetricClass.BLOOD_PRESSURE))
    }

    @Test
    fun `血压本轮取不到数据因此落进折叠行`() {
        // ⚠⚠ **所有者口径**：血压**要进折叠行** ⇒ 条目**照常生成**，`value = null`
        //   ⇒ `hasData == false` ⇒ 三个渲染点的 `partition { it.hasData }`
        //   ⇒ **自动落进「N 项无数据」折叠行**（⚠ 取不到就收起：绝不编数据）。
        val entry = WearMetricEntry(metric = MetricClass.BLOOD_PRESSURE, value = null)

        assertFalse(entry.hasData)
        // ⚠ 对照：有值 ⇒ 直接显示（不收起）⇒ 将来真有产出时这条口径不变
        val withData = WearMetricEntry(metric = MetricClass.BLOOD_PRESSURE, value = "120/80")
        assertTrue(withData.hasData)
    }

    @Test
    fun `采集不到数据的项进折叠行`() {
        // ⚠ 通用口径（**所有**项）：`value == null` ⇒ `hasData == false`
        //   ⇒ 三个渲染点的 `partition { it.hasData }` 把它收进「N 项无数据」折叠行。
        val withoutData = WearMetricEntry(metric = MetricClass.TEMPERATURE, value = null)
        assertFalse(withoutData.hasData)

        // ⚠ 对照：有值 ⇒ 直接显示（不收起）
        val withData = WearMetricEntry(metric = MetricClass.TEMPERATURE, value = "36.5")
        assertTrue(withData.hasData)
    }
}
