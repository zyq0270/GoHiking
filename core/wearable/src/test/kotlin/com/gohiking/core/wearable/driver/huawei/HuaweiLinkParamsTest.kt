package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HuaweiLinkParams] —— **0x0101** 的已知答案向量（KAT）。
 *
 * ⚠ 纪律依据：DEV-DESIGN **D-84「协议事实必须用真实帧复核」** ⇒ 字节全部来自
 * [HuaweiCaptureVectors]（由 `frames_5a.json` 生成，**不是手抄**）。
 */
class HuaweiLinkParamsTest {

    @Test
    fun `请求字节逐字节等于真机 TX`() {
        val frame = HuaweiLinkParams.requestFrame()

        assertEquals(0x0101, frame.command)
        assertArrayEquals(
            HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_TX_PAYLOAD),
            frame.payload,
        )
    }

    @Test
    fun `响应的各个 TLV 逐个对上`() {
        val params = HuaweiLinkParams.parse(
            frame(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD)),
        )

        // ⚠ TLV1（协议版本）真机是 **0x02**（规格表写 0x01 ⇒ 以真机为准）
        assertEquals(2, params.protocolVersion)
        assertEquals(1022, params.sliceSize)
        assertEquals(990, params.mtu)
        assertEquals(0, params.intervalMs)
        assertEquals(4, params.deviceSupportType)
        assertEquals(0, params.bondState)
    }

    @Test
    fun `authVersion 取 TLV5 的 value 1 而不是 value 0`() {
        val params = HuaweiLinkParams.parse(
            frame(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD)),
        )

        // ⚠ 真机 TLV5 = `00 01` + 16B nonce ⇒ authVersion 在 **value[1]**
        assertEquals(1, params.authVersion)
        assertEquals(16, params.serverNonce.size)
        assertEquals("879edf152b3c8175247df952c384927e", params.serverNonce.toHex())
    }

    @Test
    fun `响应没有 TLV 0x0C 时 encryptMethod 取 0`() {
        // ⚠ 真机 RX 里**确实没有** 0x0C（encryptMethod）⇒ 缺省必须是 0
        val params = HuaweiLinkParams.parse(
            frame(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD)),
        )

        assertEquals(0, params.encryptMethod)
    }

    @Test
    fun `TLV 里有 0x0C 时能取到 encryptMethod`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvPart())).toMutableList()
        tlvs += HuaweiTlv(0x0C, byteArrayOf(0x01))

        val params = HuaweiLinkParams.parse(
            frame(byteArrayOf(0x01, 0x01) + HuaweiTlvCodec.build(tlvs)),
        )

        assertEquals(1, params.encryptMethod)
    }

    @Test
    fun `deviceSupportType 不是 4 时抛不支持`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvPart())).toMutableList()
        val index = tlvs.indexOfFirst { it.tag == 0x07 }
        tlvs[index] = HuaweiTlv(0x07, byteArrayOf(0x02))

        try {
            HuaweiLinkParams.parse(frame(byteArrayOf(0x01, 0x01) + HuaweiTlvCodec.build(tlvs)))
            fail("deviceSupportType ≠ 4 必须抛 UNSUPPORTED")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.UNSUPPORTED, e.reason)
        }
    }

    @Test
    fun `响应缺少 deviceSupportType 时按设备没在工作处理`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvPart())).filter { it.tag != 0x07 }

        try {
            HuaweiLinkParams.parse(frame(byteArrayOf(0x01, 0x01) + HuaweiTlvCodec.build(tlvs)))
            fail("缺少 deviceSupportType 必须抛异常")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
        }
    }

    @Test
    fun `请求帧是五个空值 TLV 且顺序为 1 2 3 4 10`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(HuaweiLinkParams.requestFrame().tlvBytes))

        assertEquals(5, tlvs.size)
        assertEquals(listOf(0x01, 0x02, 0x03, 0x04, 0x10), tlvs.map { it.tag })
        assertTrue(tlvs.all { it.value.isEmpty() })
    }

    @Test
    fun `真机响应的 TLV 分解是七个 TLV`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvPart()))

        assertEquals(7, tlvs.size)
        assertEquals(listOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x07, 0x09), tlvs.map { it.tag })
        assertEquals(18, tlvs[4].size)
        assertNull(HuaweiTlvCodec.find(tlvs, 0x06))
        assertNull(HuaweiTlvCodec.find(tlvs, 0x0C))
    }

    private fun tlvPart(): ByteArray {
        val payload = HuaweiCaptureVectors.hex(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD)
        return payload.copyOfRange(2, payload.size)
    }

    private fun frame(payload: ByteArray) = HuaweiFrame(
        command = 0x0101,
        payload = payload,
        control = HuaweiFrameControl.SINGLE,
    )
}
