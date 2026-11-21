package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HuaweiQueryAvailable] —— **0x0116 QueryAvailable** 的协议编解码单元测试（**纯 JVM**）。
 *
 * ## ⚠⚠ 为什么必须有这一份（审查修复：STD-2-01）
 *
 * - `0x0116` 是官方握手的**第 2 步**（`0x0101` → **`0x0116`** → `0x0133` → `0x012C` → `0x0128`）
 *   ⇒ ⇒ 漏发它 ⇒ 表侧可能**静默丢弃**后面的首配请求（真机实测：op=0x01 时表一个字节都不回）；
 * - ⚠ 但此前**全仓没有任何单测**（只有 `HuaweiHandshakeTest.kt` 的注释提到命令字）
 *   ⇒ ⇒ 载荷形状改了 / 状态值读错了 ⇒ 没有任何测试会红。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * | # | 钉死的点 | 反向验证（改动必须让这些测试变红） |
 * |---|---|---|
 * | 1 | 请求帧 = **命令字 + TLV(0x01, 空值)**（真机 TX 逐字节） | 载荷形状一改 ⇒ 表侧不认 ⇒ 静默丢弃 |
 * | 2 | 响应状态 **0 / 1 / −1** 三种取值各自读对 | 把 −1 当成 255 ⇒ 「未知」被当成「可用」 |
 * | 3 | **缺状态 ⇒ 抛异常**（不是静默当 0） | 静默当 0 ⇒ 官方 App 那边会终止握手，我们这边还在跑 |
 */
class HuaweiQueryAvailableTest {

    // ------------------------------------------------------------------ ① 请求帧

    @Test
    fun `请求帧的命令字是 0116`() {
        val frame = HuaweiQueryAvailable.requestFrame()

        assertEquals(0x0116, frame.command)
        assertEquals(0x01, frame.serviceId)
        assertEquals(0x16, frame.commandId)
        assertEquals(HuaweiFrameControl.SINGLE, frame.control)
    }

    @Test
    fun `请求帧的载荷逐字节等于真机 TX`() {
        val frame = HuaweiQueryAvailable.requestFrame()

        // ⚠⚠ **真机 TX 逐字节**：`5a 00 05 00 0116 0100`
        //   ⇒ payload = 命令字 `01 16` + TLV(tag=0x01, len=0)
        assertArrayEquals(byteArrayOf(0x01, 0x16, 0x01, 0x00), frame.payload)
    }

    @Test
    fun `请求帧的 TLV 只有一个 tag 为 0x01 的空值`() {
        val frame = HuaweiQueryAvailable.requestFrame()

        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertEquals(1, tlvs.size)
        assertEquals(0x01, tlvs[0].tag)
        assertTrue("TLV 0x01 的值必须是空的", tlvs[0].value.isEmpty())
    }

    // ------------------------------------------------------------------ ② 响应状态

    @Test
    fun `响应状态 1 是可用`() {
        // ⚠ 真机 RX 逐字节：`5a 00 06 00 0116 010101` ⇒ TLV(0x01, 值 = 0x01)
        val frame = responseFrame(byteArrayOf(0x01))

        assertEquals(HuaweiQueryAvailable.STATUS_AVAILABLE, HuaweiQueryAvailable.parseResponse(frame))
        assertEquals(1, HuaweiQueryAvailable.parseResponse(frame))
    }

    @Test
    fun `响应状态 0 是不可用`() {
        val frame = responseFrame(byteArrayOf(0x00))

        assertEquals(HuaweiQueryAvailable.STATUS_UNAVAILABLE, HuaweiQueryAvailable.parseResponse(frame))
        assertEquals(0, HuaweiQueryAvailable.parseResponse(frame))
    }

    @Test
    fun `响应状态 0xFF 是未知 读成 -1`() {
        // ⚠⚠ **-1 是有符号的**（`0xFF` 作为 Byte ⇒ 符号扩展 ⇒ −1）
        //   ⇒ 若按无符号读成 255 ⇒ 「未知」被当成「可用」⇒ 官方 App 那边会继续、表这边语义反了
        val frame = responseFrame(byteArrayOf(0xFF.toByte()))

        assertEquals(HuaweiQueryAvailable.STATUS_UNKNOWN, HuaweiQueryAvailable.parseResponse(frame))
        assertEquals(-1, HuaweiQueryAvailable.parseResponse(frame))
    }

    @Test
    fun `响应状态值缺失时按未知处理`() {
        // ⚠ TLV 0x01 在但**值是空的** ⇒ 没有状态 ⇒ 未知（不是 0）
        val frame = responseFrame(ByteArray(0))

        assertEquals(HuaweiQueryAvailable.STATUS_UNKNOWN, HuaweiQueryAvailable.parseResponse(frame))
    }

    @Test
    fun `响应缺少 TLV 0x01 时抛异常而不是静默当 0`() {
        // ⚠⚠ **缺失 ≠ 0**（官方 App 在 0 时会终止握手 ⇒ 静默当 0 会让我们「以为表在拒绝」）
        val frame = HuaweiFrame(
            command = HuaweiQueryAvailable.COMMAND,
            payload = byteArrayOf(0x01, 0x16) + HuaweiTlvCodec.build(
                listOf(HuaweiTlv(0x02, byteArrayOf(0x01))),
            ),
            control = HuaweiFrameControl.SINGLE,
        )

        try {
            HuaweiQueryAvailable.parseResponse(frame)
            fail("缺少状态值必须抛异常")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
            assertTrue(
                "异常消息要写明缺状态：" + e.message,
                requireNotNull(e.message).contains("缺少状态"),
            )
        }
    }

    @Test
    fun `响应 TLV 解析失败时抛异常`() {
        val frame = HuaweiFrame(
            command = HuaweiQueryAvailable.COMMAND,
            payload = byteArrayOf(0x01, 0x16, 0x05),
            control = HuaweiFrameControl.SINGLE,
        )

        try {
            HuaweiQueryAvailable.parseResponse(frame)
            fail("TLV 解析失败必须抛异常")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
        }
    }

    // ------------------------------------------------------------------ ③ 常量

    @Test
    fun `三个状态常量就是官方口径`() {
        // ⚠ 反编译口径：`0` = 不可用、`1` = 可用、`-1` = 未知
        assertEquals(1, HuaweiQueryAvailable.STATUS_AVAILABLE)
        assertEquals(0, HuaweiQueryAvailable.STATUS_UNAVAILABLE)
        assertEquals(-1, HuaweiQueryAvailable.STATUS_UNKNOWN)
        assertEquals(0x0116, HuaweiQueryAvailable.COMMAND)
    }

    // ------------------------------------------------------------------ 辅助

    /** 造一个 `0x0116` 的响应帧（TLV 0x01 = 给定的值）。 */
    private fun responseFrame(statusValue: ByteArray): HuaweiFrame = HuaweiFrame(
        command = HuaweiQueryAvailable.COMMAND,
        payload = byteArrayOf(0x01, 0x16) + HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x01, statusValue)),
        ),
        control = HuaweiFrameControl.SINGLE,
    )
}
