package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.FetchSchedule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * **常态取数的调度循环**（PRD v1.47 `F-WEAR-48` ②；所有者裁定 2026-11-19）。
 *
 * ## 它做什么
 *
 * ```
 * 睡到本轮计划时刻 ──► 触发一次取数 ──► **不论成败**都推进计划 ──► 睡到下一轮
 * ```
 *
 * ⚠ **取数周期 = 生效的输出颗粒度**（1 分钟 / 30 分钟）—— 周期由 [intervalMs] 提供
 *   （来自仲裁层解析出来的生效配置）⇒ **驱动不决定周期**，只提供「现在拉一次」的动作。
 * ⚠ **取不到就等下个周期**：一次取数失败（表息屏 ⇒ 命令不回包 ⇒ 白等 3 块 × 8 s ≈ 24 s）
 *   ⇒ **不立刻重试**、**不阻塞式重试到分钟级** ⇒ 直接等下一轮。
 * ⚠ **失败不阻断后续周期** —— 成功与失败走**同一条**推进路径
 *   （[FetchSchedule.afterAttempt] 不看成功标志）⇒ 语义上就不可能出现「失败就不推进」。
 *
 * ⚠ **纯逻辑**（时间由 [nowMs] 注入、触发由 [trigger] 注入）⇒ 可 JVM 单测（虚拟时间）。
 *
 * @property intervalMs 取数周期（毫秒）；**每轮开始前读一次** ⇒ 颗粒度改了下一轮就生效。
 * @property trigger **触发一次取数**；返回 `true` = 取到了。⚠ **不得抛异常**（抛了也当失败）。
 * @property nowMs 当前时刻（注入 ⇒ 可确定复现）。
 * @property onFetchMissed 本轮**没取到**时的回调（下一轮计划时刻）；默认什么都不做。
 *   ⚠ 缺测是常态（表息屏）⇒ **不是错误** ⇒ 这里不抛、不重试。
 */
class AmbientFetchLoop(
    private val intervalMs: () -> Long,
    private val trigger: suspend () -> Boolean,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val onFetchMissed: (nextAtMs: Long) -> Unit = {},
) {

    /**
     * **取数动作的互斥锁**（周期轮与手动刷新**共用同一个触发器** ⇒ 不能并发）。
     *
     * ⚠ 为什么必须串行：同一台设备**同一时刻只能有一轮命令在飞**
     *   （表一次连接只肯给约 54 块 ⇒ 并发两轮只会互相踩）
     *   ⇒ 手动刷新撞上周期轮时 ⇒ **等它做完**，而不是再发一轮。
     */
    private val triggerLock = Mutex()

    /**
     * **立刻取一次数**（**不等下一个周期**；PRD `F-WEAR-49` ②「手动刷新请求一次即时取数」）。
     *
     * ## 它与周期轮的关系
     *
     * ⚠ **同一个触发器**（一份口径）⇒ 手动刷新与周期取数**走的是同一条命令**。
     * ⚠ **串行**（[triggerLock]）⇒ 撞上周期轮时排队，不会并发发两轮。
     * ⚠ **失败不抛**（与周期轮同口径）⇒ 返回 `false` = 这一轮没取到。
     *
     * @return `true` = 这一轮取到了；`false` = 没取到（表息屏 / 超时）。
     */
    suspend fun fetchNow(): Boolean = triggerLock.withLock { runTrigger() }

    /**
     * 跑这个循环（直到协程被取消）。
     *
     * @param startAtMs 首轮的计划时刻（默认 = 现在 ⇒ 立刻取第一轮）。
     */
    suspend fun run(startAtMs: Long = nowMs()) {
        var schedule = FetchSchedule(intervalMs = intervalMs(), plannedAtMs = startAtMs)
        while (currentCoroutineContext().isActive) {
            val wait = schedule.plannedAtMs - nowMs()
            if (wait > 0) delay(wait)
            // ⚠ **绝不让异常逃出去**：取数失败只是「这轮没数」⇒ 继续等下个周期
            val success = triggerLock.withLock { runTrigger() }
            // ⚠⚠ **不论成败**都推进计划（`afterAttempt` 不看成功标志）
            //   ⚠ 周期**每轮重读** ⇒ 用户改了颗粒度 ⇒ 下一轮就生效
            schedule = schedule.afterAttempt(
                finishedAtMs = nowMs(),
                newIntervalMs = intervalMs(),
            )
            if (!success) onFetchMissed(schedule.plannedAtMs)
        }
    }

    /**
     * 跑一次取数（**异常当失败**）。
     *
     * ⚠⚠ **取消必须原样抛出** —— 吞掉它会让协程停不下来（结构化并发被破坏）。
     */
    private suspend fun runTrigger(): Boolean {
        return try {
            trigger()
        } catch (c: CancellationException) {
            // ⚠⚠ **取消必须原样抛出** —— 吞掉它会让协程停不下来（结构化并发被破坏）
            throw c
        } catch (t: Throwable) {
            false
        }
    }
}
