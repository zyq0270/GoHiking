package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

/**
 * **握手阶段的截止时间**（PRD `F-WEAR-50`）—— 握手**不再依赖全局定时器线程**。
 *
 * ## ⚠⚠ 之前错在哪
 *
 * `HuaweiHandshake` 里有 **3 处** `withTimeout(remainMs) { channel.readFrame() }`
 * ⇒ 定时任务挂在**全局唯一**的 `kotlinx.coroutines.DefaultExecutor` 线程上
 * ⇒ 那根线程被第三方 SDK 卡住时（真机实测 **342.9 s**）⇒ **握手也会挂**
 * ⇒ 连接界面一直转（真机：挂 **5 分 43 秒**）。
 *
 * ⇒ 现在 3 处全部换成 [HuaweiDeadline.within]（**自己的定时线程**）
 * ⇒ 到点返回 `null`（= 没拿到帧）⇒ 调用点按「表没回包」处理，**不让超时以异常冒上去**。
 *
 * ## 被测事实
 *
 * | # | 事实 |
 * |---|---|
 * | S1 | 表一条都不回 ⇒ 握手**按预算**失败（**不挂死**） |
 * | S1b | **全局定时器线程被占住**时 ⇒ 握手**仍按预算**失败（旧实现必失败） |
 */
class HuaweiHandshakeDeadlineTest {

    // ------------------------------------------------------------------ S1 按预算返回

    @Test
    fun `表一条都不回时握手按预算返回不挂死`() = runBlocking {
        val channel = SilentChannel()

        val start = System.nanoTime()
        var caught: Throwable? = null
        try {
            HuaweiHandshake(
                channel = channel,
                localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
                localDeviceName = "测试手机",
                responseTimeoutMs = RESPONSE_TIMEOUT_MS,
                // ⚠ 注入**生产**的截止时间（自带定时线程 ⇒ 不依赖全局那根）
                deadline = HuaweiDeadline.Default,
            ).handshake()
        } catch (e: Throwable) {
            caught = e
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L

        // ⚠ 超时**不能以异常冒到上层**：握手层把它翻译成「连接失败」（`DeviceConnectionException`）
        assertTrue(
            "表不回包 ⇒ 握手必须失败（实际拿到 ${caught}）",
            caught is DeviceConnectionException,
        )
        assertEquals(
            "失败原因必须是「设备没响应」",
            com.gohiking.core.wearable.domain.DeviceReason.DEVICE_NOT_POWERED,
            (caught as DeviceConnectionException).reason,
        )
        assertTrue(
            "耗时 ${elapsedMs}ms 必须在 ${RESPONSE_TIMEOUT_MS}+500=${RESPONSE_TIMEOUT_MS + 500}ms 内（**不挂死**）",
            elapsedMs <= RESPONSE_TIMEOUT_MS + 500,
        )
    }

    // ------------------------------------------------------------------ S1b 全局线程被占住

    @Test
    fun `全局定时器线程被占住时握手仍按预算返回`() = runBlocking {
        // ⚠⚠ 占住**全局唯一**的那根定时线程 ⇒ 复现真机病根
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
            var caught: Throwable? = null
            withContext(Dispatchers.IO) {
                try {
                    HuaweiHandshake(
                        channel = channel,
                        localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
                        localDeviceName = "测试手机",
                        responseTimeoutMs = RESPONSE_TIMEOUT_MS,
                        deadline = HuaweiDeadline.Default,
                    ).handshake()
                } catch (e: Throwable) {
                    caught = e
                }
            }
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L

            assertTrue(
                "表不回包 ⇒ 握手必须失败（实际拿到 ${caught}）",
                caught is DeviceConnectionException,
            )
            assertTrue(
                "耗时 ${elapsedMs}ms 必须 ≤ ${RESPONSE_TIMEOUT_MS + 1_000}ms" +
                    "（旧实现用 withTimeout ⇒ 会被全局线程拖成分钟级）",
                elapsedMs <= RESPONSE_TIMEOUT_MS + 1_000,
            )
        } finally {
            // ⚠⚠ **一定要放开**！否则同 JVM 里其它测试全被拖慢
            gate.countDown()
        }
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * **静默假通道**：**表一条都不回**（`readFrame()` 永远挂起）。
     *
     * ⚠ 「表不回包」= 表息屏 / 表在忙 / 链路半死 ⇒ 真机上就是**等到超时**。
     */
    private class SilentChannel : HuaweiChannel {

        override suspend fun writeFrame(frame: HuaweiFrame) = Unit

        override suspend fun readFrame(): HuaweiFrame {
            // ⚠ 永远挂起（表一条都不回）⇒ 只有截止时间能掐断
            kotlinx.coroutines.awaitCancellation()
        }

        override fun close() = Unit
    }

    private companion object {
        /** 单步等回包的超时（毫秒）—— 刻意很短 ⇒ 测试跑得快。 */
        const val RESPONSE_TIMEOUT_MS: Long = 500
    }
}
