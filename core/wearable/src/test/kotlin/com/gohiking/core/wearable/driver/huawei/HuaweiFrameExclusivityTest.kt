package com.gohiking.core.wearable.driver.huawei

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **帧读取独占**（PRD `F-WEAR-48` ④ / 案卷 §3.22 O1）。
 *
 * ## ⚠⚠ 之前错在哪
 *
 * 样本流（[HuaweiSession.samples]）与取数（`0x070A` / `0x070B`）**共用同一条帧队列**
 * ⇒ 一旦「有订阅者」时发起取数 ⇒ **回包可能被 `samples()` 先领走**
 * ⇒ `awaitResponseOrNull()` **永远等不到** ⇒ 又是一个「等一个永远不来的帧」。
 *
 * ⇒ 现在用一把 **[Mutex]**（协程锁，不是 `synchronized`）落实独占：
 * - **取数 / 收尾**：**整轮**持有；
 * - **样本流**：**每读一帧**取一次（不长时间霸占，但取数期间读不到帧）。
 *
 * ## ⚠⚠ 样本流**绝不**「占着锁去阻塞等一帧」
 *
 * 表息屏时业务命令**一律不回包**（真机实测）⇒ 那一等就是几分钟
 * ⇒ 拿着独占锁去等 ⇒ **取数会被饿死** ⇒ 等于把 bug 换了个地方。
 * ⇒ 所以样本流走「**看一眼 ⇒ 没有就歇一会儿**」（[HuaweiPeekableChannel]），
 * **歇的时候不占锁**。
 *
 * ## 被测事实
 *
 * | # | 事实 |
 * |---|---|
 * | S2 | **有订阅者**时取数**仍拿到自己的回包**；订阅者只拿到**非响应帧** |
 */
class HuaweiFrameExclusivityTest {

    @Test
    fun `有订阅者时取数仍拿到自己的回包`() = runTest {
        // ⚠ 噪声帧 = 表侧主动推送的**非响应帧**（不是任何命令的回包）
        val noise = HuaweiFrame(
            command = 0x0138,
            payload = byteArrayOf(0x01, 0x38, 0x01, 0x00),
            control = HuaweiFrameControl.SINGLE,
        )
        // ⚠⚠ `readDelayMs = 300` ⇒ **回包已在队列里、而取数还没来取**的窗口
        //   ⇒ 没有独占锁时，订阅者会在这段时间里**把回包领走**（⇒ 取数永远等不到）
        val channel = HuaweiFakeMinuteChannel(
            blockCount = 5,
            readDelayMs = 300,
            noiseFrames = listOf(noise),
        )
        // ⚠ **虚拟时钟** ⇒ 轮询节奏是虚拟的（测试跑得快、结果确定）
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        // ① 订阅者先跑起来（把噪声帧领走）
        val subscriber = launch {
            session.samples().collect { }
        }
        delay(HuaweiSession.SAMPLE_POLL_INTERVAL_MS + 50)

        // ② **并发**取数（这一轮必须拿到**自己的**回包）
        val samples = session.fetchMinuteSamples(
            startUnixSeconds = HuaweiFakeMinuteChannel.BASE_START_SECONDS,
            endUnixSeconds = HuaweiFakeMinuteChannel.BASE_START_SECONDS + 3600,
            maxBlocks = 16,
            responseTimeoutMs = 5_000,
            totalTimeoutMs = 30_000,
        )

        subscriber.cancel()

        // ⚠⚠ **回包必须被取数那条路（阻塞读）领走** ⇒ 取数才拿得到数据
        assertEquals(
            "取数必须拿到 5 块的数据（回包没被订阅者领走）",
            5 * 2,
            samples.size,
        )
        assertEquals(
            "回包（0x070A / 0x070B）必须走「阻塞读」那条路",
            listOf(
                HuaweiBusinessCommand.COMMAND_MINUTE_COUNT,
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
                HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK,
            ),
            channel.readFrames.map { it.command },
        )
        assertTrue(
            "订阅者只准拿到**非响应帧**（不得领走任何回包）",
            channel.peekedFrames.none {
                it.command == HuaweiBusinessCommand.COMMAND_MINUTE_COUNT ||
                    it.command == HuaweiBusinessCommand.COMMAND_MINUTE_BLOCK
            },
        )
        assertEquals(
            "订阅者只拿到那 1 个噪声帧",
            listOf(0x0138),
            channel.peekedFrames.map { it.command },
        )
    }

    @Test
    fun `取数期间样本流读不到帧`() = runTest {
        val channel = HuaweiFakeMinuteChannel(blockCount = 3, readDelayMs = 300)
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val subscriber = launch {
            session.samples().collect { }
        }
        delay(HuaweiSession.SAMPLE_POLL_INTERVAL_MS + 50)

        // ⚠ 取数整轮持有独占锁 ⇒ 这期间订阅者**一次都读不到**
        session.fetchMinuteSamples(
            startUnixSeconds = HuaweiFakeMinuteChannel.BASE_START_SECONDS,
            endUnixSeconds = HuaweiFakeMinuteChannel.BASE_START_SECONDS + 3600,
            maxBlocks = 16,
            responseTimeoutMs = 5_000,
            totalTimeoutMs = 30_000,
        )

        subscriber.cancel()

        assertEquals(
            "订阅者一个帧都不许读到（全部被取数那条路领走）",
            0,
            channel.peekedFrames.size,
        )
    }
}
