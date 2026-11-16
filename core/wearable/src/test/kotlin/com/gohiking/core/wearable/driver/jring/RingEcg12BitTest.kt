package com.gohiking.core.wearable.driver.jring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ECG 12-bit 打包 / 解包（SDK 规则：`even = a + ((b & 0x0F) << 8)`、`odd = ((b & 0xF0) >> 4) + (c << 4)`）。
 *
 * 覆盖的核心断言：**12 个样本往返一致**（含 0 与 4095 的边界值）。
 */
class RingEcg12BitTest {

    @Test
    fun `解包得到 12 个样本`() {
        val samples = RingEcg12Bit.decode(ecgFrame(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)))

        assertEquals(12, samples.size)
    }

    @Test
    fun `打包解包往返一致`() {
        val original = listOf(0, 1, 2047, 2048, 4095, 100, 200, 300, 4000, 12, 34, 56)

        val samples = RingEcg12Bit.decode(ecgFrame(original))

        assertEquals(original, samples)
    }

    @Test
    fun `打包结果是 18 字节`() {
        val packed = RingEcg12Bit.encode(List(12) { 0 })

        assertEquals(18, packed.size)
    }

    @Test
    fun `帧太短时解包返回空列表`() {
        val samples = RingEcg12Bit.decode(byteArrayOf(0x2B, 0x01))

        assertTrue(samples.isEmpty())
    }

    @Test
    fun `奇数个样本无法打包`() {
        val failed = runCatching { RingEcg12Bit.encode(listOf(1, 2, 3)) }.isFailure

        assertTrue(failed)
    }

    @Test
    fun `超出 12-bit 范围的样本无法打包`() {
        val failed = runCatching { RingEcg12Bit.encode(listOf(4096, 0)) }.isFailure

        assertTrue(failed)
    }

    /** 造一帧 `0x2B`：b1 = 状态，b2..b19 = 打包后的样本。 */
    private fun ecgFrame(samples: List<Int>): ByteArray {
        val payload = RingEcg12Bit.encode(samples)
        val frame = ByteArray(20)
        frame[0] = 0x2B
        frame[1] = 0x01
        payload.copyInto(frame, destinationOffset = 2)
        return frame
    }
}
