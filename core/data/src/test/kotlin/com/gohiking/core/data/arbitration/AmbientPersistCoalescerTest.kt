package com.gohiking.core.data.arbitration

import com.gohiking.core.data.repository.AmbientPersistRound
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **常态落库的轮次合并器**（PRD `F-WEAR-44` ⑦）单测。
 *
 * 覆盖三条红线：
 * 1. **一轮只发一个信号**（一轮取数落很多行 ⇒ 不能一个指标触发一次重读）；
 * 2. **信号在静默窗口之后才发**（不急着惊动界面）；
 * 3. **最长等待兜底**（连续落库时信号不能被饿死）。
 *
 * ⚠ 用 kotlinx-coroutines-test 的**虚拟时间** ⇒ 用例完全确定。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AmbientPersistCoalescerTest {

    @Test
    fun `一轮里的多次落库只发一个信号`() = runTest {
        val rounds = mutableListOf<AmbientPersistRound>()
        val coalescer = AmbientPersistCoalescer(
            quietPeriodMs = 500L,
            maxRoundMs = 5_000L,
            scope = backgroundScope,
            nowMs = { currentTime },
        )
        val job = launch { coalescer.rounds.collect { rounds += it } }
        runCurrent() // ⚠ 先让收集器订阅上（replay = 0 ⇒ 晚订阅就收不到）

        // ⚠⚠ 一轮取数落了很多行（多个指标 × 多个窗口）
        coalescer.onPersisted(atMs = 0L, rows = 3)
        coalescer.onPersisted(atMs = 10L, rows = 4)
        coalescer.onPersisted(atMs = 20L, rows = 5)

        advanceTimeBy(600L)
        runCurrent()

        assertEquals("一轮里的多次落库必须合并成一个信号", 1, rounds.size)
        assertEquals("行数要累加", 12, rounds[0].rows)
        assertEquals("完成时刻取最后一次落库", 20L, rounds[0].completedAtMs)
        job.cancel()
    }

    @Test
    fun `静默窗口没到就不发`() = runTest {
        val rounds = mutableListOf<AmbientPersistRound>()
        val coalescer = AmbientPersistCoalescer(
            quietPeriodMs = 500L,
            maxRoundMs = 5_000L,
            scope = backgroundScope,
            nowMs = { currentTime },
        )
        val job = launch { coalescer.rounds.collect { rounds += it } }
        runCurrent()

        coalescer.onPersisted(atMs = 0L, rows = 1)

        advanceTimeBy(200L)
        runCurrent()
        assertTrue("静默窗口没到就不该发信号", rounds.isEmpty())

        advanceTimeBy(400L)
        runCurrent()
        assertEquals("静默窗口到了就该发信号", 1, rounds.size)
        job.cancel()
    }

    @Test
    fun `连续落库时最长等待兜底 信号不会被饿死`() = runTest {
        val rounds = mutableListOf<AmbientPersistRound>()
        val coalescer = AmbientPersistCoalescer(
            quietPeriodMs = 500L,
            maxRoundMs = 2_000L,
            scope = backgroundScope,
            nowMs = { currentTime },
        )
        val job = launch { coalescer.rounds.collect { rounds += it } }
        runCurrent()

        // ⚠ 每 100 ms 落一次 ⇒ 一直不静默 ⇒ 静默窗口永远等不到
        repeat(30) {
            advanceTimeBy(100L)
            coalescer.onPersisted(atMs = currentTime, rows = 1)
            runCurrent()
        }

        assertTrue("最长等待之内必须收口（信号不能被饿死）", rounds.isNotEmpty())
        assertTrue("这一轮应该合并了多次落库", rounds[0].rows > 1)
        job.cancel()
    }

    @Test
    fun `两轮各发一个信号`() = runTest {
        val rounds = mutableListOf<AmbientPersistRound>()
        val coalescer = AmbientPersistCoalescer(
            quietPeriodMs = 500L,
            maxRoundMs = 5_000L,
            scope = backgroundScope,
            nowMs = { currentTime },
        )
        val job = launch { coalescer.rounds.collect { rounds += it } }
        runCurrent()

        coalescer.onPersisted(atMs = 0L, rows = 2)
        advanceTimeBy(600L)
        runCurrent()

        coalescer.onPersisted(atMs = currentTime, rows = 3)
        advanceTimeBy(600L)
        runCurrent()

        assertEquals("两轮 ⇒ 两个信号", 2, rounds.size)
        assertEquals(2, rounds[0].rows)
        assertEquals(3, rounds[1].rows)
        job.cancel()
    }

    @Test
    fun `一行都没写就不算一轮`() = runTest {
        val rounds = mutableListOf<AmbientPersistRound>()
        val coalescer = AmbientPersistCoalescer(
            quietPeriodMs = 500L,
            maxRoundMs = 5_000L,
            scope = backgroundScope,
            nowMs = { currentTime },
        )
        val job = launch { coalescer.rounds.collect { rounds += it } }
        runCurrent()

        // ⚠ 库里什么都没变 ⇒ 不必惊动界面（否则白重读一次库）
        coalescer.onPersisted(atMs = 0L, rows = 0)

        advanceTimeBy(1_000L)
        runCurrent()

        assertTrue("没写进任何行 ⇒ 不该有信号", rounds.isEmpty())
        job.cancel()
    }
}
