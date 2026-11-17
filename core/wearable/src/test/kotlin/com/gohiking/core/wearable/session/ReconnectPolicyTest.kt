package com.gohiking.core.wearable.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ReconnectPolicy]（WEARABLE §6.2「指数退避：1s / 2s / 4s / 8s / 15s / 30s 封顶」）。
 *
 * 关键不是「会重连」，而是「**会停**」：戒指不在身边时无限重试 = 整段行程反复唤醒射频。
 */
class ReconnectPolicyTest {

    @Test
    fun `退避阶梯与设计文档一致`() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L), ReconnectPolicy.BACKOFF_MS)
    }

    @Test
    fun `逐次退避按阶梯递增`() {
        val waits = (0 until ReconnectPolicy.BACKOFF_MS.size).map { ReconnectPolicy.backoffMs(it) }

        assertEquals(ReconnectPolicy.BACKOFF_MS, waits)
    }

    @Test
    fun `超过阶梯长度后封顶不再增长`() {
        assertEquals(30_000L, ReconnectPolicy.backoffMs(6))
        assertEquals(30_000L, ReconnectPolicy.backoffMs(100))
    }

    @Test
    fun `负数尝试次数按第一次处理`() {
        assertEquals(1_000L, ReconnectPolicy.backoffMs(-1))
    }

    @Test
    fun `达到上限后不再重试`() {
        assertTrue(ReconnectPolicy.shouldRetry(0))
        assertTrue(ReconnectPolicy.shouldRetry(ReconnectPolicy.MAX_ATTEMPTS - 1))
        assertFalse(ReconnectPolicy.shouldRetry(ReconnectPolicy.MAX_ATTEMPTS))
    }

    @Test
    fun `总等待时长在三分钟量级`() {
        // 覆盖「走出电梯 / 转个身」这类瞬时断链，又不至于整段行程都在连
        val total = (0 until ReconnectPolicy.MAX_ATTEMPTS).sumOf { ReconnectPolicy.backoffMs(it) }

        assertEquals(180_000L, total)
    }
}
