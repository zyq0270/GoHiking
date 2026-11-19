package com.gohiking.core.data.arbitration

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **常态取数的调度循环**（PRD `F-WEAR-48` ②；所有者裁定 2026-11-19）。
 *
 * 覆盖：**周期 = 颗粒度**、**取不到就等下个周期**（不立刻重试）、**失败不阻断后续周期**、
 * 触发器抛异常也不阻断。
 *
 * ⚠ 用 kotlinx-coroutines-test 的**虚拟时间** ⇒ 用例完全确定。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AmbientFetchLoopTest {

    @Test
    fun `按颗粒度周期触发取数`() = runTest {
        val triggers = mutableListOf<Long>()

        val loop = AmbientFetchLoop(
            intervalMs = { 30 * 60_000L },
            trigger = {
                triggers += currentTime
                true
            },
            nowMs = { currentTime },
        )

        val job = launch { loop.run(startAtMs = 0L) }
        // ⚠ 跑过 2 个周期多一点
        advanceTimeBy(70 * 60_000L)
        job.cancel()

        // ⚠ t=0 取一轮，t=30 分钟取一轮，t=60 分钟取一轮
        assertEquals(listOf(0L, 30 * 60_000L, 60 * 60_000L), triggers)
    }

    @Test
    fun `取不到就等下个周期 不立刻重试`() = runTest {
        val triggers = mutableListOf<Long>()
        var failNext = true

        val loop = AmbientFetchLoop(
            intervalMs = { 60_000L },
            trigger = {
                triggers += currentTime
                if (failNext) {
                    failNext = false
                    false // ⚠ 本轮没取到（表息屏）
                } else {
                    true
                }
            },
            nowMs = { currentTime },
        )

        val job = launch { loop.run(startAtMs = 0L) }
        advanceTimeBy(130_000L)
        job.cancel()

        // ⚠⚠ **失败后没有立刻重试** ⇒ t=0 失败 ⇒ 下一次是 t=60s（**不是** t=1s）
        assertEquals(listOf(0L, 60_000L, 120_000L), triggers)
    }

    @Test
    fun `触发器抛异常也不阻断后续周期`() = runTest {
        val triggers = mutableListOf<Long>()

        val loop = AmbientFetchLoop(
            intervalMs = { 60_000L },
            trigger = {
                triggers += currentTime
                throw IllegalStateException("表息屏 ⇒ 命令不回包")
            },
            nowMs = { currentTime },
        )

        val job = launch { loop.run(startAtMs = 0L) }
        advanceTimeBy(130_000L)
        job.cancel()

        // ⚠ 异常被吞掉（当失败处理）⇒ 循环照常推进
        assertEquals(listOf(0L, 60_000L, 120_000L), triggers)
    }

    @Test
    fun `周期每轮重读 颗粒度改了下一轮就生效`() = runTest {
        val triggers = mutableListOf<Long>()
        var interval = 60_000L

        val loop = AmbientFetchLoop(
            intervalMs = { interval },
            trigger = {
                triggers += currentTime
                true
            },
            nowMs = { currentTime },
        )

        val job = launch { loop.run(startAtMs = 0L) }
        advanceTimeBy(90_000L)
        // ⚠ 用户把颗粒度改成 30 分钟 ⇒ 下一轮按 30 分钟走
        interval = 30 * 60_000L
        advanceTimeBy(60 * 60_000L)
        job.cancel()

        assertTrue("至少取了三轮", triggers.size >= 3)
        assertEquals(0L, triggers.first())
        // ⚠ 改完之后**出现 ≥ 30 分钟的间隔**（周期跟着颗粒度走）
        val gaps = triggers.zipWithNext { a, b -> b - a }
        assertTrue(
            "颗粒度改粗后取数周期应变粗，实际间隔=$gaps",
            gaps.any { it >= 30 * 60_000L },
        )
    }

    @Test
    fun `没取到时回调给出下一轮的计划时刻`() = runTest {
        val missed = mutableListOf<Long>()

        val loop = AmbientFetchLoop(
            intervalMs = { 60_000L },
            trigger = { false },
            nowMs = { currentTime },
            onFetchMissed = { nextAtMs -> missed += nextAtMs },
        )

        val job = launch { loop.run(startAtMs = 0L) }
        advanceTimeBy(130_000L)
        job.cancel()

        // ⚠ 每一轮没取到都回调一次，且给的是**下一轮**的计划时刻
        assertEquals(listOf(60_000L, 120_000L, 180_000L), missed)
    }
}
