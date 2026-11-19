package com.gohiking.core.wearable.driver.huawei

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **周期刷新**（PRD `F-WEAR-48` ④）—— 华为表**真的**接上周期取数。
 *
 * ## ⚠⚠ 真机查实的缺口（2026-11-19）
 *
 * `HealthDriver.supportsSnapshotRefresh` 默认 `false`，`HuaweiSession` **没覆盖**
 * ⇒ 编排层 `HealthRepositoryImpl.startFetchLoop` **直接 return**
 * ⇒ **一次失败 = 之后再也不会自动重试**（只有用户手动重连）
 * ⇒ 编排层写好的「睡到计划时刻 → 触发一次 → **不论成败**都推进计划 → 睡下一轮」**白写了**。
 *
 * ## 被测事实
 *
 * | # | 事实 |
 * |---|---|
 * | S3 | `supportsSnapshotRefresh` = `true` |
 * | S4 | 表一条都不回 ⇒ 返回 `false`、**不抛异常**、**在上限内**返回 |
 * | S5 | **只取新块**（不重拉全量）⇒ 第二次刷新只请求比上次新的块（**允许多取 1 块**用于确认） |
 * | S6 | **与连接阶段那次取数串行** ⇒ 同一时刻**只有一轮命令在飞** |
 */
class HuaweiSnapshotRefreshTest {

    // ------------------------------------------------------------------ S3 能力位

    @Test
    fun `本驱动支持按需刷新`() {
        val session = huaweiTestSession(HuaweiFakeMinuteChannel(blockCount = 1))

        assertTrue(
            "⚠ 必须覆盖成 true ⇒ 否则编排层的取数循环直接 return（PRD F-WEAR-48 ④）",
            session.supportsSnapshotRefresh,
        )
    }

    // ------------------------------------------------------------------ S4 失败不抛

    @Test
    fun `表一条都不回时刷新返回 false 且不抛且在上限内`() = runBlocking {
        // ⚠ **静默表**（一条都不回）⇒ 模拟表息屏
        val channel = HuaweiFakeMinuteChannel(blockCount = 3, silent = true)
        val session = huaweiTestSession(
            channel = channel,
            // ⚠ **真实的截止时间**（生产实现 ⇒ 真实时钟）
            deadline = HuaweiDeadline.Default,
            // ⚠ 单步超时与整轮上限都调小 ⇒ 测试跑得快、且能断言「有界」
            refreshResponseTimeoutMs = 300,
            refreshTotalBudgetMs = 2_000,
        )

        val start = System.nanoTime()
        var caught: Throwable? = null
        val result = try {
            session.refreshSnapshot()
        } catch (e: Throwable) {
            caught = e
            false
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L

        assertEquals("⚠ 刷新**绝不抛异常**（实际抛了 ${caught}）", null, caught)
        assertFalse("表一条都不回 ⇒ 必须返回 false", result)
        assertTrue(
            "耗时 ${elapsedMs}ms 必须在 300+1500=1800ms 内（**单轮有界**）",
            elapsedMs <= 1_800,
        )
    }

    // ------------------------------------------------------------------ S5 只取新块

    @Test
    fun `第二次刷新只请求比上次新的块不重拉全量`() = runTest {
        val channel = HuaweiFakeMinuteChannel(blockCount = 5)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        // ① 连接阶段那次取数（**全量** ⇒ 顺便把水位线立起来）
        val first = session.fetchRecentSamples()
        assertEquals("连接阶段那次必须把 5 块都取到", 5 * 2, first.size)
        assertEquals(
            "连接阶段那次是**降序**取块（先取最新的）",
            listOf(4, 3, 2, 1, 0),
            channel.requestedBlocks,
        )
        // ⚠ 把连接阶段那批样本排空（后面只断言**刷新这一轮**产出多少）
        drainSamples(session)

        // ② 表侧又攒了一块（⇒ 块数 5 → 6）
        channel.blockCount = 6

        // ③ 周期刷新 ⇒ **只取新块**
        val refreshed = session.refreshSnapshot()

        assertTrue("刷新必须取到新数据", refreshed)
        assertEquals(
            "⚠ 刷新只准请求「比上次新的块」+ **1 块用于确认**" +
                "（绝不能重拉全量 —— 真机表一次只肯给 ~54~184 块）",
            listOf(4, 3, 2, 1, 0, 5, 4),
            channel.requestedBlocks,
        )
        assertEquals(
            "刷新只产出**新块**的样本（1 块 × 1 分钟 × 2 项）",
            2,
            drainSamples(session),
        )
    }

    // ------------------------------------------------------------------ S6 串行

    @Test
    fun `刷新与连接阶段那次取数串行（同一时刻只有一轮命令在飞）`() = runTest {
        // ⚠ **回包有延迟** ⇒ 两轮若并发 ⇒ 一定能看到「两条命令同时在飞」
        val channel = HuaweiFakeMinuteChannel(blockCount = 4, responseDelayMs = 100)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        // ⚠ **同时**发起两轮（连接阶段那次 + 周期刷新）
        val connectRound = async { session.fetchRecentSamples() }
        val refreshRound = async { session.refreshSnapshot() }
        connectRound.await()
        refreshRound.await()

        assertEquals(
            "⚠ 同一台设备**同一时刻只能有一轮命令在飞**" +
                "（`AmbientFetchLoop` 的 KDoc 也这么写）",
            1,
            channel.maxConcurrentCommands,
        )
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * **排空会话缓冲里的样本**（数一数这一轮发出了多少）。
     *
     * ⚠ 样本流是**长驻**的（永不结束）⇒ 这里靠**超时**收尾（虚拟时钟 ⇒ 不耗时）。
     */
    private suspend fun drainSamples(session: HuaweiSession): Int {
        var count = 0
        withTimeoutOrNull(1_000) {
            session.samples().collect { count++ }
        }
        return count
    }
}
