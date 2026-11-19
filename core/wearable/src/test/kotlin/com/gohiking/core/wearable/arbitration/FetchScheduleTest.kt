package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **常态取数的调度**（PRD `F-WEAR-48` ②；所有者裁定 2026-11-19）。
 *
 * 覆盖：周期 = 生效颗粒度、纯函数「有效颗粒度 ⇒ 下次取数时间」、
 * **失败也推进**（不阻断后续周期）、跳过已过期周期。
 *
 * ⚠ 纯逻辑 ⇒ JVM 单测（不碰 Android / 不读系统时钟）。
 */
class FetchScheduleTest {

    private val t0 = 1_758_240_000_000L

    // ------------------------------------------------------------------ 周期 = 生效颗粒度

    @Test
    fun `取数周期等于该场景最细的生效颗粒度`() {
        // ⚠ 缺省：运动 1 分钟 / 日常 30 分钟
        val sport = resolveArbitrationConfig(GranularityScenario.SPORT)
        val ambient = resolveArbitrationConfig(GranularityScenario.AMBIENT)

        assertEquals(Granularity.ONE_MINUTE.windowMs, sport.fetchIntervalMs)
        assertEquals(Granularity.THIRTY_MINUTES.windowMs, ambient.fetchIntervalMs)
    }

    @Test
    fun `把某项指标调细 取数周期自动跟着走`() {
        val config = resolveArbitrationConfig(
            GranularityScenario.AMBIENT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.HEART_RATE,
                    scenario = GranularityScenario.AMBIENT,
                    granularity = Granularity.ONE_MINUTE,
                ),
            ),
        )

        // ⚠ 一次取数拿全量 ⇒ 周期由**最需要新鲜度**的那个指标决定 ⇒ 取 min
        assertEquals(Granularity.ONE_MINUTE.windowMs, config.fetchIntervalMs)
    }

    @Test
    fun `设备属性不参与取数周期`() {
        // ⚠ 电量 / 设备信息 / 睡眠是慢变量（缺省 1 分钟）⇒ 算进来会让常态周期永远是 1 分钟
        val config = resolveArbitrationConfig(GranularityScenario.AMBIENT)
        val withDeviceProperty = config.granularities + (MetricClass.BATTERY to Granularity.ONE_MINUTE)

        assertEquals(
            Granularity.THIRTY_MINUTES.windowMs,
            fetchIntervalMsOf(withDeviceProperty, GranularityScenario.AMBIENT),
        )
    }

    // ------------------------------------------------------------------ 纯函数入口

    @Test
    fun `纯函数 有效颗粒度推出下次取数时间`() {
        val config = resolveArbitrationConfig(GranularityScenario.AMBIENT)
        val interval = config.fetchIntervalMs

        // ⚠ 本轮计划在 t0 ⇒ 本轮在 t0 就结束 ⇒ 下一轮 = t0 + 周期
        assertEquals(t0 + interval, nextFetchAtMs(config, plannedAtMs = t0, finishedAtMs = t0))
        // ⚠ 本轮晚了 1 秒结束 ⇒ 下一轮**仍是**计划时刻 + 周期（固定速率，不漂移）
        assertEquals(t0 + interval, nextFetchAtMs(config, plannedAtMs = t0, finishedAtMs = t0 + 1_000))
    }

    @Test
    fun `本轮耗时超过一个周期 跳过已过期的 不追赶`() {
        val config = resolveArbitrationConfig(GranularityScenario.AMBIENT)
        val interval = config.fetchIntervalMs

        // ⚠ 本轮白等了 3 个周期（表息屏 3 块 × 8 s 的量级放大版）⇒ 下一轮跳到第 4 个周期
        val next = nextFetchAtMs(
            config,
            plannedAtMs = t0,
            finishedAtMs = t0 + interval * 3,
        )
        assertEquals(t0 + interval * 4, next)
    }

    // ------------------------------------------------------------------ 失败也推进

    @Test
    fun `失败与成功走同一条推进路径 不阻断后续周期`() {
        val config = resolveArbitrationConfig(GranularityScenario.AMBIENT)
        val interval = config.fetchIntervalMs
        val schedule = FetchSchedule(intervalMs = interval, plannedAtMs = t0)

        // ⚠ `afterAttempt` **没有成功标志** ⇒ 失败在语义上就不可能「不推进」
        val after = schedule.afterAttempt(finishedAtMs = t0 + 500)

        assertEquals(t0 + interval, after.plannedAtMs)
    }

    @Test
    fun `周期非法时退化为立刻再来 不死循环`() {
        assertEquals(t0, nextPlannedAtMs(plannedAtMs = t0, intervalMs = 0, finishedAtMs = t0))
        assertEquals(t0, nextPlannedAtMs(plannedAtMs = t0, intervalMs = -1, finishedAtMs = t0))
    }

    @Test
    fun `颗粒度设置能直接给出取数周期`() {
        val settings = GranularitySettings().withOverride(
            MetricClass.HEART_RATE,
            GranularityScenario.AMBIENT,
            Granularity.ONE_MINUTE,
        )
        assertEquals(
            Granularity.ONE_MINUTE.windowMs,
            settings.finestGranularityMsOf(GranularityScenario.AMBIENT),
        )
        assertTrue(
            settings.finestGranularityMsOf(GranularityScenario.AMBIENT) <
                Granularity.THIRTY_MINUTES.windowMs,
        )
    }
}
