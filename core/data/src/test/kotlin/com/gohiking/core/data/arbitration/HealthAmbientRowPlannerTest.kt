package com.gohiking.core.data.arbitration

import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.GranularitySettings
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **常态落库行的形状**（PRD `F-WEAR-42`「落库只存聚合行」；DEV §9.3 **D-115** ⑦⑧）。
 *
 * ## 钉死什么（2026-11-19 真机落库排查 ⇒ 所有者要求）
 *
 * 1. **落库行的窗口列必须非空** —— `windowStartMs` / `windowEndMs` / `sampleCount` 等
 *    ⇒ 界面才能按窗口切段（缺测处断线）；
 * 2. **行数 = 窗口数，不是样本数** —— 60 条分钟样本落在 2 个 30 分钟窗口 ⇒ **2 行**；
 * 3. **行的值 = 窗口聚合值**（率值取均值、可累加量取增量之和）；
 * 4. ⚠ **原始行落不进来**（不是窗口行 ⇒ `toAmbientRow` 返回 null ⇒ 结构上保证）。
 *
 * ⚠ 生产与单测**共用** [AmbientRowPlanner] ⇒ 这里断言的形状就是真机落库的形状。
 */
class HealthAmbientRowPlannerTest {

    /** 固定基准时刻（**整点且对齐 30 分钟**）。 */
    private val t0 = 1_758_240_000_000L // 2026-09-30T00:00:00Z

    private fun at(offsetMs: Long) = t0 + offsetMs

    private val sourceId = "WEARABLE|huawei-watch|dev-1|heart-rate"

    /** 造一个规划器（缺省 = 日常套 ⇒ 30 分钟窗口）。 */
    private fun planner(
        settings: GranularitySettings = GranularitySettings(),
    ) = AmbientRowPlanner(settings, GranularityScenario.AMBIENT)

    /** 收一条心率样本（**出口值**）。 */
    private fun AmbientRowPlanner.hr(
        value: Double,
        atMs: Long,
        source: String = sourceId,
    ): List<HealthSample> = accept(
        metric = MetricClass.HEART_RATE,
        capability = HealthCapability.HEART_RATE,
        sourceId = source,
        sourceName = "表",
        value = value,
        measuredAtMs = atMs,
    )

    /** 出口值 ⇒ **落库行**（真正进库的那一份）。 */
    private fun AmbientRowPlanner.rows(values: List<HealthSample>): List<HealthSampleEntity> =
        toRows(values)

    // ------------------------------------------------------------------ 窗口列非空

    @Test
    fun `落库行的窗口列必须非空`() {
        val planner = planner()
        // 第一个窗口里的两条样本
        assertTrue(planner.hr(70.0, at(0)).isEmpty())
        assertTrue(planner.hr(80.0, at(60_000)).isEmpty())

        // ⚠ 第三个样本落进**下一个窗口** ⇒ 前一个窗口定稿 ⇒ 产出一行
        val rows = planner.rows(planner.hr(90.0, at(1_800_000)))

        assertEquals(1, rows.size)
        val row = rows.single()
        // ⚠⚠ **窗口五列必须非空**（这就是「只存聚合行」的形状）
        assertNotNull("windowStartMs 不能为空", row.windowStartMs)
        assertNotNull("windowEndMs 不能为空", row.windowEndMs)
        assertNotNull("sampleCount 不能为空", row.sampleCount)
        assertEquals(t0, requireNotNull(row.windowStartMs))
        assertEquals(t0 + Granularity.THIRTY_MINUTES.windowMs, requireNotNull(row.windowEndMs))
        assertEquals(2, requireNotNull(row.sampleCount))
        // ⚠ 均值窗口才有最高 / 最低
        assertEquals(70.0, requireNotNull(row.minValue), 1e-9)
        assertEquals(80.0, requireNotNull(row.maxValue), 1e-9)
        // ⚠ 时间戳 = 窗口起点（按天分组靠它）
        assertEquals(t0, row.timestamp)
        // ⚠ 常态行：不挂行程
        assertNull(row.tripId)
        // ⚠ 来源两列都在（多源并存时不混算）
        assertEquals(sourceId, row.sourceId)
        assertEquals("表", row.sourceName)
    }

    @Test
    fun `不是窗口行的值落不进来`() {
        // ⚠ 一个**没有窗口列**的值（原始样本形态）⇒ 落库行 = null
        //   ⇒ 「落库只存聚合行」是**结构上**保证的（PRD F-WEAR-42）
        val raw = HealthSample(
            capability = HealthCapability.HEART_RATE,
            value = 70.0,
            measuredAtMs = t0,
            receivedAtMs = t0,
            origin = com.gohiking.core.wearable.domain.SampleOrigin.DEVICE_STREAM,
        )
        assertNull(raw.toAmbientRow())

        // ⚠ 窗口行 ⇒ 落库行非空
        val windowed = raw.copy(windowStartMs = t0, windowEndMs = t0 + 60_000, sampleCount = 1)
        assertNotNull(windowed.toAmbientRow())
    }

    @Test
    fun `窗口起止不成对时落不进来`() {
        // ⚠ 审查修复：STD-6-10 —— **只有窗口起点、没有窗口终点** ⇒ 半截窗口 ⇒ 不落
        //   （那一行代表多长时间说不清 ⇒ 界面按窗口切段会切错）
        val half = HealthSample(
            capability = HealthCapability.HEART_RATE,
            value = 70.0,
            measuredAtMs = t0,
            receivedAtMs = t0,
            origin = com.gohiking.core.wearable.domain.SampleOrigin.DEVICE_STREAM,
            windowStartMs = t0,
        )
        assertNull(half.toAmbientRow())
    }

    // ------------------------------------------------------------------ 行数 = 窗口数

    @Test
    fun `行数等于窗口数 不是样本数`() {
        val planner = planner()
        val rows = mutableListOf<HealthSampleEntity>()

        // ⚠ **60 条分钟样本**（跨 2 个 30 分钟窗口）
        for (minute in 0 until 60) {
            rows += planner.rows(planner.hr(60.0 + minute, at(minute * 60_000L)))
        }
        // ⚠ 再来一条落在**第三个窗口**的样本 ⇒ 把第二个窗口也定稿
        rows += planner.rows(planner.hr(70.0, at(2 * Granularity.THIRTY_MINUTES.windowMs)))

        // ⚠⚠ **2 行**（两个窗口），**不是 61 行**（样本数）
        assertEquals(2, rows.size)
        assertEquals(t0, requireNotNull(rows[0].windowStartMs))
        assertEquals(t0 + Granularity.THIRTY_MINUTES.windowMs, requireNotNull(rows[1].windowStartMs))
        // ⚠ 窗口内样本条数 = 30 / 30
        assertEquals(30, requireNotNull(rows[0].sampleCount))
        assertEquals(30, requireNotNull(rows[1].sampleCount))
        // ⚠ 行数 ≠ 样本数（这条断言是本测试存在的理由）
        assertTrue("行数必须是窗口数，不是样本数", rows.size < 61)
    }

    @Test
    fun `1 分钟颗粒度下行数等于分钟窗口数`() {
        val settings = GranularitySettings().withOverride(
            MetricClass.HEART_RATE,
            GranularityScenario.AMBIENT,
            Granularity.ONE_MINUTE,
        )
        val planner = planner(settings)
        val rows = mutableListOf<HealthSampleEntity>()

        // ⚠ 5 分钟样本，每分钟一条 ⇒ 1 分钟窗口 ⇒ 5 个窗口（最后 1 个还在进行中 ⇒ 不落库）
        for (minute in 0 until 5) {
            rows += planner.rows(planner.hr(60.0 + minute, at(minute * 60_000L)))
        }

        // ⚠ 前 4 个窗口已定稿（最后 1 个还没结束 ⇒ 不落库）
        assertEquals(4, rows.size)
        assertEquals(
            Granularity.ONE_MINUTE.windowMs,
            requireNotNull(rows[0].windowEndMs) - requireNotNull(rows[0].windowStartMs),
        )
        assertEquals(1, requireNotNull(rows[0].sampleCount))
    }

    // ------------------------------------------------------------------ 聚合语义

    @Test
    fun `率值类取均值 可累加类取增量之和`() {
        val planner = planner()
        // 心率：两个样本 ⇒ 均值
        planner.hr(70.0, at(0))
        planner.hr(80.0, at(60_000))
        val hr = planner.rows(planner.hr(90.0, at(1_800_000))).single()

        assertEquals(75.0, hr.value, 1e-9)

        // ⚠ 步数（可累加量）：累计值 100 → 130 ⇒ 窗口增量 = 30（**不是** 130）
        val steps = planner.accept(
            metric = MetricClass.STEPS,
            capability = HealthCapability.STEPS,
            sourceId = "src|steps",
            sourceName = null,
            value = 100.0,
            measuredAtMs = at(0),
        )
        assertTrue(steps.isEmpty())
        planner.accept(
            metric = MetricClass.STEPS,
            capability = HealthCapability.STEPS,
            sourceId = "src|steps",
            sourceName = null,
            value = 130.0,
            measuredAtMs = at(60_000),
        )
        val stepRow = planner.rows(
            planner.accept(
                metric = MetricClass.STEPS,
                capability = HealthCapability.STEPS,
                sourceId = "src|steps",
                sourceName = null,
                value = 160.0,
                measuredAtMs = at(1_800_000),
            ),
        ).single()

        assertEquals(30.0, stepRow.value, 1e-9)
        // ⚠ 累计量的「最高 / 最低」没有解释力 ⇒ 不给
        assertNull(stepRow.minValue)
        assertNull(stepRow.maxValue)
    }

    // ------------------------------------------------------------------ 窗口对齐

    @Test
    fun `窗口按墙钟对齐 起点落在整刻`() {
        val planner = planner()
        // ⚠ 05:07 的样本 ⇒ 窗口起点回退到 05:00
        planner.hr(70.0, at(7 * 60_000L))
        val row = planner.rows(planner.hr(80.0, at(30 * 60_000L))).single()

        assertEquals(t0, requireNotNull(row.windowStartMs))
        assertEquals(t0 + Granularity.THIRTY_MINUTES.windowMs, requireNotNull(row.windowEndMs))
    }

    // ------------------------------------------------------------------ 迟到样本

    @Test
    fun `迟到样本被丢弃且计数可见`() {
        val planner = planner()
        planner.hr(70.0, at(1_800_000))
        assertEquals(0, planner.droppedLateSamples)

        // ⚠ 回到更早的窗口 ⇒ 迟到 ⇒ 丢弃（不混进当前窗口）
        val rows = planner.rows(planner.hr(60.0, at(0)))

        assertTrue("迟到样本不产出行", rows.isEmpty())
        // ⚠ **计数必须可见**（静默丢 = 数据看起来完整、其实是假的）
        assertEquals(1, planner.droppedLateSamples)
    }

    // ------------------------------------------------------------------ 颗粒度可配

    @Test
    fun `换颗粒度只影响新数据 旧行不动`() {
        val planner = planner()
        planner.hr(70.0, at(0))
        val row = planner.rows(planner.hr(80.0, at(1_800_000))).single()
        assertEquals(
            Granularity.THIRTY_MINUTES.windowMs,
            requireNotNull(row.windowEndMs) - requireNotNull(row.windowStartMs),
        )

        // ⚠ 用户把颗粒度改成 1 分钟
        planner.applySettings(
            GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.AMBIENT,
                Granularity.ONE_MINUTE,
            ),
        )

        // ⚠ **旧行不动**
        assertEquals(
            Granularity.THIRTY_MINUTES.windowMs,
            requireNotNull(row.windowEndMs) - requireNotNull(row.windowStartMs),
        )
        assertEquals(t0, requireNotNull(row.windowStartMs))
        // ⚠ 新数据按新颗粒度走
        assertEquals(Granularity.ONE_MINUTE, planner.granularityOf(MetricClass.HEART_RATE))
    }

    // ------------------------------------------------------------------ 出口 = 落库同一个来源

    @Test
    fun `出口值与落库行来自同一个窗口`() {
        val planner = planner()
        planner.hr(70.0, at(0))
        val values = planner.hr(80.0, at(1_800_000))
        val rows = planner.rows(values)

        // ⚠ 出口值与落库行**逐项一致**（同一出口 ⇒ 界面与库里不会打架）
        assertEquals(1, values.size)
        assertEquals(1, rows.size)
        assertEquals(values.single().windowStartMs, rows.single().windowStartMs)
        assertEquals(values.single().windowEndMs, rows.single().windowEndMs)
        assertEquals(values.single().sampleCount, rows.single().sampleCount)
        assertEquals(requireNotNull(values.single().value), rows.single().value, 1e-9)
        // ⚠ 定稿值**不是**进行中
        assertTrue(!values.single().inProgress)
    }
}
