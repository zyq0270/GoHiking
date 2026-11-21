package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import timber.log.Timber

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
        // ⚠ **首配之后还要再跑一次 op=0x02**（3 帧：step1 / step2 / step4）
        //   ⇒ op=0x01 整个 operation 共 **7** 帧 0x0128
        assertEquals(7, deviceAuth.size)
        // ⚠ 四个 step **共用同一个 requestId**（TLV 0x03）
        //   ⚠ ByteArray 不覆写 equals ⇒ 必须比内容（hex），不能用 distinct()
        val requestIds = deviceAuth.map { frame ->
            requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes)).first { it.tag == 0x03 }.value.toHex()
        }
        // op=0x01 的 4 帧共用一个；op=0x02 的 3 帧共用另一个
        assertEquals(1, requestIds.take(4).distinct().size)
        assertEquals(1, requestIds.drop(4).distinct().size)
        // ⚠ **两个 operation 的 requestId 不得重复**（表侧按 requestId 归并请求）
        assertEquals(2, requestIds.distinct().size)
        // ⚠ requestId = **毫秒时间戳的大端 8 字节**
        assertEquals(8, requestIds.first().length / 2)
        // JSON 里的 requestId 是同一个值的十进制字符串
        val json = requireNotNull(
            HuaweiJson.parse(
                requireNotNull(HuaweiTlvCodec.parse(deviceAuth.first().tlvBytes))
                    .first { it.tag == 0x01 }
                    .asString(),
            ),
        )
        assertEquals(
            HuaweiHiChain.requestIdText(
                HuaweiCaptureVectors.hex(requestIds.first()),
            ),
            json.str("requestId"),
        )
    }

    @Test
    fun `首配之后会再跑一次 op=0x02 且 PSK 是 HMAC(authCode, seed)`() = runTest {
        val channel = HuaweiFakeChannel()
        val subject = HuaweiHandshake(
            channel = channel,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "hxzhang的手机",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            random = deterministicRandom(),
        )

        val result = subject.handshake()

        // ⚠ **op=0x01 不产出 dataKey** ⇒ 最终的 keys 必须是 **op=0x02** 那一份
        val authCode = requireNotNull(channel.authCode)
        assertArrayEquals(authCode, requireNotNull(result.keys.authCode))
        // ⚠ op=0x02 的 PSK = HMAC(authCode, seed) —— **不是** SHA256(pin) 那一套
        assertArrayEquals(
            HuaweiCrypto.hmacSha256(authCode, channel.seed),
            result.keys.psk,
        )
        // op=0x01 那一轮的密钥也留着（诊断用）
        assertNotNull(result.bindKeys)
        // ⚠ op=0x01 那一轮的 PSK 是 **pin** 派生的 ⇒ 与 op=0x02 的**不同**
        assertFalse(requireNotNull(result.bindKeys).psk.contentEquals(result.keys.psk))
    }

    @Test
    fun `op 为 0x02 时只发三个 0128 帧且没有 step3`() = runTest {
        val channel = HuaweiFakeChannel()
        handshake(channel)

        val deviceAuth = channel.written.filter { it.command == HuaweiHiChain.DEVICE_AUTH_COMMAND }
        assertEquals(3, deviceAuth.size)
        val messages = deviceAuth.map { frame -> frame.jsonObject().long("message") }
        assertEquals(listOf(17L, 18L, 19L), messages)
    }

    @Test
    fun `step4 没有响应也算成功`() = runTest {
        // ⚠ 官方实现：step4 **没有服务端响应** ⇒ 表侧不回包也必须握手成功
        val channel = HuaweiFakeChannel(silentStep4 = true)
        val subject = HuaweiHandshake(
            channel = channel,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "hxzhang的手机",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            random = deterministicRandom(),
        )

        val result = subject.handshake()

        // 没有响应 ⇒ appId 拿不到（空串），但握手**成功**
        assertEquals("", result.appId)
        assertNotNull(result.keys.dataKey)
    }

    // ------------------------------------------------------------------ SPC-2-04｜噪声帧

    /**
     * ⚠⭐ **握手期表侧会主动推帧**（真机实测见过 `0x0138` / `0x070F` / `0x0F03`）
     * ⇒ ⇒ `readExpecting` **必须跳过并留痕**非期望命令的帧。
     *
     * ⚠⚠ **反向验证点**：把 `readExpecting` 改回「盲取下一帧」⇒ 这里必红
     * （噪声帧会被当成 step1 / 0x0101 的响应去解析 ⇒ 报「缺少 JSON」那种看不懂的错）。
     */
    @Test
    fun `SPC-2-04 握手期跳过噪声帧 期望帧仍被正确取到且噪声被留痕`() = runTest {
        val channel = NoiseInjectingChannel(noiseCommand = 0x070F)

        val capture = HandshakeLogCapture()
        Timber.plant(capture)
        val result = try {
            handshake(channel)
        } finally {
            Timber.uproot(capture)
        }

        // ① **期望帧被正确取到**（握手成功 ⇒ 0x0101 的字段都对）
        assertEquals(1022, result.linkParams.sliceSize)
        assertEquals(4, result.linkParams.deviceSupportType)
        // ② **噪声帧确实被读走了**（⇒ 它确实出现在读帧流里）
        assertTrue(
            "噪声帧必须被读走：" + channel.readCommands.toString(),
            channel.readCommands.contains(0x070F),
        )
        // ③ ⚠⚠ **噪声帧被「留痕」**（真机排查全靠它）
        val skipLine = capture.lines.firstOrNull { it.contains("wearable.huawei.skip") }
        assertNotNull("跳过的帧必须留痕：" + capture.lines.toString(), skipLine)
        assertTrue(
            "留痕里必须写明跳过的命令字：" + skipLine,
            requireNotNull(skipLine).contains("cmd=070f"),
        )
        assertTrue(
            "留痕里必须写明在等哪条命令：" + skipLine,
            requireNotNull(skipLine).contains("expect=0101"),
        )
    }

    @Test
    fun `SPC-2-04 噪声帧不影响最终握手结果`() = runTest {
        val withNoise = handshake(NoiseInjectingChannel(noiseCommand = 0x0F03))
        val withoutNoise = handshake(HuaweiFakeChannel())

        // ⚠ 噪声帧**只影响读帧过程** ⇒ 握手结果必须完全一样
        assertEquals(withoutNoise.linkParams.sliceSize, withNoise.linkParams.sliceSize)
        assertEquals(withoutNoise.linkParams.deviceSupportType, withNoise.linkParams.deviceSupportType)
        assertEquals(withoutNoise.negotiation.deviceBtMac, withNoise.negotiation.deviceBtMac)
    }

    // ------------------------------------------------------------------ SPC-2-05｜软步骤

    /**
     * ⚠⭐ **0x0116 QueryAvailable 是「软步骤」**（D-100 ②）：等 **5 s**，**不答就继续**，
     * **不卡死**流程。
     *
     * ⚠⚠ **反向验证点**：把软步骤改成硬步骤（不答就抛）⇒ 这里必红。
     */
    @Test
    fun `SPC-2-05 表不回 0x0116 时握手继续往下走不卡死`() = runTest {
        val channel = DroppingCommandChannel(dropped = 0x0116)

        val capture = HandshakeLogCapture()
        Timber.plant(capture)
        val result = try {
            handshake(channel)
        } finally {
            Timber.uproot(capture)
        }

        // ① ⚠ **握手继续走完**（没有卡在 0x0116 上）
        assertEquals(1022, result.linkParams.sliceSize)
        assertEquals(4, result.linkParams.deviceSupportType)
        assertNotNull(result.keys.dataKey)
        // ② ⚠ **后续步骤照发**（0x0133 / 0x012C / 0x0128 都发了）
        val written = channel.writtenCommands
        assertTrue("必须继续发 0x0133：" + written.toString(), written.contains(0x0133))
        assertTrue("必须继续发 0x012C：" + written.toString(), written.contains(0x012C))
        assertTrue("必须继续发 0x0128：" + written.toString(), written.contains(0x0128))
        // ③ ⚠ **留痕**（真机一眼知道「表没答 0x0116」）
        assertTrue(
            "必须留痕「表未响应（继续）」：" + capture.lines.toString(),
            capture.lines.any { it.contains("0116") && it.contains("未响应") },
        )
    }

    // ------------------------------------------------------------------ 辅助

    /** 日志收集器（**只收 Timber 的消息**）。 */
    private class HandshakeLogCapture : Timber.Tree() {
        val lines: MutableList<String> = mutableListOf()

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }
    }

    /**
     * **会注入噪声帧的通道**（真机实测：握手期表侧会主动推 `0x0138` / `0x070F` / `0x0F03`）。
     *
     * ⚠ 噪声帧在**收到 `0x0101` 之后、真正回包之前**被塞进读帧流 ⇒
     * ⇒ 正好落在 `readExpecting` 的「等 0x0101 响应」那个窗口里。
     */
    private class NoiseInjectingChannel(
        private val noiseCommand: Int,
        private val delegate: HuaweiChannel = HuaweiFakeChannel(),
    ) : HuaweiChannel {

        /** 被读走的帧（**命令字**，按顺序）⇒ 断言「噪声帧确实出现过」。 */
        val readCommands: MutableList<Int> = mutableListOf()

        private val noise = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            if (frame.command == 0x0101) {
                noise += HuaweiFrame(
                    command = noiseCommand,
                    payload = byteArrayOf(
                        (noiseCommand shr 8).toByte(),
                        (noiseCommand and 0xFF).toByte(),
                        0x01,
                        0x00,
                    ),
                    control = HuaweiFrameControl.SINGLE,
                )
            }
            delegate.writeFrame(frame)
        }

        override suspend fun readFrame(): HuaweiFrame {
            val frame = noise.removeFirstOrNull() ?: delegate.readFrame()
            readCommands += frame.command
            return frame
        }

        override fun close() = delegate.close()
    }

    /**
     * **会把某个命令的回应丢掉**的通道（**模拟「表不答那一步」**）。
     *
     * ⚠ 用在 `0x0116` 上 ⇒ 复现「表侧对软步骤不答」的真实情形。
     */
    private class DroppingCommandChannel(
        private val dropped: Int,
        private val delegate: HuaweiChannel = HuaweiFakeChannel(),
    ) : HuaweiChannel {

        /** 写出去的命令（按顺序）⇒ 断言「后续步骤照发」。 */
        val writtenCommands: MutableList<Int> = mutableListOf()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            writtenCommands += frame.command
            delegate.writeFrame(frame)
        }

        override suspend fun readFrame(): HuaweiFrame {
            while (true) {
                val frame = delegate.readFrame()
                // ⚠ **丢掉那一帧**（⇒ 表侧对这一步不答）
                if (frame.command == dropped) continue
                return frame
            }
        }

        override fun close() = delegate.close()
    }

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
