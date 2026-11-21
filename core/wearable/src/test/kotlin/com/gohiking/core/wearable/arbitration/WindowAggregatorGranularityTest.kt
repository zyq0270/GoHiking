package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **窗口聚合 × 生效颗粒度**（PRD `F-WEAR-41` / `F-WEAR-43`；DEV §9.3 **D-115** ⑤⑦⑨）。
 *
 * 覆盖：墙钟对齐的边界归属、`SUM_DELTA` 的增量之和（不重复计数）、**切换颗粒度不重算历史**。
 *
 * ⚠ 时间全部由参数传入 ⇒ 用例完全确定（不读系统时钟）。
 */
class WindowAggregatorGranularityTest {

    /** 固定基准时刻（**整点且对齐 30 分钟**，便于对齐计算）。 */
    private val t0 = 1_758_240_000_000L // 2026-09-30T00:00:00Z

    private fun at(offsetMs: Long) = t0 + offsetMs

    // ------------------------------------------------------------------ 窗口对齐

    @Test
    fun `30 分钟窗口 落在边界上的样本归后一个窗口`() {
        val granularity = Granularity.THIRTY_MINUTES
        // ⚠ 边界**之前**一毫秒 ⇒ 属于前一个窗口
        assertEquals(t0, granularity.windowStartOf(at(granularity.windowMs - 1)))
        // ⚠ 正好落在边界上 ⇒ `floor` 规则 ⇒ 属于**后**一个窗口
        assertEquals(t0 + granularity.windowMs, granularity.windowStartOf(at(granularity.windowMs)))
        assertEquals(t0 + granularity.windowMs, granularity.windowStartOf(at(granularity.windowMs + 1)))
    }

    @Test
    fun `30 分钟窗口 边界那条样本把前一个窗口定稿`() {
        val settings = GranularitySettings().withOverride(
            MetricClass.HEART_RATE,
            GranularityScenario.SPORT,
            Granularity.THIRTY_MINUTES,
        )
        val aggregator = WindowAggregator(settings, GranularityScenario.SPORT)

        // ⚠ 边界前 1 ms ⇒ 前一个窗口
        assertEquals(
            0,
            aggregator.accept(
                MetricClass.HEART_RATE,
                "src",
                70.0,
                at(Granularity.THIRTY_MINUTES.windowMs - 1),
            ).size,
        )
        // ⚠ 正好落在边界上 ⇒ 新窗口 ⇒ 前一个窗口定稿
        val finalized = aggregator.accept(
            MetricClass.HEART_RATE,
            "src",
            80.0,
            at(Granularity.THIRTY_MINUTES.windowMs),
        ).single()

        assertEquals(t0, finalized.windowStartMs)
        assertEquals(t0 + Granularity.THIRTY_MINUTES.windowMs, finalized.windowEndMs)
        // ⚠ 定稿的窗口里**只有**边界前那一条
        assertEquals(1, finalized.sampleCount)
        assertEquals(70.0, requireNotNull(finalized.value), 1e-9)
    }

    // ------------------------------------------------------------------ 增量之和

    @Test
    fun `SUM_DELTA 窗口内是增量之和 不重复计数`() {
        val aggregator = WindowAggregator()
        // 累计值 100 → 130 → 160 ⇒ 第一个窗口的增量 = 30 + 30 = 60（**不是** 160）
        aggregator.accept(MetricClass.STEPS, "src", 100.0, at(0))
        aggregator.accept(MetricClass.STEPS, "src", 130.0, at(10_000))
        aggregator.accept(MetricClass.STEPS, "src", 160.0, at(20_000))
        val w1 = aggregator.accept(MetricClass.STEPS, "src", 190.0, at(60_000)).single()
        val w2 = aggregator.accept(MetricClass.STEPS, "src", 220.0, at(120_000)).single()

        assertEquals(60.0, requireNotNull(w1.value), 1e-9) // 30 + 30
        assertEquals(30.0, requireNotNull(w2.value), 1e-9) // 190 → 220
        // ⚠ **每段增量只算一次**（190 只被算进第二段，没被重复计入第一段）
        assertEquals(90.0, requireNotNull(w1.value) + requireNotNull(w2.value), 1e-9) // = 220 - 130（第一段没基线）
        // ⚠ 累计量的「最高 / 最低」没有解释力 ⇒ 不给
        assertNull(w1.min)
        assertNull(w1.max)
    }

    // ------------------------------------------------------------------ 切换颗粒度

    @Test
    fun `切换颗粒度不重算历史 旧窗口行不动`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.HEART_RATE, "src", 70.0, at(0))
        aggregator.accept(MetricClass.HEART_RATE, "src", 75.0, at(10_000))
        // ⚠ 第三条落在下一个窗口 ⇒ **前一个窗口定稿**（均值 = (70 + 75) / 2）
        val finalized = aggregator.accept(MetricClass.HEART_RATE, "src", 80.0, at(60_000)).single()
        assertEquals(t0, finalized.windowStartMs)
        assertEquals(72.5, requireNotNull(finalized.value), 1e-9)

        // ⚠ 用户把颗粒度改成 30 分钟
        aggregator.applySettings(
            GranularitySettings().withOverride(
                MetricClass.HEART_RATE,
                GranularityScenario.SPORT,
                Granularity.THIRTY_MINUTES,
            ),
        )

        // ⚠ **旧行不动**（窗口起点 / 聚合值都不变）
        assertEquals(t0, finalized.windowStartMs)
        assertEquals(t0 + 60_000L, finalized.windowEndMs)
        assertEquals(72.5, requireNotNull(finalized.value), 1e-9)

        // ⚠ 新数据按**新颗粒度**走
        aggregator.accept(MetricClass.HEART_RATE, "src", 90.0, at(120_000))
        val current = requireNotNull(aggregator.currentWindow(MetricClass.HEART_RATE, "src"))
        assertEquals(t0, current.windowStartMs)
        assertEquals(t0 + Granularity.THIRTY_MINUTES.windowMs, current.windowEndMs)
        assertEquals(90.0, requireNotNull(current.value), 1e-9)
    }

    @Test
    fun `切换颗粒度时进行中的窗口被丢弃 SUM_DELTA 基线保留`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.STEPS, "src", 100.0, at(0))
        aggregator.accept(MetricClass.STEPS, "src", 130.0, at(10_000))

        // ⚠ 切到 30 分钟 ⇒ 进行中的窗口被丢弃（它的边界是按**旧**颗粒度算的）
        aggregator.applySettings(
            GranularitySettings().withOverride(
                MetricClass.STEPS,
                GranularityScenario.SPORT,
                Granularity.THIRTY_MINUTES,
            ),
        )
        assertNull(aggregator.currentWindow(MetricClass.STEPS, "src"))

        // ⚠ **基线保留**（基线是源自己的累计值，与窗口大小无关）⇒ 增量仍是相对 130 的差
        aggregator.accept(MetricClass.STEPS, "src", 160.0, at(20_000))
        val window = requireNotNull(aggregator.currentWindow(MetricClass.STEPS, "src"))
        assertEquals(30.0, requireNotNull(window.value), 1e-9)
    }

    @Test
    fun `颗粒度没变时 不打断正在进行的窗口`() {
        val aggregator = WindowAggregator()
        aggregator.accept(MetricClass.HEART_RATE, "src", 70.0, at(0))
        aggregator.accept(MetricClass.HEART_RATE, "src", 80.0, at(10_000))

        // ⚠ 同样的设置再来一次 ⇒ 窗口**继续**（不丢数据）
        aggregator.applySettings(GranularitySettings())

        val window = requireNotNull(aggregator.currentWindow(MetricClass.HEART_RATE, "src"))
        assertEquals(2, window.sampleCount)
        assertEquals(75.0, requireNotNull(window.value), 1e-9)
    }
}
