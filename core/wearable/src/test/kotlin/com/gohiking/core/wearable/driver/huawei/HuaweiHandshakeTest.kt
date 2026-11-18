package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HuaweiHandshake] —— **用假 channel 跑完整条 HiChain3 握手**（本批次的核心价值）。
 *
 * ## ⚠ 关于「派生出的 token == 真机 step1 响应的 token」这条断言
 *
 * **做不到**：真机 step1 响应的 token 由「真机 pin code + 真机 seed + 真机 randSelf」算出，
 * 而 **抓包里没有 0x012C 帧 ⇒ 真机 pin code 不可得**
 * （`inventory.json` 明确标注：pin code 机制是「L1（源码）+ L2（**本次抓包无 0x012C 帧**）」）。
 * ⇒ token 与 psk 都算不出来 ⇒ **KDF 链的绝对正确性在 PC 上无法证明**。
 *
 * ⇒ 本测试改为**自洽的假设备**（[HuaweiFakeChannel]：按**规格公式独立重算** token / returnCodeMac，
 * 测试里的实现与生产代码**分开写**）⇒ 证明的是**接线正确**
 * （哪个字节进哪个公式、message 怎么拼、两种顺序的兜底能生效），
 * 而**不是**「真机上的绝对值一致」。
 *
 * ⚠ 假设备**故意用第二种 message 顺序**（`SELF_PEER`）⇒ 生产实现必须靠「两种顺序都算一遍」
 * 才能对上 ⇒ 这条断言锁住了那个兜底逻辑。
 */
class HuaweiHandshakeTest {

    @Test
    fun `假 channel 跑完整条握手`() = runTest {
        val channel = HuaweiFakeChannel()
        val subject = HuaweiHandshake(
            channel = channel,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "hxzhang的手机",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            random = deterministicRandom(),
        )

        val result = subject.handshake()

        // ① 0x0101
        assertEquals(1022, result.linkParams.sliceSize)
        assertEquals(1, result.linkParams.authVersion)
        assertEquals(4, result.linkParams.deviceSupportType)
        // ③ 0x0133
        assertEquals("24:81:C7:5E:80:2D", result.negotiation.deviceBtMac)
        // ④ step4 响应回显 appId
        assertEquals("com.huawei.health", result.appId)
    }

    @Test
    fun `派生出的 token 与假设备算出的一致`() = runTest {
        val channel = HuaweiFakeChannel()
        val result = handshake(channel)

        // 假设备算的 token（**测试里独立重算**）vs 生产实现派生的 token
        assertArrayEquals(channel.expectedToken, result.keys.token)
    }

    @Test
    fun `message 顺序对不上时靠第二种顺序兜住`() = runTest {
        val channel = HuaweiFakeChannel()
        val result = handshake(channel)

        // ⚠ 假设备用的是 **SELF_PEER**（第二种）⇒ 实现必须兜住它
        assertEquals(HuaweiMessageOrder.SELF_PEER, result.keys.messageOrder)
    }

    @Test
    fun `returnCodeMac 校验通过`() = runTest {
        val channel = HuaweiFakeChannel()
        val result = handshake(channel)

        // 握手没抛异常 ⇒ 校验已通过；这里再显式断言一次
        assertTrue(HuaweiSessionKeys.checkReturnCodeMac(result.keys.psk, channel.expectedReturnCodeMac))
    }

    @Test
    fun `派生出的 dataKey 能解密加密容器`() = runTest {
        val channel = HuaweiFakeChannel()
        val result = handshake(channel)

        val plainTlv = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x42))))
        val encrypted = HuaweiCryptoChannel.encrypt(
            dataKey = result.keys.dataKey,
            command = 0x0107,
            plainTlvPayload = plainTlv,
            iv = ByteArray(16) { it.toByte() },
        )

        assertArrayEquals(plainTlv, HuaweiCryptoChannel.decrypt(result.keys.dataKey, encrypted))
    }

    @Test
    fun `真机的加密帧用错密钥解不出`() = runTest {
        val channel = HuaweiFakeChannel()
        val result = handshake(channel)

        val real = HuaweiFrame(
            command = 0x0137,
            payload = HuaweiCaptureVectors.hex(HuaweiCaptureVectors.ENCRYPTED_0137_TX_PAYLOAD),
            control = HuaweiFrameControl.SINGLE,
        )

        // 真机的 0x0137 帧用**别的**密钥 ⇒ GCM tag 校验必然失败
        assertEquals(null, HuaweiCryptoChannel.decrypt(result.keys.dataKey, real))
    }

    @Test
    fun `token 对不上时握手失败`() = runTest {
        val channel = HuaweiFakeChannel(tamperToken = true)

        try {
            handshake(channel)
            fail("token 对不上必须失败")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
        }
    }

    @Test
    fun `握手发出的请求顺序是 0101 0116 0133 012C 0128 0128 0128`() = runTest {
        val channel = HuaweiFakeChannel()
        handshake(channel)

        // ⚠ 顺序**对齐官方 App**（2026-11-18 反编译实证）：
        //   0x0101 → 0x0116(QueryAvailable) → 0x0133 → 0x012C(pin code) → 0x0128 四步
        //   （op=0x02 跳过 step3 ⇒ 0x0128 共 3 帧）
        assertEquals(
            listOf(0x0101, 0x0116, 0x0133, 0x012C, 0x0128, 0x0128, 0x0128),
            channel.written.map { it.command },
        )
    }

    @Test
    fun `op 为 0x01 时四步都走通且 requestId 四步共用`() = runTest {
        val channel = HuaweiFakeChannel()
        val subject = HuaweiHandshake(
            channel = channel,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "hxzhang的手机",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            random = deterministicRandom(),
        )

        val result = subject.handshake()

        assertEquals("com.huawei.health", result.appId)
        // op=0x01 **要走** step3 ⇒ 0x0128 共 4 帧
        val deviceAuth = channel.written.filter { it.command == HuaweiHiChain.DEVICE_AUTH_COMMAND }
        assertEquals(4, deviceAuth.size)
        // ⚠ 四个 step **共用同一个 requestId**（TLV 0x03）
        //   ⚠ ByteArray 不覆写 equals ⇒ 必须比内容（hex），不能用 distinct()
        val requestIds = deviceAuth.map { frame ->
            HuaweiTlvCodec.parse(frame.tlvBytes)!!.first { it.tag == 0x03 }.value.toHex()
        }
        assertEquals(1, requestIds.distinct().size)
        // ⚠ requestId = **毫秒时间戳的大端 8 字节**
        assertEquals(8, requestIds.first().length / 2)
        // JSON 里的 requestId 是同一个值的十进制字符串
        val json = HuaweiJson.parse(
            HuaweiTlvCodec.parse(deviceAuth.first().tlvBytes)!!.first { it.tag == 0x01 }.asString(),
        )!!
        assertEquals(
            HuaweiHiChain.requestIdText(
                HuaweiCaptureVectors.hex(requestIds.first()),
            ),
            json.str("requestId"),
        )
    }

    // ------------------------------------------------------------------ 辅助

    private suspend fun handshake(channel: HuaweiChannel): HuaweiHandshakeResult = HuaweiHandshake(
        channel = channel,
        localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
        localDeviceName = "hxzhang的手机",
        operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
        random = deterministicRandom(),
    ).handshake()

    /** 确定性随机源（**测试可复现**）。 */
    private fun deterministicRandom(): () -> ByteArray {
        var counter = 0
        return {
            val out = ByteArray(32)
            for (index in out.indices) {
                out[index] = ((index + counter) % 251).toByte()
            }
            counter += 1
            out
        }
    }
}
