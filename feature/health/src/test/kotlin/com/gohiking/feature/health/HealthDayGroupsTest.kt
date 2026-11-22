package com.gohiking.feature.health

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * **按天分组**（[buildDayGroups]）与**按天条目**（[buildDayEntries]）的行为断言。
 *
 * ⚠ 核心口径：手表的分钟块一次能拉回 **6 天** ⇒ 全画一张图会把今天压成最右边一条细线
 * ⇒ 必须**按天分组**，且每页只显示那天。
 */
class HealthDayGroupsTest {

    /** 今天的 00:00（本地时区）的毫秒。 */
    private val todayStart: Long = LocalDate.now()
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private fun sample(atMs: Long, value: Double, capability: HealthCapability = HealthCapability.HEART_RATE) =
        HealthSample(
            capability = capability,
            value = value,
            measuredAtMs = atMs,
            receivedAtMs = atMs,
            origin = SampleOrigin.DEVICE_SNAPSHOT,
            sourceId = "WEARABLE|huawei-watch|w1|heart-rate",
            sourceName = "HUAWEI WATCH GT 3 Pro",
        )

    // ------------------------------------------------------------------ buildDayGroups

    @Test
    fun `按本地日期分组 今天在前`() {
        val twoDaysAgo = todayStart - 2 * 24 * 3600_000L
        val groups = buildDayGroups(
            stored = mapOf(
                HealthCapability.HEART_RATE to listOf(
                    sample(todayStart, 70.0),
                    sample(twoDaysAgo, 60.0),
                ),
            ),
            live = emptyMap(),
        )

        assertEquals(2, groups.size)
        assertEquals(LocalDate.now(), groups[0].day)
        assertTrue("今天应排在最前", groups[0].day.isAfter(groups[1].day))
    }

    @Test
    fun `同一天的多条样本归到同一组并按时刻排序`() {
        val groups = buildDayGroups(
            stored = mapOf(
                HealthCapability.HEART_RATE to listOf(
                    sample(todayStart + 120_000, 72.0),
                    sample(todayStart, 70.0),
                ),
            ),
            live = emptyMap(),
        )

        assertEquals(1, groups.size)
        val samples = groups[0].samples.getValue(HealthCapability.HEART_RATE)
        assertEquals(2, samples.size)
        assertEquals(70.0, requireNotNull(samples[0].value), 1e-9)
        assertEquals(72.0, requireNotNull(samples[1].value), 1e-9)
    }

    @Test
    fun `实时缓冲与库里的历史合并 同一时刻以实时为准`() {
        val groups = buildDayGroups(
            stored = mapOf(HealthCapability.HEART_RATE to listOf(sample(todayStart, 70.0))),
            live = mapOf(HealthCapability.HEART_RATE to listOf(sample(todayStart, 99.0))),
        )

        val samples = groups[0].samples.getValue(HealthCapability.HEART_RATE)
        assertEquals(1, samples.size)
        assertEquals(99.0, requireNotNull(samples[0].value), 1e-9)
    }

    @Test
    fun `同一时刻 窗口行不被实时分钟行顶掉`() {
        // ⚠⚠ 两类行会**撞键**：窗口行的时刻 = **窗口起点**，实时分钟行的时刻 = **那一分钟的分钟头**
        //   ⇒ 同一分钟完全相同 ⇒ 若「后到的覆盖先到的」⇒ 实时分钟行（会话累计值）顶掉窗口行
        //   ⇒ 那个窗口从落库口径里消失 ⇒ 当天合计变小、曲线取不到窗口行。
        val windowRow = HealthSample(
            capability = HealthCapability.STEPS,
            value = 25.0,
            measuredAtMs = todayStart,
            receivedAtMs = todayStart,
            origin = SampleOrigin.DEVICE_SNAPSHOT,
            sourceId = "WEARABLE|huawei-watch|w1|steps",
            windowStartMs = todayStart,
            windowEndMs = todayStart + 30 * 60_000L,
            sampleCount = 30,
        )
        val liveMinuteRow = HealthSample(
            capability = HealthCapability.STEPS,
            value = 1200.0, // ⚠ 会话累计值
            measuredAtMs = todayStart,
            receivedAtMs = todayStart,
            origin = SampleOrigin.DEVICE_SNAPSHOT,
            sourceId = "WEARABLE|huawei-watch|w1|steps",
        )

        val groups = buildDayGroups(
            stored = mapOf(HealthCapability.STEPS to listOf(windowRow)),
            live = mapOf(HealthCapability.STEPS to listOf(liveMinuteRow)),
        )

        val samples = groups[0].samples.getValue(HealthCapability.STEPS)
        assertEquals(1, samples.size)
        // ⚠⚠ **窗口行必须活下来**（它才是落库口径 = 当天合计 / 曲线的口径）
        assertEquals(25.0, requireNotNull(samples[0].value), 1e-9)
        assertTrue("必须是窗口行", samples[0].isWindowRow())
        assertEquals(25.0, requireNotNull(dayTotalOf(samples)), 1e-9)
    }

    @Test
    fun `没有样本时分组为空`() {
        assertTrue(buildDayGroups(emptyMap(), emptyMap()).isEmpty())
    }

    // ------------------------------------------------------------------ buildDayEntries

    @Test
    fun `按天条目取该天最后一条的值`() {
        val groups = buildDayGroups(
            stored = mapOf(
                HealthCapability.HEART_RATE to listOf(
                    sample(todayStart, 70.0),
                    sample(todayStart + 60_000, 80.0),
                ),
            ),
            live = emptyMap(),
        )

        val entries = buildDayEntries(group = groups[0], display = MetricDisplay())
        val heartRate = entries.first { it.metric.name == "HEART_RATE" }

        assertEquals("80", heartRate.value)
    }

    @Test
    fun `今天这一页照样给值 不看设备连没连`() {
        val groups = buildDayGroups(
            stored = mapOf(HealthCapability.HEART_RATE to listOf(sample(todayStart, 70.0))),
            live = emptyMap(),
        )

        // ⚠⚠ **没有连接状态这个入参**（PRD `F-WEAR-44` ⑥）：已落库的读数与连没连无关
        val entries = buildDayEntries(group = groups[0], display = MetricDisplay())

        assertEquals("70", entries.first { it.metric.name == "HEART_RATE" }.value)
    }
}
