package com.gohiking.core.wearable.driver.huawei

// 审查修复：STD-3-03 协议级截止时间实现去重（huawei 侧改为别名到公共层 ⇒ 全仓只留一份机制）
import com.gohiking.core.wearable.driver.deadline.ProtocolDeadline
import com.gohiking.core.wearable.driver.deadline.ProtocolWallClockBudget
import com.gohiking.core.wearable.driver.deadline.ScheduledProtocolDeadline

/**
 * **协议级截止时间（华为驱动专用）** —— **别名到公共层**（审查修复：STD-3-03）。
 *
 * ## ⭐ 为什么这里只剩「别名」（而不是第二份实现）
 *
 * 截止时间这套机制（**自有守护定时线程** + **墙钟预算自检** + **自证日志** +
 * **可注入时钟**，PRD `F-WEAR-50` ②③④⑤）**与厂商无关** ⇒ 它现在住在**公共层**
 * `com.gohiking.core.wearable.driver.deadline.ProtocolDeadline`。
 *
 * ⚠⚠ **两份实现必然漂移** ⇒ ⇒ huawei 侧**不再自带一份** ⇒ ⇒ 本文件只剩**类型别名**
 * （⇒ **调用方一行都不用改**：`HuaweiDeadline` / `ScheduledHuaweiDeadline` /
 * `HuaweiWallClockBudget` 三个名字**原样保留**）。
 *
 * ## ⚠ 与 huawei 侧原实现的**可观察差异**（**如实记账**）
 *
 * | # | 项 | 原（huawei 侧自带） | 现（公共层） |
 * |---|---|---|---|
 * | 1 | 定时线程名 | `wearable-huawei-deadline` | `wearable-protocol-deadline` |
 * | 2 | 自证日志前缀 | `wearable.huawei.deadline …` | `wearable.deadline …` |
 * | 3 | `within` 入口的墙钟自检 | 无（预算自检在**调用方**那一层） | 有（预算已耗尽 ⇒ **立刻放弃**） |
 * | 4 | 「实际等待超出预算」的 WARN | 无 | 有 |
 * | 5 | 到点标记异常 | `HuaweiDeadlineTimeout`（internal） | `ProtocolDeadlineTimeout`（internal） |
 *
 * ⚠ **1 / 2 是「日志与线程名」的可见变化**（**行为语义不变**）：
 * - ⚠ 真机自证时抓日志请用新前缀 `wearable.deadline`（或按 `Thread` 名
 *   `wearable-protocol-deadline` 过滤）；
 * - ⚠ `HuaweiDeadline.TIMER_THREAD_NAME` **常量名不变** ⇒ 单测里
 *   「常量 == 实际线程名」的断言**仍然成立**（两边同时换成公共层的值）。
 *
 * ## ⚠⚠ 为什么必须自己带一根定时线程（PRD `F-WEAR-50`）
 *
 * `kotlinx.coroutines` 的 `withTimeout` / `withTimeoutOrNull` 把定时任务挂在**当前上下文的
 * `ContinuationInterceptor`** 上；`Dispatchers.IO` / `Dispatchers.Default` **都不是 `Delay`**
 * ⇒ 统一回落到**全局唯一**的 `kotlinx.coroutines.DefaultExecutor` 线程。
 *
 * 真机实证（2026-11-19，案卷 §3.22）：那根线程被高德 SDK 的 ART dex 校验**卡住 342.903 秒**
 * ⇒ **全 App 的超时一起失效**（20 s 超时迟了 **343.5 秒**才触发）⇒ 表息屏时连接流程挂
 * **5 分 43 秒**、取数也挂 ⇒ 违反 PRD `F-WEAR-48`「取不到就等下个周期、**不阻塞**」。
 *
 * ⇒ 协议级的「**最多等多久**」必须有**自己的定时线程** ⇒ 与任何派发器 / 主线程 /
 * 全局线程**都无关**。
 *
 * ## 语义（**在公共层实现，此处只做转发**）
 *
 * - **到点** ⇒ 取消 `block` 正在等的那个**挂起点**（否则协程泄漏）⇒ 返回 `null`；
 * - **`block` 自己抛 `CancellationException`** ⇒ **原样透传**（**绝不当成「超时」吞掉**）
 *   —— 上层取消必须原样冒上去。
 *
 * ## 可注入
 *
 * [HuaweiSession] / [HuaweiHealthDriver] 都用**构造参数**接收本接口（默认 [HuaweiDeadline.Default]）
 * ⇒ 单测可以注入**虚拟时钟**实现（`runTest` 的 `TestDispatcher` 实现了 `Delay`）。
 *
 * @see com.gohiking.core.wearable.driver.deadline.ProtocolDeadline 公共层实现（**机制本体**）
 */
typealias HuaweiDeadline = ProtocolDeadline

/**
 * **生产实现**：自己的 `ScheduledExecutorService`（**单根守护线程**）—— **公共层实现**。
 *
 * ⚠ 线程名默认取 [HuaweiDeadline.TIMER_THREAD_NAME]（= `wearable-protocol-deadline`）。
 *
 * @see com.gohiking.core.wearable.driver.deadline.ScheduledProtocolDeadline 公共层实现
 */
typealias ScheduledHuaweiDeadline = ScheduledProtocolDeadline

/**
 * **墙钟预算**（**不依赖任何定时器** ⇒ 定时器线程被占住 / 进程被冻结时也能自救）。
 *
 * ⚠ huawei 侧原实现与公共层 [ProtocolWallClockBudget] **逐字同形**
 * （构造参数 `nowNs` / `budgetMs` + `expired()` / `usedMs()` / `budgetMs`）⇒ ⇒ 直接别名。
 *
 * @see com.gohiking.core.wearable.driver.deadline.ProtocolWallClockBudget 公共层实现
 */
internal typealias HuaweiWallClockBudget = ProtocolWallClockBudget
