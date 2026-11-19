package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * **协议级截止时间**（PRD `F-WEAR-50`）—— **不再依赖全局定时器线程**。
 *
 * ## ⚠⚠ 为什么这些测试**必须用真实时钟**
 *
 * `kotlinx.coroutines.test.TestDispatcher` **实现了 `Delay`** ⇒ `runTest` 里
 * `withTimeoutOrNull` 用的是**虚拟时钟** ⇒ 既有的 `HuaweiAssociationTailSequentialTest`
 * **全绿也证明不了真机行为**（真机上的病根恰恰是「定时任务挂在**全局**那根线程上」）。
 *
 * ⇒ 本文件**全部用 `runBlocking` + 真实时钟** ⇒ 断言的是**墙上时间**。
 *
 * ## ⚠⚠ 为什么**不在 `runBlocking` 里阻塞等信号**
 *
 * `runBlocking` 的事件循环跑在**当前线程**上 ⇒ 在里面 `CountDownLatch.await()` 会
 * **堵住事件循环** ⇒ 需要那个事件循环的协程**永远跑不起来**（实测踩过）。
 * ⇒ 「等信号」一律用 [CompletableDeferred]（**挂起**等待）；只有「占住某根线程」才用
 * `CountDownLatch`（那个等待发生在**别的线程**上）。
 *
 * ## 被测事实
 *
 * | # | 事实 |
 * |---|---|
 * | T1 | 等一个永远不来的帧 ⇒ **按期**返回 null（真实时钟） |
 * | T2 | **全局定时器线程被占住**时 ⇒ 超时**仍按期**返回（现状必失败） |
 * | T2b | 旧实现（`withTimeout`）的定时器**确实**会被全局线程拖住（回归证明） |
 * | T3 | **墙钟预算**耗尽 ⇒ **立刻**放弃这一轮（不再往下发命令） |
 * | T4 | 表一条都不回时 ⇒ 取数**按上限放弃**，**不挂死** |
 * | T6 | 生产用的截止时间**不是**全局 `DefaultExecutor`（防回归） |
 * | 补 1 | `CancellationException` **原样透传**（绝不当成「超时」吞掉） |
 * | 补 2 | 调用方取消协程 ⇒ 按**取消**处理（不是「超时」） |
 */
class HuaweiDeadlineTest {

    // ------------------------------------------------------------------ T1 按期超时

    @Test
    fun `等一个永远不来的帧时超时按期返回`() = runBlocking {
        val start = System.nanoTime()

        // ⚠ `awaitCancellation()` 永远挂起 ⇒ 只有**截止时间**能把它掐断
        val result = HuaweiDeadline.Default.within(300, "cmd=0137") {
            awaitCancellation()
        }

        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertNull("到点必须返回 null（= 超时）", result)
        assertTrue(
            "耗时 ${elapsedMs}ms 必须在 300+500=800ms 内（真实时钟 ⇒ 现状会被拖成分钟级）",
            elapsedMs <= 800,
        )
    }

    // ------------------------------------------------------------------ T2 全局线程被占住

    @Test
    fun `全局定时器线程被占住时超时仍按期返回`() = runBlocking {
        // ⚠⚠ 占住**全局唯一**的那根定时线程（`kotlinx.coroutines.DefaultExecutor`）
        //   ⇒ 复现真机病根：高德 SDK 的 ART dex 校验把它卡住 342.9 s
        //   ⇒ **全 App 的超时一起失效**。
        val gate = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        occupyGlobalTimerThread(gate, entered)
        assertTrue(
            "必须等全局线程真的开始阻塞",
            withTimeoutOrNull(3_000) { entered.await() } != null,
        )

        try {
            val channel = SilentChannel()
            val start = System.nanoTime()

            // ⚠⚠ 必须在 **IO 上下文**里跑（真机就是这样）⇒ 旧实现（`withTimeout`）的
            //   定时任务才会回落到**全局**那根线程上 ⇒ 才复现得出「超时失效」。
            val outcomes = withContext(Dispatchers.IO) {
                session(channel).runAssociation(
                    accountId = null,
                    deviceName = "测试手机",
                    responseTimeoutMs = 1_500,
                    totalTimeoutMs = 1_000,
                )
            }

            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            assertTrue(
                "耗时 ${elapsedMs}ms 必须 ≤ 2000ms（现状用 withTimeout ⇒ 会被全局线程拖成分钟级）",
                elapsedMs <= 2_000,
            )
            assertEquals("13 步都要有记账（绝不假装跑过）", 13, outcomes.size)
        } finally {
            // ⚠⚠ **一定要放开**！否则同 JVM 里其它测试全被拖慢
            gate.countDown()
        }
    }

    // ------------------------------------------------------------------ T2b 回归证明

    @Test
    fun `旧实现的定时器确实会被全局线程拖住（这条是回归证明）`() = runBlocking {
        val gate = CountDownLatch(1)
        val entered = CompletableDeferred<Unit>()
        occupyGlobalTimerThread(gate, entered, holdMs = 1_500)
        assertTrue(
            "必须等全局线程真的开始阻塞",
            withTimeoutOrNull(3_000) { entered.await() } != null,
        )

        try {
            val start = System.nanoTime()
            // ⚠ **旧实现**（`withTimeoutOrNull`）在 **IO 上下文**里的定时任务
            //   ⇒ 挂在**全局**那根线程上 ⇒ 它被占住 ⇒ 超时**必然迟到**。
            val result = withContext(Dispatchers.IO) {
                withTimeoutOrNull(300) { awaitCancellation() }
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L

            assertNull("旧实现最终也会超时（只是晚了）", result)
            assertTrue(
                "旧实现的 300ms 超时被全局线程拖到了 ${elapsedMs}ms " +
                    "⇒ 这就是真机那「20 s 超时迟了 343.5 s」的病根",
                elapsedMs >= 1_200,
            )
        } finally {
            gate.countDown()
        }
    }

    // ------------------------------------------------------------------ T3 墙钟预算

    @Test
    fun `墙钟预算耗尽时立刻放弃剩余步骤`() = runBlocking {
        val clock = FakeClock()
        // ⚠ 等回包期间把墙钟「跳 10 分钟」⇒ 模拟「进程被冻结 / 定时器被占住」
        val channel = SilentChannel(onRead = { clock.jump(TEN_MINUTES_NS) })

        val start = System.nanoTime()
        val outcomes = session(channel, nowNs = clock::now).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 500,
            totalTimeoutMs = 60_000,
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L

        assertTrue(
            "耗时 ${elapsedMs}ms 必须远小于 13 步 × 500ms（墙钟超了就要立刻放弃）",
            elapsedMs < 13 * 500,
        )
        assertEquals("墙钟超了 ⇒ 只应发出第 1 条命令", 1, channel.written.size)
        assertTrue(
            "剩余步骤必须如实记「整串超时未执行」",
            outcomes.any { it.reason == "整串超时未执行" },
        )
        assertEquals("13 步都要有记账", 13, outcomes.size)
    }

    // ------------------------------------------------------------------ T4 取数不挂死

    @Test
    fun `表一条都不回时取数按上限放弃不挂死`() = runBlocking {
        val channel = SilentChannel()

        val start = System.nanoTime()
        val samples = session(channel).fetchMinuteSamples(
            startUnixSeconds = 1_700_000_000L,
            endUnixSeconds = 1_700_000_000L + 3600,
            maxBlocks = 16,
            responseTimeoutMs = 300,
            totalTimeoutMs = 5_000,
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L

        assertTrue("表不回包 ⇒ 必须返回空列表", samples.isEmpty())
        assertTrue(
            "耗时 ${elapsedMs}ms 必须在 3×300+500=1400ms 内（**不挂死**）",
            elapsedMs <= 1_400,
        )
    }

    // ------------------------------------------------------------------ T6 不是全局线程

    @Test
    fun `生产用的截止时间用的是自己的线程不是全局DefaultExecutor`() {
        val deadline = HuaweiDeadline.Default
        assertTrue(
            "生产实现必须自带定时线程",
            deadline is ScheduledHuaweiDeadline,
        )
        val threadName = (deadline as ScheduledHuaweiDeadline).timerThreadName()
        assertNotEquals(
            "绝不能用全局 kotlinx.coroutines.DefaultExecutor（它会被第三方 SDK 卡住）",
            "kotlinx.coroutines.DefaultExecutor",
            threadName,
        )
        assertEquals(
            "必须是自己的线程名（自证日志按它抓）",
            HuaweiDeadline.TIMER_THREAD_NAME,
            threadName,
        )
    }

    // ------------------------------------------------------------------ 补 1 取消原样透传

    @Test
    fun `块自己抛的取消异常原样透传不被当成超时`() = runBlocking {
        val marker = CancellationException("我自己抛的取消")

        var caught: Throwable? = null
        try {
            HuaweiDeadline.Default.within(1_000, "取消透传") { throw marker }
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
            HuaweiDeadline.Default.within(60_000, "调用方取消") {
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

    // ------------------------------------------------------------------ 辅助

    /**
     * **占住全局那根定时线程**（`kotlinx.coroutines.DefaultExecutor`）。
     *
     * ## ⚠⚠ 为什么用反射
     *
     * kotlinx-coroutines **1.9.0** 里 `DefaultExecutor` 是 **internal**（编译期不可见）
     * ⇒ 只能反射拿（测试里可接受；生产代码**绝不**碰它）。
     *
     * ## ⚠⚠ 为什么被测代码必须在 `Dispatchers.IO` 里跑
     *
     * 实测：IO 上下文里 `withTimeoutOrNull(300)` 被拖到 **5 s**（定时任务挂在全局那根
     * 线程上）；`Dispatchers.Default` **不受影响**（它有自己的延时后端）⇒ 真机走的是
     * IO ⇒ 测试也必须走 IO ⇒ 才复现得出「超时失效」。
     *
     * @param gate 放行闸门（**测试结束前一定要 `countDown()`** ⇒ 否则同 JVM 的其它测试全被拖慢）。
     * @param entered 「那根线程真的开始阻塞了」的信号。
     * @param holdMs 那根线程被占住多久（毫秒）。
     */
    @OptIn(InternalCoroutinesApi::class)
    private fun occupyGlobalTimerThread(
        gate: CountDownLatch,
        entered: CompletableDeferred<Unit>,
        holdMs: Long = 5_000,
    ) {
        val clazz = Class.forName("kotlinx.coroutines.DefaultExecutor")
        val instance = clazz.getField("INSTANCE").get(null)
        val enqueue = clazz.getMethod("enqueue", Runnable::class.java)
        // ⚠ 只有**第一个**真正跑起来的任务会占住线程（重投的那些直接返回）
        val blocker = AtomicBoolean(false)
        val task = Runnable {
            if (blocker.compareAndSet(false, true)) {
                entered.complete(Unit)
                try {
                    gate.await(holdMs, TimeUnit.MILLISECONDS)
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

    /** 构造一个会话（**默认用生产截止时间** ⇒ 真实时钟）。 */
    private fun session(
        channel: HuaweiChannel,
        deadline: HuaweiDeadline = HuaweiDeadline.Default,
        nowNs: () -> Long = System::nanoTime,
    ) = HuaweiSession(
        device = HealthDevice(
            deviceId = "huawei-1",
            vendorId = null,
            modelName = "HUAWEI WATCH GT 3 Pro",
            identity = null,
            firmwareVersion = null,
            capabilities = emptySet(),
            connection = DeviceConnectionState.READY,
        ),
        channel = channel,
        keys = HuaweiSessionKeys(
            key = ByteArray(32),
            psk = ByteArray(32),
            token = ByteArray(32),
            clientToken = ByteArray(32),
            clientTokenCandidates = listOf(ByteArray(32)),
            sessionKey = SESSION_KEY,
            dataKey = DATA_KEY,
            messageOrder = HuaweiMessageOrder.PEER_SELF,
        ),
        deadline = deadline,
        nowNs = nowNs,
    )

    /**
     * **静默假通道**：**表一条都不回**（`readFrame()` 永远挂起）。
     *
     * ⚠ 「表不回包」= 表息屏 / 表在忙 / 链路半死 ⇒ 真机上就是**等到超时**。
     *
     * @param onRead 每次读帧前触发一次（用来把**墙钟**往前跳）。
     */
    private class SilentChannel(
        private val onRead: (() -> Unit)? = null,
    ) : HuaweiChannel {

        /** 表侧收到的命令（按顺序）。 */
        val written: MutableList<HuaweiFrame> = mutableListOf()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            written += frame
        }

        override suspend fun readFrame(): HuaweiFrame {
            onRead?.invoke()
            // ⚠ 永远挂起（表一条都不回）⇒ 只有截止时间能掐断
            awaitCancellation()
        }

        override fun close() = Unit
    }

    /** **假墙钟**（可注入 ⇒ 单测能把墙钟「跳 10 分钟」）。 */
    private class FakeClock {

        /** 当前墙钟（纳秒）。 */
        private var nowNs: Long = 0L

        /** 读墙钟。 */
        fun now(): Long = nowNs

        /** 往前跳（纳秒）。 */
        fun jump(deltaNs: Long) {
            nowNs += deltaNs
        }
    }

    private companion object {
        /** 10 分钟（纳秒）。 */
        const val TEN_MINUTES_NS: Long = 10L * 60L * 1_000_000_000L

        val DATA_KEY: ByteArray = ByteArray(32) { it.toByte() }
        val SESSION_KEY: ByteArray = ByteArray(32) { (it + 1).toByte() }
    }
}

/**
 * **虚拟时钟版截止时间**（**只给既有虚拟时钟测试用**）。
 *
 * ## 为什么需要它
 *
 * `runTest` 的 `TestDispatcher` **实现了 `Delay`** ⇒ `withTimeoutOrNull` 用的是
 * **测试调度器的虚拟时间** ⇒ `testScheduler.currentTime` 会随等待推进。
 * ⇒ 既有那条「表一条都不回时整串耗时不超上限」的断言**断言的就是虚拟时间**
 * ⇒ **不能**把它改成真实时间 ⇒ 于是给它注入一个同样走**虚拟时钟**的实现。
 *
 * ⚠ **生产路径绝不用它** —— 真实设备上恰恰是「虚拟时钟」这件事不成立
 * （真机跑的是 `HuaweiDeadline.Default` ⇒ 自带定时线程）。
 */
internal class VirtualHuaweiDeadline : HuaweiDeadline {

    override suspend fun <T> within(
        timeoutMs: Long,
        label: String,
        block: suspend () -> T,
    ): T? = withTimeoutOrNull(timeoutMs) { block() }
}
