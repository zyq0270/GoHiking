package com.gohiking.feature.recording

import com.gohiking.core.designsystem.component.wear.WearMetricEntry
import com.gohiking.core.designsystem.component.wear.WearPhoneChannel
import com.gohiking.core.designsystem.component.wear.wearPhoneSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 记录页指标卡的「选源 + 显示筛选」（所有者 2026-11-19 定）。
 *
 * 两条口径一起验：
 * - 「别处已展示」的项**不渲染**（recstats 已经列过，卡片再列就是重复）；
 * - 但它们的**手机候选照旧参与仲裁** —— 尤其步数：表没报步数时不能退化成「无数据」。
 */
class WearDeviceCardEntriesTest {

    private val phoneSteps = wearPhoneSourceId(WearPhoneChannel.STEP_COUNTER)
    private val phoneGps = wearPhoneSourceId(WearPhoneChannel.GPS)

    private fun entryOf(entries: List<WearMetricEntry>, metric: MetricClass): WearMetricEntry? =
        entries.firstOrNull { it.metric == metric }

    @Test
    fun `recstats 那五项不出现在卡片里`() {
        // 设备侧也在报海拔 / 气压 ⇒ 依然不列：这五项整块由 recstats 负责，卡里不重复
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

        val resolved = resolveCardEntries(device, phone, RECSTAT_METRICS)

        for (metric in RECSTAT_METRICS) {
            assertNull("$metric 已由 recstats 展示，卡片不应再列", entryOf(resolved, metric))
        }
        // 其余项照旧（心率 / 血氧 / 步数 / 睡眠 / 电量 / 设备信息 …）
        assertNotNull(entryOf(resolved, MetricClass.STEPS))
        assertNotNull(entryOf(resolved, MetricClass.HEART_RATE))
    }

    @Test
    fun `不传 hiddenMetrics 时仍是完整的指标全集`() {
        val resolved = resolveCardEntries(emptyList(), emptyList(), emptySet())
        assertEquals(MetricClass.entries.size, resolved.size)
        assertEquals(MetricClass.entries.toSet(), resolved.map { it.metric }.toSet())
    }

    @Test
    fun `步数设备有数时显示设备名`() {
        val device = listOf(WearMetricEntry(MetricClass.STEPS, "8123", source = "JRing"))
        val phone = listOf(
            WearMetricEntry(MetricClass.STEPS, "1200", source = "本机计步器", sourceId = phoneSteps),
        )

        val steps = entryOf(resolveCardEntries(device, phone, RECSTAT_METRICS), MetricClass.STEPS)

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

        val steps = entryOf(resolveCardEntries(device, phone, RECSTAT_METRICS), MetricClass.STEPS)

        assertEquals("1200", steps?.value)
        assertEquals("本机计步器", steps?.source)
    }

    @Test
    fun `两端都没有步数时才显示无数据`() {
        val device = listOf(WearMetricEntry(MetricClass.STEPS, null, source = "JRing"))
        val phone = listOf(WearMetricEntry(MetricClass.STEPS, null, source = "本机计步器", sourceId = phoneSteps))

        val steps = entryOf(resolveCardEntries(device, phone, RECSTAT_METRICS), MetricClass.STEPS)

        assertNull(steps?.value)
        assertNull(steps?.source)
    }
}
