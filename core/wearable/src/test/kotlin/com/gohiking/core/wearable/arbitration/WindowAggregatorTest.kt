package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **输出颗粒度 + 窗口聚合器**（PRD v1.43 §6.11.3.1 / DEV §9.3 **D-115**）的行为断言。
 *
 * 覆盖：墙钟对齐、窗口定稿时机、四种聚合语义、迟到样本、来源隔离、设置覆盖与恢复缺省。
 *
 * ⚠ 时间全部由参数传入 ⇒ 用例完全确定。
 */
class WindowAggregatorTest {

    /** 固定基准时刻（**整点**，便于对齐计算）。 */
    private val t0 = 1_758_240_000_000L // 2026-09-30T00:00:00Z

    private fun at(offsetMs: Long) = t0 + offsetMs

    // ------------------------------------------------------------------ 墙钟对齐

    @Test
    fun `窗口按墙钟对齐 不是第一条样本起算`() {
        val granularity = Granularity.THIRTY_MINUTES
        // ⚠ 起点落在窗口中段 ⇒ 起点必须**回退**到窗口边界
        assertEquals(t0, granularity.windowStartOf(at(5 * 60_000L)))
        assertEquals(t0 + granularity.windowMs, granularity.windowStartOf(at(30 * 60_000L)))
        assertEquals(t0 + 2 * granularity.windowMs, granularity.windowStartOf(at(61 * 60_000L)))
    }

    @Test
    fun `同一窗口内的样本聚成一行 跨窗口边界分成两行`() {
        val aggregator = WindowAggregator()
        // 两条在同一个 1 分钟窗口内（t0 与 t0+10s）
        assertTrue(aggregator.accept(MetricClass.HEART_RATE, "src", 70.0, at(0)).isEmpty())
        assertTrue(aggregator.accept(MetricClass.HEART_RATE, "src", 80.0, at(10_000)).isEmpty())

        // 第三条落在**下一个**窗口 ⇒ 产出上一窗口的定稿
        val finalized = aggregator.accept(MetricClass.HEART_RATE, "src", 90.0, at(60_000))

        assertEquals(1, finalized.size)
        val window = finalized.single()
        assertEquals(t0, window.windowStartMs)
        assertEquals(t0 + 60_000L, window.windowEndMs)
        // ⚠ 均值 = (70 + 80) / 2
        assertEquals(75.0, requireNotNull(window.value), 1e-9)
        assertEquals(2, window.sampleCount)
        assertEquals(70.0, requireNotNull(window.min), 1e-9)
        assertEquals(80.0, requireNotNull(window.max), 1e-9)
    }

    @Test
    fun `窗口未结束不产出 定稿只在下一个窗口到来时发生`() {
        val aggregator = WindowAggregator()
        repeat(5) { i ->
            assertTrue(
                "同一窗口内不该产出定稿",
                aggregator.accept(MetricClass.HEART_RATE, "src", 70.0 + i, at(i * 1_000L)).isEmpty(),
            )
        }
        assertNotNull("进行中的窗口应当可查", aggregator.currentWindow(MetricClass.HEART_RATE, "src"))
    }

    // ------------------------------------------------------------------ 聚合语义

    @Test
    fun `MEAN 取均值并保留最高最低`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.HEART_RATE, "src", 60.0, at(0))
        aggregator.accept(MetricClass.HEART_RATE, "src", 90.0, at(10_000))
        aggregator.accept(MetricClass.HEART_RATE, "src", 75.0, at(20_000))
        val window = aggregator.accept(MetricClass.HEART_RATE, "src", 80.0, at(60_000)).single()

        assertEquals(75.0, requireNotNull(window.value), 1e-9)
        assertEquals(60.0, requireNotNull(window.min), 1e-9)
        assertEquals(90.0, requireNotNull(window.max), 1e-9)
    }

    @Test
    fun `SUM_DELTA 取增量之和 不是累计值`() {
        val aggregator = WindowAggregator()
        // 累计值 100 → 130 → 160 ⇒ 增量 = 30 + 30 = 60（**不是** 160）
        aggregator.accept(MetricClass.STEPS, "src", 100.0, at(0))
        aggregator.accept(MetricClass.STEPS, "src", 130.0, at(10_000))
        aggregator.accept(MetricClass.STEPS, "src", 160.0, at(20_000))
        val window = aggregator.accept(MetricClass.STEPS, "src", 190.0, at(60_000)).single()

        assertEquals(60.0, requireNotNull(window.value), 1e-9) // 30 + 30
        // ⚠ 累计值的「最高 / 最低」没有解释力 ⇒ 不给
        assertNull(window.min)
        assertNull(window.max)
    }

    @Test
    fun `SUM_DELTA 的基线跨窗口延续 每分钟一条样本时增量不归零`() {
        val aggregator = WindowAggregator()
        // ⚠ 1 分钟窗口、每分钟一条累计值：若基线不跨窗口延续 ⇒ 每个窗口增量 = 0 ⇒ 步数永远是 0
        aggregator.accept(MetricClass.STEPS, "src", 100.0, at(0))
        val w1 = aggregator.accept(MetricClass.STEPS, "src", 130.0, at(60_000)).single()
        val w2 = aggregator.accept(MetricClass.STEPS, "src", 160.0, at(120_000)).single()

        // 第一段的增量 = 0（**全链路第一条样本没有基线** ⇒ 无从得知）
        assertEquals(0.0, requireNotNull(w1.value), 1e-9)
        // 第二段 = 160 - 130 = 30（基线来自上一窗口 ⇒ 跨窗口延续生效）
        assertEquals(30.0, requireNotNull(w2.value), 1e-9)
    }

    // 审查修复：SPC-4-02 可累加量的窗口值必须取**增量之和**（不是累计值）
    @Test
    fun `SUM_DELTA 对活动距离与活动卡路里同样取增量之和`() {
        // ⚠ 规格：PRD F-WEAR-46 ④ / F-WEAR-47 ③ —— 窗口值取**增量之和**（不是累计值）
        //   ⇒ 累计值 1000 → 1300 → 1600 ⇒ 窗口值 = 300 + 300 = 600（**不是** 1600）
        listOf(MetricClass.DISTANCE, MetricClass.CALORIES).forEach { metric ->
            val aggregator = WindowAggregator()
            aggregator.accept(metric, "src", 1_000.0, at(0))
            aggregator.accept(metric, "src", 1_300.0, at(10_000))
            aggregator.accept(metric, "src", 1_600.0, at(20_000))
            val window = aggregator.accept(metric, "src", 1_900.0, at(60_000)).single()

            assertEquals("$metric 的窗口值必须是增量之和", 600.0, requireNotNull(window.value), 1e-9)
            // ⚠ 累计值的「最高 / 最低」没有解释力 ⇒ 不给
            assertNull("$metric 不给最高", window.min)
            assertNull("$metric 不给最低", window.max)
        }
    }

    // 审查修复：STD-4-05 D-115 ⑨「部分聚合与定稿一致」
    @Test
    fun `部分聚合与定稿一致 同一窗口同一批样本`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.HEART_RATE, "src", 60.0, at(0))
        aggregator.accept(MetricClass.HEART_RATE, "src", 90.0, at(10_000))
        // ⚠ 窗口内的**最后一条**样本
        aggregator.accept(MetricClass.HEART_RATE, "src", 80.0, at(20_000))
        val partial = requireNotNull(aggregator.currentWindow(MetricClass.HEART_RATE, "src"))

        // ⚠ 下一个窗口的样本到来 ⇒ 上一窗口定稿
        val finalized = aggregator.accept(MetricClass.HEART_RATE, "src", 70.0, at(60_000)).single()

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

    @Test
    fun `部分聚合与定稿一致 可累加量也相等`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.STEPS, "src", 100.0, at(0))
        aggregator.accept(MetricClass.STEPS, "src", 130.0, at(10_000))
        val partial = requireNotNull(aggregator.currentWindow(MetricClass.STEPS, "src"))

        val finalized = aggregator.accept(MetricClass.STEPS, "src", 160.0, at(60_000)).single()

        assertEquals(
            "同一窗口：增量之和相等",
            requireNotNull(finalized.value),
            requireNotNull(partial.value),
            1e-9,
        )
    }

    @Test
    fun `LATEST 取窗口内最后一个`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.BATTERY, "src", 80.0, at(0))
        aggregator.accept(MetricClass.BATTERY, "src", 75.0, at(10_000))
        val window = aggregator.accept(MetricClass.BATTERY, "src", 70.0, at(60_000)).single()

        // ⚠ 被定稿的是**前一个**窗口 ⇒ 取的是 75（不是下一个窗口的 70）
        assertEquals(75.0, requireNotNull(window.value), 1e-9)
        assertEquals(2, window.sampleCount)
    }

    @Test
    fun `NONE 不聚合 每条样本原样透传`() {
        val aggregator = WindowAggregator()
        val out = aggregator.accept(MetricClass.SLEEP, "src", 42.0, at(0))

        assertEquals(1, out.size)
        assertEquals(42.0, requireNotNull(out.single().value), 1e-9)
        assertEquals(1, out.single().sampleCount)
    }

    // ------------------------------------------------------------------ 迟到样本

    @Test
    fun `迟到样本被丢弃且计数`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.HEART_RATE, "src", 70.0, at(120_000))
        // ⚠ 回到更早的窗口 ⇒ 迟到
        val out = aggregator.accept(MetricClass.HEART_RATE, "src", 60.0, at(0))

        assertTrue("迟到样本不产出", out.isEmpty())
        assertEquals(1, aggregator.droppedLateSamples)
    }

    @Test
    fun `没有值的样本整条忽略`() {
        val aggregator = WindowAggregator()
        // ⚠ null = 该源没报这个量（≠ 值是 0）⇒ 连窗口都不推进
        assertTrue(aggregator.accept(MetricClass.HEART_RATE, "src", null, at(0)).isEmpty())
        assertNull(aggregator.currentWindow(MetricClass.HEART_RATE, "src"))
    }

    // ------------------------------------------------------------------ 来源隔离

    @Test
    fun `不同来源互不混合`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.HEART_RATE, "srcA", 70.0, at(0))
        aggregator.accept(MetricClass.HEART_RATE, "srcB", 90.0, at(0))

        val a = requireNotNull(aggregator.currentWindow(MetricClass.HEART_RATE, "srcA"))
        val b = requireNotNull(aggregator.currentWindow(MetricClass.HEART_RATE, "srcB"))

        // ⚠ 绝不跨源平均（PRD F-WEAR-27）
        assertEquals(70.0, requireNotNull(a.value), 1e-9)
        assertEquals(90.0, requireNotNull(b.value), 1e-9)
    }

    // ------------------------------------------------------------------ 设置

    @Test
    fun `颗粒度缺省表 运动 1 分钟 日常 30 分钟`() {
        val settings = GranularitySettings()

        assertEquals(Granularity.ONE_MINUTE, settings.granularityOf(MetricClass.HEART_RATE, GranularityScenario.SPORT))
        assertEquals(
            Granularity.THIRTY_MINUTES,
            settings.granularityOf(MetricClass.HEART_RATE, GranularityScenario.AMBIENT),
        )
        assertEquals(Granularity.ONE_MINUTE, settings.granularityOf(MetricClass.STEPS, GranularityScenario.SPORT))
        assertEquals(Granularity.THIRTY_MINUTES, settings.granularityOf(MetricClass.STEPS, GranularityScenario.AMBIENT))
        // ⚠ 慢变量两套都细（它不涨存储成本）
        assertEquals(Granularity.ONE_MINUTE, settings.granularityOf(MetricClass.BATTERY, GranularityScenario.AMBIENT))
    }

    @Test
    fun `覆盖生效 恢复缺省 全恢复`() {
        var settings = GranularitySettings()
        settings = settings.withOverride(MetricClass.HEART_RATE, GranularityScenario.AMBIENT, Granularity.ONE_MINUTE)

        assertEquals(
            Granularity.ONE_MINUTE,
            settings.granularityOf(MetricClass.HEART_RATE, GranularityScenario.AMBIENT),
        )
        assertTrue(settings.isOverridden(MetricClass.HEART_RATE, GranularityScenario.AMBIENT))
        // ⚠ 另一场景不受影响
        assertEquals(Granularity.ONE_MINUTE, settings.granularityOf(MetricClass.HEART_RATE, GranularityScenario.SPORT))
        assertTrue(!settings.isOverridden(MetricClass.HEART_RATE, GranularityScenario.SPORT))

        settings = settings.reset(MetricClass.HEART_RATE, GranularityScenario.AMBIENT)
        assertEquals(
            Granularity.THIRTY_MINUTES,
            settings.granularityOf(MetricClass.HEART_RATE, GranularityScenario.AMBIENT),
        )
        assertTrue(!settings.isOverridden(MetricClass.HEART_RATE, GranularityScenario.AMBIENT))
    }

    @Test
    fun `覆盖后聚合真的按新窗口走`() {
        val settings = GranularitySettings().withOverride(
            MetricClass.HEART_RATE,
            GranularityScenario.SPORT,
            Granularity.THIRTY_MINUTES,
        )
        val aggregator = WindowAggregator(settings, GranularityScenario.SPORT)

        aggregator.accept(MetricClass.HEART_RATE, "src", 70.0, at(0))
        // ⚠ 30 秒后仍在同一个 30 分钟窗口里 ⇒ 不定稿
        assertTrue(aggregator.accept(MetricClass.HEART_RATE, "src", 80.0, at(30_000)).isEmpty())
        val window = requireNotNull(aggregator.currentWindow(MetricClass.HEART_RATE, "src"))
        assertEquals(75.0, requireNotNull(window.value), 1e-9)
        assertEquals(t0 + Granularity.THIRTY_MINUTES.windowMs, window.windowEndMs)
    }

    @Test
    fun `重置清空窗口与基线`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.STEPS, "src", 100.0, at(0))
        aggregator.accept(MetricClass.HEART_RATE, "src", 60.0, at(0))

        aggregator.reset()

        assertNull(aggregator.currentWindow(MetricClass.STEPS, "src"))
        assertEquals(0, aggregator.droppedLateSamples)
    }
}
