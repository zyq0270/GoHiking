package com.gohiking.feature.recording

import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 记录页指标卡的「选源 + 逐项列出」（PRD `F-WEAR-34`）。
 *
 * 两条口径一起验：
 * - 指标卡**逐项列出全集指标**（审查修复：SPC-7-09 —— **不再有「隐藏项」**；
 *   同一屏两份同样的数是**布局问题**，不靠隐藏数据解决）；
 * - 手机侧的候选**照旧参与仲裁** —— 尤其步数：表没报步数时不能退化成「无数据」。
 *
 * ⚠ **血压与其它项同构**：本轮没有驱动产出 ⇒ 空条目 ⇒ **收进「N 项无数据」折叠行**
 *   （可手动展开；⚠ 取不到就收起，绝不编数据）。
 */
class WearDeviceCardEntriesTest {

    private val phoneSteps = wearPhoneSourceId(WearPhoneChannel.STEP_COUNTER)
    private val phoneGps = wearPhoneSourceId(WearPhoneChannel.GPS)

    private fun entryOf(entries: List<WearMetricEntry>, metric: MetricClass): WearMetricEntry? =
        entries.firstOrNull { it.metric == metric }

    @Test
    fun `卡片逐项列出全集指标`() {
        // ⚠ 设备侧也在报海拔 / 气压 ⇒ **照样列**（不再藏 recstats 已经展示过的那几项）
        val device = listOf(
            WearMetricEntry(MetricClass.PRESSURE, "1013", source = "手表"),
            WearMetricEntry(MetricClass.ALTITUDE, "1200 m", source = "手表"),
            WearMetricEntry(MetricClass.ASCENT, "320 m", source = "手表"),
            WearMetricEntry(MetricClass.PACE, "9'20\"/km", source = "手表"),
            WearMetricEntry(MetricClass.SPEED, "4.2 km/h", source = "手表"),
        )
        val phone = listOf(
            WearMetricEntry(MetricClass.ALTITUDE, "1180 m", source = "本机气压计", sourceId = phoneGps),
            WearMetricEntry(MetricClass.ASCENT, "300 m", source = "本机气压计", sourceId = phoneGps),
        )

        val resolved = resolveCardEntries(device, phone)

        // ⚠ **全集 16 项一项不少**（PRD F-WEAR-34：逐项列出全集指标）
        assertEquals(MetricClass.entries.size, resolved.size)
        assertEquals(MetricClass.entries.toSet(), resolved.map { it.metric }.toSet())
        // ⚠ recstats 已经展示过的那几项**照样列在卡里**（不再被隐藏）
        listOf(
            MetricClass.PRESSURE,
            MetricClass.ALTITUDE,
            MetricClass.ASCENT,
            MetricClass.PACE,
            MetricClass.SPEED,
        ).forEach { metric ->
            assertNotNull("$metric 应当照列（不再隐藏）", entryOf(resolved, metric))
        }
        // 其余项照旧（心率 / 血氧 / 步数 / 睡眠 / 电量 / 设备信息 …）
        assertNotNull(entryOf(resolved, MetricClass.STEPS))
        assertNotNull(entryOf(resolved, MetricClass.HEART_RATE))
    }

    @Test
    fun `没有任何候选时仍是完整的指标全集`() {
        val resolved = resolveCardEntries(emptyList(), emptyList())
        assertEquals(MetricClass.entries.size, resolved.size)
        assertEquals(MetricClass.entries.toSet(), resolved.map { it.metric }.toSet())
    }

    @Test
    fun `血压本轮取不到数据因此落进折叠行`() {
        // ⚠⚠ 所有者口径：血压**要进折叠行** ⇒ 条目**照常生成**，`value == null`
        //   ⇒ `hasData == false` ⇒ 卡片的 `partition { it.hasData }`
        //   ⇒ **自动落进「N 项无数据」折叠行**（⚠ 取不到就收起，绝不编数据）。
        val resolved = resolveCardEntries(emptyList(), emptyList())

        val bloodPressure = entryOf(resolved, MetricClass.BLOOD_PRESSURE)
        assertNotNull("血压应当照常生成条目（进折叠行）", bloodPressure)
        assertNull(bloodPressure?.value)
        assertFalse(bloodPressure?.hasData == true)
    }

    @Test
    fun `步数设备有数时显示设备名`() {
        val device = listOf(WearMetricEntry(MetricClass.STEPS, "8123", source = "JRing"))
        val phone = listOf(
            WearMetricEntry(MetricClass.STEPS, "1200", source = "本机计步器", sourceId = phoneSteps),
        )

        val steps = entryOf(resolveCardEntries(device, phone), MetricClass.STEPS)

        assertEquals("8123", steps?.value)
        assertEquals("JRing", steps?.source)
    }

    @Test
    fun `表没报步数时手机步数仍是候选人`() {
        // 所有者场景的反面：手机带在身上、表没报步数 ⇒ 卡里必须显示手机的步数 + 计步来源，
        // 而不是「无数据」（这就是候选不能跟着删的原因）。
        val device = listOf(WearMetricEntry(MetricClass.STEPS, null, source = "JRing"))
        val phone = listOf(
            WearMetricEntry(MetricClass.STEPS, "1200", source = "本机计步器", sourceId = phoneSteps),
        )

        val steps = entryOf(resolveCardEntries(device, phone), MetricClass.STEPS)

        assertEquals("1200", steps?.value)
        assertEquals("本机计步器", steps?.source)
    }

    @Test
    fun `两端都没有步数时才显示无数据`() {
        val device = listOf(WearMetricEntry(MetricClass.STEPS, null, source = "JRing"))
        val phone = listOf(WearMetricEntry(MetricClass.STEPS, null, source = "本机计步器", sourceId = phoneSteps))

        val steps = entryOf(resolveCardEntries(device, phone), MetricClass.STEPS)

        assertNull(steps?.value)
        assertNull(steps?.source)
    }
}
