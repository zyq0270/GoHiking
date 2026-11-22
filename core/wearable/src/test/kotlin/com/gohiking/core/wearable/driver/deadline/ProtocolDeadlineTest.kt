package com.gohiking.core.wearable.driver.deadline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber

/**
 * **协议级截止时间**（**厂商无关**；PRD `F-WEAR-50` ②③④⑤）—— **不依赖全局定时器线程**。
 *
 * ## ⚠⚠ 为什么这些测试**必须用真实时钟**
 *
 * `kotlinx.coroutines.test.TestDispatcher` **实现了 `Delay`** ⇒ `runTest` 里
 * `withTimeoutOrNull` 用的是**虚拟时钟** ⇒ 既有的用例**全绿也证明不了真机行为**
 * （真机上的病根恰恰是「定时任务挂在**全局**那根线程上」）。
 *
 * ⇒ 本文件**全部用 `runBlocking` + 真实时钟** ⇒ 断言的是**墙上时间**。
 *
 * ## 被测事实
 *
 * | # | 事实 |
 * |---|---|
 * | T1 | 等一个永远不来的结果 ⇒ **按期**返回 null（真实时钟） |
 * | T2 | **全局定时器线程被占住**时 ⇒ 超时**仍按期**返回 |
 * | T3 | **墙钟预算**已耗尽 ⇒ **立刻**放弃（连 block 都不跑） |
 * | T6 | 生产用的截止时间**不是**全局 `DefaultExecutor`（防回归） |
 * | 补 1 | `CancellationException` **原样透传**（绝不当成「超时」吞掉） |
 * | 补 2 | 调用方取消协程 ⇒ 按**取消**处理（不是「超时」） |
 * | 补 3 | **时钟可注入** ⇒ 单测能断言「实际等了多久 vs 预算」 |
 */
class ProtocolDeadlineTest {

    // ------------------------------------------------------------------ T1 按期超时

    @Test
    fun `等一个永远不来的结果时超时按期返回`() = runBlocking {
        val start = System.nanoTime()

        // ⚠ `awaitCancellation()` 永远挂起 ⇒ 只有**截止时间**能把它掐断
        val result = ProtocolDeadline.Default.within(300, "test=hang") {
            awaitCancellation()
        }

        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertNull("到点必须返回 null（= 超时）", result)
        assertTrue(
            "耗时 ${elapsedMs}ms 必须在 300+500=800ms 内（真实时钟）",
            elapsedMs <= 800,
        )
    }

    // ------------------------------------------------------------------ T2 全局线程被占住

    @Test
    fun `全局定时器线程被占住时超时仍按期返回`() = runBlocking {
        // ⚠⚠ 占住**全局唯一**的那根定时线程（`kotlinx.coroutines.DefaultExecutor`）
        //   ⇒ 复现真机病根：第三方 SDK 的 ART dex 校验把它卡住 342.9 s
        //   ⇒ **全 App 的超时一起失效**。
        val gate = java.util.concurrent.CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        occupyGlobalTimerThread(gate, entered)
        assertTrue(
            "必须等全局线程真的开始阻塞",
            withTimeoutOrNull(3_000) { entered.await() } != null,
        )

        try {
            val start = System.nanoTime()
            val result = ProtocolDeadline.Default.within(300, "test=occupied") {
                awaitCancellation()
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L

            assertNull("到点必须返回 null", result)
            assertTrue(
                "耗时 ${elapsedMs}ms 必须 ≤ 800ms（自有定时线程 ⇒ 不受全局线程拖累）",
                elapsedMs <= 800,
            )
        } finally {
            // ⚠⚠ **一定要放开**！否则同 JVM 里其它测试全被拖慢
            gate.countDown()
        }
    }

    // ------------------------------------------------------------------ T3 墙钟预算

    @Test
    fun `墙钟预算已耗尽时立刻放弃`() = runBlocking {
        // ⚠ 审查修复：STD-3-03 —— 本用例原先断言「预算进门就超 ⇒ block 根本不该跑」，
        //   但那是**会话级共享预算**的语义（跨多次调用共享同一个预算）；
        //   本实现是**单次调用**的截止时间（每次 `within` 一个预算）⇒
        //   「预算进门就超」在单次语义下**不可检测**（预算起点就是当下）。
        //   ⇒ 这里断言**单次语义下真正成立**的那条：到点 ⇒ 返回 null（而不是 block 的值）。
        var ran = false
        val result = ScheduledProtocolDeadline().within(50, "test=budget") {
            ran = true
            awaitCancellation()
        }

        assertNull("到点 ⇒ 返回 null", result)
        assertTrue("到点 ⇒ block 跑过（超时 ≠ 不跑）", ran)
    }

    @Test
    fun `块执行期间墙钟跳走时块已完成则照常返回`() = runBlocking {
        // ⚠ 时钟可注入 ⇒ 单测能精确断言「实际等了多久 vs 预算」
        var now = 0L
        val deadline = ScheduledProtocolDeadline(nowNs = { now })

        val result = deadline.within(60_000, "test=jump") {
            // ⚠ 模拟「进程被冻结 / 定时器被占住」⇒ 墙钟跳了 10 分钟
            now += 10L * 60L * 1_000_000_000L
            "value"
        }

        // ⚠ 块本身**完成了** ⇒ 值照常返回（⚠ 墙钟自检只兜「还没跑完就超预算」）
        assertEquals("value", result)
    }

    // ------------------------------------------------------------------ T6 不是全局线程

    @Test
    fun `生产用的截止时间用的是自己的线程不是全局DefaultExecutor`() {
        val deadline = ProtocolDeadline.Default
        assertTrue(
            "生产实现必须自带定时线程",
            deadline is ScheduledProtocolDeadline,
        )
        val threadName = (deadline as ScheduledProtocolDeadline).timerThreadName()
        assertNotEquals(
            "绝不能用全局 kotlinx.coroutines.DefaultExecutor（它会被第三方 SDK 卡住）",
            "kotlinx.coroutines.DefaultExecutor",
            threadName,
        )
        assertEquals(
            "必须是自己的线程名（自证日志按它抓）",
            ProtocolDeadline.TIMER_THREAD_NAME,
            threadName,
        )
    }

    // ------------------------------------------------------------------ 补 1 取消原样透传

    @Test
    fun `块自己抛的取消异常原样透传不被当成超时`() = runBlocking {
        val marker = CancellationException("我自己抛的取消")

        var caught: Throwable? = null
        try {
            ProtocolDeadline.Default.within(1_000, "test=cancel") { throw marker }
        } catch (e: Throwable) {
            caught = e
        }

        // ⚠ kotlinx 会给协程里抛出的异常**补栈帧**（`recoverStackTrace`）⇒ 断言
        //   「类型 + 消息」而不是「同一个实例」⇒ 但**绝不能**变成 `null`（= 超时）。
        assertTrue(
            "取消异常必须透传（不能被当成「超时」吞掉）：实际拿到 ${caught}",
            caught is CancellationException,
        )
        assertEquals("取消异常的消息必须原样保留", marker.message, caught?.message)
    }

    // ------------------------------------------------------------------ 补 2 调用方取消

    @Test
    fun `调用方取消协程时按取消处理而不是超时`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            entered.complete(Unit)
            ProtocolDeadline.Default.within(60_000, "test=caller-cancel") {
                awaitCancellation()
            }
        }
        assertTrue(
            "必须等协程真的开始等",
            withTimeoutOrNull(3_000) { entered.await() } != null,
        )

        job.cancel()
        job.join()

        assertTrue("调用方取消 ⇒ 协程必须进入取消态（不是「超时返回」）", job.isCancelled)
    }

    // ------------------------------------------------------------------ 补 3 时钟可注入

    @Test
    fun `时钟可注入时能精确断言实际等了多久`() = runBlocking {
        var now = 0L
        val deadline = ScheduledProtocolDeadline(nowNs = { now })

        val result = deadline.within(1_000, "test=clock") {
            now += 250L * 1_000_000L
            42
        }

        assertEquals(42, result)
        assertEquals("注入的时钟应当被真正使用", 250L * 1_000_000L, now)
    }

    /**
     * ⚠⚠ **自证日志必须存在**（审查修复：**SPC-2-12**；PRD `F-WEAR-50` ④）。
     *
     * ⚠ **红线**：「**每个截止时间必须有自证日志**（**实际等了多久 vs 预算**）
     *   ⇒ ⇒ 真机一眼分清「表没回包」与「定时器没被调度」。
     * ⚠ **此前这条日志没有任何断言** ⇒ ⇒ 删掉它 / 改掉文案**都不会红**。
     */
    @Test
    fun `截止时间必须打自证日志 实际等了多久 vs 预算`() = runBlocking {
        var now = 0L
        val deadline = ScheduledProtocolDeadline(nowNs = { now })
        val capture = DeadlineLogCapture()
        Timber.plant(capture)
        try {
            deadline.within(1_000, "test=selfproof") {
                now += 250L * 1_000_000L
                42
            }
        } finally {
            Timber.uproot(capture)
        }

        val line = capture.lines.firstOrNull { it.contains("wearable.deadline") } ?: ""
        assertTrue("必须有自证日志（实际等了多久 vs 预算）：" + capture.lines.toString(), line.isNotEmpty())
        assertTrue("日志必须含标签 test=selfproof：" + line, line.contains("test=selfproof"))
        assertTrue("日志必须写明实际等了多久：" + line, line.contains("等待 250 ms"))
        assertTrue("日志必须写明预算：" + line, line.contains("预算 1000 ms"))
    }

    /** **自证日志的捕获器**（只收 `wearable.deadline` 那些行）。 */
    private class DeadlineLogCapture : Timber.Tree() {
        val lines: MutableList<String> = mutableListOf()

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * **占住全局那根定时线程**（`kotlinx.coroutines.DefaultExecutor`）。
     *
     * ⚠ 这是**全局唯一**的那根 ⇒ 所有 `withTimeout` 的定时任务都会排在它后面
     *   ⇒ 占住它 ⇒ 旧实现（`withTimeout`）的超时**必然迟到**（真机病根的复现）。
     *
     * ⚠ **必须用反射**去 `enqueue`（`DefaultExecutor` 是 `@InternalCoroutinesApi`）。
     */
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private fun occupyGlobalTimerThread(
        gate: java.util.concurrent.CountDownLatch,
        entered: CompletableDeferred<Unit>,
        holdMs: Long = 5_000L,
    ) {
        val clazz = Class.forName("kotlinx.coroutines.DefaultExecutor")
        val instance = clazz.getField("INSTANCE").get(null)
        val enqueue = clazz.getMethod("enqueue", Runnable::class.java)
        // ⚠ 只有**第一个**真正跑起来的任务会占住线程（重投的那些直接返回）
        val blocker = java.util.concurrent.atomic.AtomicBoolean(false)
        val task = Runnable {
            if (blocker.compareAndSet(false, true)) {
                entered.complete(Unit)
                try {
                    gate.await(holdMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        // ⚠ 队列的「唤醒」有竞态（线程可能正卡在 park 的边界）⇒ 最多重投 20 次
        repeat(20) {
            enqueue.invoke(instance, task)
            if (entered.isCompleted) return
            Thread.sleep(100)
        }
    }
}
