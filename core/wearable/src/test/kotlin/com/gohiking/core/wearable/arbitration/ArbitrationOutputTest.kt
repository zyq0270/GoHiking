package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **仲裁出口**（PRD `F-WEAR-40` / **`F-WEAR-48` ①**；DEV §9.3 **D-115** ①⑥）。
 *
 * 覆盖：**推流源按颗粒度合成**（1 Hz ⇒ 一个窗口一个值）、出口值的窗口五列、
 * **进行中**标记、**不编造**（没值 ⇒ 不产出）、**绝不跨源**。
 *
 * ⚠ 纯逻辑 ⇒ JVM 单测（不碰 Android / 不读系统时钟）。
 */
class ArbitrationOutputTest {

    private val t0 = 1_758_240_000_000L // 2026-09-30T00:00:00Z

    private fun at(offsetMs: Long) = t0 + offsetMs

    private val sourceId = "WEARABLE|jring|ring-1|heart-rate"

    /** 收一条心率样本（出口）。 */
    private fun ArbitrationOutput.hr(
        value: Double?,
        atMs: Long,
        source: String = sourceId,
    ) = accept(
        metric = MetricClass.HEART_RATE,
        capability = HealthCapability.HEART_RATE,
        sourceId = source,
        sourceName = "指环",
        value = value,
        timestampMs = atMs,
    )

    // ------------------------------------------------------------------ 推流源按颗粒度合成

    @Test
    fun `推流源按颗粒度合成 一个窗口一个值`() {
        // ⚠ **1 分钟窗口**（模拟戒指 1 Hz 推流）
        val output = ArbitrationOutput(
            settings = GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.AMBIENT,
                Granularity.ONE_MINUTE,
            ),
            scenario = GranularityScenario.AMBIENT,
        )

        // ⚠ 1 分钟内的 5 个样本（1 Hz ⇒ 实际 60 个，这里取 5 个）
        var out = emptyList<com.gohiking.core.wearable.domain.HealthSample>()
        for (i in 0 until 5) {
            out = out + output.hr(60.0 + i, at(i * 10_000L))
        }
        // ⚠ 还没到下一个窗口 ⇒ **没有定稿值**
        assertTrue("窗口未结束不该有定稿值", out.isEmpty())

        // ⚠ 但**进行中**的部分聚合已经有了 ⇒ 值 = 窗口内至今的均值
        val current = output.currentValue(
            metric = MetricClass.HEART_RATE,
            capability = HealthCapability.HEART_RATE,
            sourceId = sourceId,
            sourceName = "指环",
        )
        assertNotNull("进行中的窗口应当有值", current)
        assertEquals(62.0, requireNotNull(requireNotNull(current).value), 1e-9) // (60+61+62+63+64)/5
        // ⚠⚠ **必须标注「进行中」**（D-115 ⑥）
        assertTrue("进行中的值必须带 inProgress 标记", current.inProgress)
        assertEquals(5, requireNotNull(current.sampleCount))
        assertEquals(t0, requireNotNull(current.windowStartMs))
        assertEquals(t0 + Granularity.ONE_MINUTE.windowMs, requireNotNull(current.windowEndMs))
    }

    @Test
    fun `窗口结束才产出定稿值 且带完整窗口五列`() {
        val output = ArbitrationOutput(
            settings = GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.AMBIENT,
                Granularity.ONE_MINUTE,
            ),
            scenario = GranularityScenario.AMBIENT,
        )
        output.hr(70.0, at(0))
        output.hr(80.0, at(20_000))
        // ⚠ 下一个窗口的样本 ⇒ 前一个窗口定稿
        val finalized = output.hr(90.0, at(60_000))

        assertEquals(1, finalized.size)
        val value = finalized.single()
        assertEquals(75.0, requireNotNull(value.value), 1e-9)
        // ⚠ 窗口五列齐全（界面要靠它切段）
        assertEquals(t0, requireNotNull(value.windowStartMs))
        assertEquals(t0 + Granularity.ONE_MINUTE.windowMs, requireNotNull(value.windowEndMs))
        assertEquals(2, requireNotNull(value.sampleCount))
        assertEquals(70.0, requireNotNull(value.minValue), 1e-9)
        assertEquals(80.0, requireNotNull(value.maxValue), 1e-9)
        // ⚠ 定稿值**不是**进行中
        assertFalse(value.inProgress)
        // ⚠ 时刻 = 窗口起点（与落库同一口径）
        assertEquals(t0, requireNotNull(value.measuredAtMs))
        assertEquals(HealthCapability.HEART_RATE, value.capability)
        assertEquals(sourceId, value.sourceId)
    }

    // 审查修复：STD-4-05 D-115 ⑨「部分聚合与定稿一致」
    @Test
    fun `部分聚合与定稿一致 同一窗口同一批样本`() {
        val output = ArbitrationOutput(
            settings = GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.AMBIENT,
                Granularity.ONE_MINUTE,
            ),
            scenario = GranularityScenario.AMBIENT,
        )
        output.hr(70.0, at(0))
        output.hr(80.0, at(20_000))
        // ⚠ 窗口内的**最后一条**样本
        output.hr(90.0, at(40_000))

        val partial = requireNotNull(
            output.currentValue(
                metric = MetricClass.HEART_RATE,
                capability = HealthCapability.HEART_RATE,
                sourceId = sourceId,
                sourceName = "指环",
            ),
        )
        // ⚠ 下一个窗口的样本 ⇒ 前一个窗口定稿
        val finalized = output.hr(100.0, at(60_000)).single()

        assertEquals(
            "同一窗口：部分聚合值必须与定稿值相等",
            requireNotNull(finalized.value),
            requireNotNull(partial.value),
            1e-9,
        )
        assertEquals("同一窗口：样本数相等", partial.sampleCount, finalized.sampleCount)
        assertEquals("同一窗口：起点相等", partial.windowStartMs, finalized.windowStartMs)
        assertEquals("同一窗口：终点相等", partial.windowEndMs, finalized.windowEndMs)
    }

    // ------------------------------------------------------------------ 不编造 / 不跨源
    @Test
    fun `没有值的样本不产出 绝不写0冒充`() {
        val output = ArbitrationOutput(
            settings = GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.AMBIENT,
                Granularity.ONE_MINUTE,
            ),
            scenario = GranularityScenario.AMBIENT,
        )
        // ⚠ null = 设备没报这个量（≠ 值是 0）⇒ 整条忽略
        assertTrue(output.hr(null, at(0)).isEmpty())
        assertNull(
            output.currentValue(
                metric = MetricClass.HEART_RATE,
                capability = HealthCapability.HEART_RATE,
                sourceId = sourceId,
                sourceName = null,
            ),
        )
    }

    @Test
    fun `聚合绝不跨源`() {
        val output = ArbitrationOutput(
            settings = GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.AMBIENT,
                Granularity.ONE_MINUTE,
            ),
            scenario = GranularityScenario.AMBIENT,
        )
        output.hr(70.0, at(0), source = "A")
        output.hr(90.0, at(0), source = "B")

        val a = requireNotNull(output.currentValue(MetricClass.HEART_RATE, HealthCapability.HEART_RATE, "A", null))
        val b = requireNotNull(output.currentValue(MetricClass.HEART_RATE, HealthCapability.HEART_RATE, "B", null))

        // ⚠ 两个源各算各的（跨源平均 = 伪数据，F-WEAR-27）
        assertEquals(70.0, requireNotNull(a.value), 1e-9)
        assertEquals(90.0, requireNotNull(b.value), 1e-9)
        assertEquals(1, requireNotNull(a.sampleCount))
        assertEquals(1, requireNotNull(b.sampleCount))
    }

    // ------------------------------------------------------------------ 两类源

    @Test
    fun `两类源按能力判定 推流与查询各有调度入口`() {
        // ⚠ 支持按需刷新 ⇒ 按需查询型（华为表）⇒ 周期调度
        assertEquals(SourceDeliveryMode.ON_DEMAND, deliveryModeOf(supportsSnapshotRefresh = true))
        // ⚠ 不支持 ⇒ 自己推（戒指）⇒ 事件驱动
        assertEquals(SourceDeliveryMode.STREAMING, deliveryModeOf(supportsSnapshotRefresh = false))
    }
}
