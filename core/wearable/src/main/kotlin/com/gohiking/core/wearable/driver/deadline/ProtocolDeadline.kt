package com.gohiking.core.wearable.driver.deadline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * **协议级截止时间**（**厂商无关**）—— **不依赖全局定时器线程**。
 *
 * ## ⭐ 它是干什么的
 *
 * 协议层的「**最多等多久**」（等回包 / 等首帧 / 等 ACK / 等连接）**必须**由
 * **协议级自己**的守护定时线程来兜 ⇒ **不得**用协程的 `withTimeout` / `withTimeoutOrNull`
 * 表达（PRD `F-WEAR-50` ②③④⑤）。
 *
 * ## ⚠⚠ 为什么必须自己带一根定时线程（PRD `F-WEAR-50`）
 *
 * `kotlinx.coroutines` 的 `withTimeout` / `withTimeoutOrNull` 把定时任务挂在**当前上下文的
 * `ContinuationInterceptor`** 上；`Dispatchers.IO` / `Dispatchers.Default` **都不是 `Delay`**
 * ⇒ 统一回落到**全局唯一**的 `kotlinx.coroutines.DefaultExecutor` 线程。
 *
 * 真机实证（2026-11-19，案卷 §3.22）：那根线程被第三方 SDK 的 ART dex 校验**卡住 342.903 秒**
 * ⇒ **全 App 的超时一起失效**（20 s 超时迟了 **343.5 秒**才触发）⇒ 采集 / 连接流程整体挂死
 * ⇒ 违反 PRD `F-WEAR-48`「取不到就等下个周期、**不阻塞**」。
 *
 * ⇒ 协议级的「**最多等多久**」必须有**自己的定时线程** ⇒ 与任何派发器 / 主线程 /
 * 全局线程**都无关**。
 *
 * ## ⭐ 四件套（PRD `F-WEAR-50` ②③④⑤）
 *
 * | # | 要求 | 本实现的落点 |
 * |---|---|---|
 * | ② | **自有守护定时线程** | [ScheduledProtocolDeadline] 里的 `ScheduledExecutorService`（单根守护线程） |
 * | ③ | **墙钟预算自检** | [ProtocolWallClockBudget]（**只读时钟** ⇒ 定时器被占住时也能自救） |
 * | ④ | **自证日志**（实际等了多久 vs 预算） | [ScheduledProtocolDeadline.within] 的完成 / 超时两条日志 |
 * | ⑤ | **可注入时钟 / 预算** | [ScheduledProtocolDeadline.nowNs] / `within(timeoutMs)` / 本接口本身可注入 |
 *
 * ## 语义
 *
 * - **到点** ⇒ 取消 `block` 正在等的那个**挂起点**（否则协程泄漏）⇒ 返回 `null`；
 * - **`block` 自己抛 `CancellationException`** ⇒ **原样透传**（**绝不当成「超时」吞掉**）
 *   —— 上层取消必须原样冒上去。
 *
 * ## ⚠ 与厂商私有包**无关**（分层红线）
 *
 * ⚠ 本文件**只做「最多等多久」这一件事** ⇒ ⇒ **不含任何厂商协议语义**
 * （**没有**命令字、**没有**帧格式、**没有**厂商常量）⇒ ⇒ 通用 BLE / RFCOMM / 戒指 /
 * 标准 HRS 传输层与厂商驱动**共用同一套机制**（D-89「协议字节仍留在厂商私有包」）。
 *
 * @see com.gohiking.core.wearable.driver.huawei.HuaweiDeadline 厂商侧同款实现（华为驱动专用）
 */
interface ProtocolDeadline {

    /**
     * 在 [timeoutMs] 毫秒内跑 [block]。
     *
     * @param timeoutMs 预算（毫秒）。
     * @param label 自证日志用的标签（如 `ble-connect` / `jring-req=0x01`）—— 真机一眼能分清
     *   「设备没回包（等了 1.5 s）」与「定时器没被调度（等了 343 s）」。
     * @param block 要跑的挂起块。
     * @return `null` = **到点（超时）**；否则 = `block` 的返回值。
     * @throws CancellationException `block` 自己抛的取消异常（**原样透传**）。
     *
     * ⚠ **`block` 自己也可能返回 `null`** ⇒ 此时与「超时」**返回值上不可分**
     * ⇒ 调用点必须把两者**当成同一件事**（「没拿到东西」）。
     */
    suspend fun <T> within(
        timeoutMs: Long,
        label: String = DEFAULT_LABEL,
        block: suspend () -> T,
    ): T?

    /**
     * **静默地等一会儿**（**不记日志**）。
     *
     * ## ⚠ 为什么需要它（而不是用 [within]）
     *
     * 样本流的「读帧」是**轮询式**的（看一眼 ⇒ 没有就歇一会儿 ⇒ 再看一眼）
     * ⇒ 若用 [within] 表达「歇一会儿」⇒ **每轮都会记一条日志**（到点那条还是 **WARN** 级）
     * ⇒ 长时间跑下来就是**刷屏** ⇒ 必须有一条**静默**的等待。
     *
     * ⚠ **默认实现走 `delay`** ⇒ 定时任务落在**全局**那根线程上（真机被卡 ⇒ 轮询变慢）
     *   ⇒ **只影响样本流的轮询节奏**，**不影响任何协议截止时间**
     *   ⇒ ⇒ **生产实现（[ScheduledProtocolDeadline]）必须覆盖它**（用自己的定时线程）。
     *
     * @param ms 要等的毫秒数（≤ 0 ⇒ 立刻返回）。
     */
    suspend fun idle(ms: Long): Unit {
        if (ms <= 0L) return
        delay(ms)
    }

    companion object {

        /** 未命名标签（日志里显示成 `-`）。 */
        const val DEFAULT_LABEL: String = "-"

        /**
         * **生产实现的定时线程名**。
         *
         * ⚠ **必须不是** `kotlinx.coroutines.DefaultExecutor`（那就是全局唯一的那根）⇒
         * 单测据此防回归。
         */
        const val TIMER_THREAD_NAME: String = "wearable-protocol-deadline"

        /**
         * **生产实现**（自己的单根守护线程 ⇒ 与任何派发器无关）。
         *
         * ⚠ **进程内唯一**（companion 里的 `val`）⇒ 所有传输层共用一根线程 ⇒
         * **不会**随连接次数增长。
         */
        val Default: ProtocolDeadline = ScheduledProtocolDeadline()
    }
}

/**
 * **生产实现**：自己的 `ScheduledExecutorService`（**单根守护线程**）。
 *
 * ## ⚠ 为什么是 `ScheduledExecutorService` 而不是协程的 `Delay`
 *
 * 协程的 `Delay` 只有两种来源：上下文自己的调度器，或**全局**的 `DefaultExecutor`
 * ⇒ 后者会被第三方 SDK 卡住 ⇒ **协议截止时间不能走它**。
 * ⇒ 这里用 **JDK 原生**的定时线程 ⇒ **不依赖任何协程调度器**。
 *
 * ## 到点时怎么取消 `block`
 *
 * 1. `block` 跑在一个**子协程**里（`launch(UNDISPATCHED)` ⇒ 立刻开始执行）；
 * 2. 定时线程到点 ⇒ `blockJob.cancel(本实现专属的标记异常)` ⇒ **挂起点被取消**
 *    （例如 `Channel.receive()` 会立刻抛取消异常）⇒ **不泄漏协程**；
 * 3. 调用方拿到 `null`（= 超时）。
 *
 * ## ⚠ `CancellationException` 怎么透传
 *
 * 标记异常 [ProtocolDeadlineTimeout] 带**发起方**（`owner`）：
 *
 * - `owner === this` ⇒ **是本实现自己到点** ⇒ 返回 `null`（超时）；
 * - `owner !== this` ⇒ **是上层 deadline 到点把我掐了** ⇒ **原样抛出去**。
 *
 * ⚠ 除此之外的 `CancellationException`（调用方取消协程等）⇒ **原样透传**，
 * **绝不**被当成「超时」吞掉。
 */
class ScheduledProtocolDeadline(
    /** 墙钟（纳秒）；**可注入** ⇒ 单测能精确断言「实际等了多久」。 */
    private val nowNs: () -> Long = System::nanoTime,
    /** 定时线程名（自证 + 单测断言「不是全局 DefaultExecutor」）。 */
    private val threadName: String = ProtocolDeadline.TIMER_THREAD_NAME,
) : ProtocolDeadline {

    /**
     * **自己的定时线程**（单根、守护）。
     *
     * ⚠ `Executors.newSingleThreadScheduledExecutor` **懒启动**（第一次提交任务才建线程）
     * ⇒ 没用到截止时间时**零开销**。
     */
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, threadName).apply {
                // ⚠ 守护线程 ⇒ 不阻止 JVM / 进程退出
                isDaemon = true
            }
        }

    override suspend fun <T> within(
        timeoutMs: Long,
        label: String,
        block: suspend () -> T,
    ): T? {
        val startedNs = nowNs()
        // ⚠ 墙钟预算自检（PRD F-WEAR-50 ③）：**只读时钟** ⇒ 定时线程被占住时也能自救
        val budget = ProtocolWallClockBudget(nowNs, timeoutMs)
        if (budget.expired()) {
            // ⚠⚠ **自证日志**：预算已经用完 ⇒ 立刻放弃（再等下去只会更糟）
            Timber.w(
                "wearable.deadline %s 预算 %d ms 已耗尽（已用 %d ms）⇒ 立刻放弃",
                label,
                timeoutMs,
                budget.usedMs(),
            )
            return null
        }
        val result = CompletableDeferred<T>()
        // ⚠ `block` 跑在**调用方的子协程**里 ⇒ 调用方被取消时它一起被取消
        val scope = CoroutineScope(currentCoroutineContext())
        val blockJob: Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                result.complete(block())
            } catch (e: Throwable) {
                // ⚠ 这里**必须**兜住（含 `CancellationException`）⇒ 否则子协程的失败会
                //   往上炸、连带取消调用方 ⇒ 语义与 `withTimeout` 不同。
                result.completeExceptionally(e)
            }
        }
        val timer = scheduler.schedule(
            { blockJob.cancel(ProtocolDeadlineTimeout(this, label)) },
            timeoutMs.coerceAtLeast(0L),
            TimeUnit.MILLISECONDS,
        )
        return try {
            val value = result.await()
            // ⚠ 成功也记一笔（debug 级）⇒ 真机能自证「等回包到底花了多久」
            logOutcome(label, startedNs, timeoutMs, timedOut = false)
            value
        } catch (e: ProtocolDeadlineTimeout) {
            // ⚠ **不是本实现到点** ⇒ 上层 deadline 掐的 ⇒ 原样透传
            if (e.owner !== this) throw e
            // ⚠⚠ **自证日志**：必须打「**实际等了多久**」⇒ 真机再出现分钟级停顿时，
            //   一眼能分清「设备没回包（等了 1.5 s）」与「定时器没被调度（等了 343 s）」。
            logOutcome(label, startedNs, timeoutMs, timedOut = true)
            null
        } finally {
            // ⚠ 撤掉定时任务（已经到点就不用撤）
            timer.cancel(false)
        }
    }

    /**
     * **静默地等一会儿**（**用自己的定时线程** ⇒ 不依赖全局 `DefaultExecutor`）。
     *
     * ⚠ **与 [within] 的区别**：**不记日志**（样本流每轮都会歇一下 ⇒ 不能刷屏）。
     *
     * @param ms 要等的毫秒数（≤ 0 ⇒ 立刻返回）。
     */
    override suspend fun idle(ms: Long): Unit {
        if (ms <= 0L) return
        suspendCancellableCoroutine<Unit> { cont ->
            val task = scheduler.schedule(
                { if (cont.isActive) cont.resume(Unit) },
                ms,
                TimeUnit.MILLISECONDS,
            )
            // ⚠ 协程被取消 ⇒ 撤掉定时任务（别让它白跑）
            cont.invokeOnCancellation { task.cancel(false) }
        }
    }

    /**
     * **定时线程的真实名字**（自证 + 单测断言「**不是**全局 `DefaultExecutor`」）。
     *
     * @return 线程名；取不到时退回构造时给的名字。
     */
    fun timerThreadName(): String {
        val name = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        scheduler.execute {
            name.set(Thread.currentThread().name)
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        return name.get() ?: threadName
    }

    /**
     * **自证日志**（PRD `F-WEAR-50` ④）：**实际等了多久** vs **预算**。
     *
     * ⚠ 超时那条是 **WARN**（要能报警）；完成那条是 **DEBUG**（别刷屏）。
     */
    private fun logOutcome(label: String, startedNs: Long, timeoutMs: Long, timedOut: Boolean) {
        val elapsedMs = (nowNs() - startedNs) / 1_000_000L
        if (timedOut) {
            Timber.w(
                "wearable.deadline %s 等待 %d ms（预算 %d ms）⇒ 超时",
                label,
                elapsedMs,
                timeoutMs,
            )
        } else {
            Timber.d(
                "wearable.deadline %s 等待 %d ms（预算 %d ms）⇒ 完成",
                label,
                elapsedMs,
                timeoutMs,
            )
        }
        // ⚠⚠ **墙钟超预算**（定时器可能被第三方占住 ⇒ 实际等得比预算久）⇒ **WARN** ⇒ 真机可见
        if (elapsedMs > timeoutMs) {
            Timber.w(
                "wearable.deadline %s 实际等待 %d ms **超出预算** %d ms（定时线程可能被占用）",
                label,
                elapsedMs,
                timeoutMs,
            )
        }
    }
}

/**
 * **本实现自己到点**的标记异常（⚠ 用来区分「我到点」与「上层 deadline 到点」）。
 *
 * @property owner 发起这次超时的实现实例（[ScheduledProtocolDeadline]）。
 */
internal class ProtocolDeadlineTimeout internal constructor(
    val owner: Any,
    val label: String,
) : CancellationException("协议截止时间到期：$label")

/**
 * **墙钟预算**（**不依赖任何定时器** ⇒ 定时器线程被占住 / 进程被冻结时也能自救）。
 *
 * ## ⚠ 为什么还要墙钟自检
 *
 * 截止时间靠**定时线程** ⇒ 定时线程被第三方 SDK 卡住时它**自己也会失效**
 * ⇒ 必须再有一条**只读时钟**的兜底：每一步**之前 / 之后**各查一次 ⇒ 超了**立刻**放弃。
 *
 * @param nowNs 墙钟（纳秒）；**可注入** ⇒ 单测能把墙钟「跳 10 分钟」。
 * @param budgetMs 预算（毫秒）。
 */
internal class ProtocolWallClockBudget(
    private val nowNs: () -> Long,
    budgetMs: Long,
) {

    /** 起算点（纳秒）。 */
    private val startNs: Long = nowNs()

    /** 预算（纳秒）。 */
    private val budgetNs: Long = budgetMs * 1_000_000L

    /** 预算毫秒数（日志用）。 */
    val budgetMs: Long = budgetMs

    /** 已经超预算了？ */
    fun expired(): Boolean = nowNs() - startNs > budgetNs

    /** 已经用掉多少毫秒（自证日志用）。 */
    fun usedMs(): Long = (nowNs() - startNs) / 1_000_000L
}
