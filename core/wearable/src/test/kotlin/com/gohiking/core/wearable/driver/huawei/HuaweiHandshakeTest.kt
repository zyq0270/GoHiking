package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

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
 * ⇒ 本测试改为**自洽的假设备**：它按**规格公式独立重算** token / returnCodeMac
 * （测试里的实现与生产代码**分开写**）⇒ 证明的是**接线正确**
 * （哪个字节进哪个公式、message 怎么拼、两种顺序的兜底能生效），
 * 而**不是**「真机上的绝对值一致」。
 *
 * ⚠ 假设备**故意用第二种 message 顺序**（`SELF_PEER`）⇒ 生产实现必须靠「两种顺序都算一遍」
 * 才能对上 ⇒ 这条断言锁住了那个兜底逻辑。
 */
class HuaweiHandshakeTest {

    @Test
    fun `假 channel 跑完整条握手`() = runTest {
        val result = runHandshake()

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
        val channel = FakeHuaweiChannel(PIN_CODE)
        val result = runHandshake(channel)

        // 假设备算的 token（**测试里独立重算**）vs 生产实现派生的 token
        assertArrayEquals(channel.expectedToken, result.keys.token)
    }

    @Test
    fun `message 顺序对不上时靠第二种顺序兜住`() = runTest {
        val channel = FakeHuaweiChannel(PIN_CODE)
        val result = runHandshake(channel)

        // ⚠ 假设备用的是 **SELF_PEER**（第二种）⇒ 实现必须兜住它
        assertEquals(HuaweiMessageOrder.SELF_PEER, result.keys.messageOrder)
    }

    @Test
    fun `returnCodeMac 校验通过`() = runTest {
        val channel = FakeHuaweiChannel(PIN_CODE)
        val result = runHandshake(channel)

        // 握手没抛异常 ⇒ 校验已通过；这里再显式断言一次
        assertTrue(HuaweiSessionKeys.checkReturnCodeMac(result.keys.psk, channel.expectedReturnCodeMac))
    }

    @Test
    fun `派生出的 dataKey 能解密加密容器`() = runTest {
        val result = runHandshake()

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
        val result = runHandshake()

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
        val channel = FakeHuaweiChannel(PIN_CODE, tamperToken = true)

        try {
            runHandshake(channel)
            fail("token 对不上必须失败")
        } catch (e: DeviceConnectionException) {
            assertEquals(DeviceReason.DEVICE_NOT_POWERED, e.reason)
        }
    }

    @Test
    fun `握手发出的请求顺序是 0101 012C 0133 0128 0128 0128`() = runTest {
        val channel = FakeHuaweiChannel(PIN_CODE)
        runHandshake(channel)

        assertEquals(
            listOf(0x0101, 0x012C, 0x0133, 0x0128, 0x0128, 0x0128),
            channel.written.map { it.command },
        )
    }

    // ------------------------------------------------------------------ 辅助

    private suspend fun runHandshake(
        channel: FakeHuaweiChannel = FakeHuaweiChannel(PIN_CODE),
    ): HuaweiHandshakeResult = HuaweiHandshake(
        channel = channel,
        localAuthId = LOCAL_AUTH_ID,
        localDeviceName = "hxzhang的手机",
        operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
        random = deterministicRandom(),
    ).handshake()

    /**
     * **假设备**：按**规格公式独立重算** token / returnCodeMac（与生产代码分开写）。
     *
     * ⚠ **故意使用第二种 message 顺序**（`SELF_PEER`）⇒ 验证实现的「两种顺序都算一遍」兜底。
     */
    private class FakeHuaweiChannel(
        private val pinCode: ByteArray,
        private val tamperToken: Boolean = false,
    ) : HuaweiChannel {

        val written = mutableListOf<HuaweiFrame>()

        /** 假设备算出的 token（测试用它与生产实现的结果对比）。 */
        var expectedToken: ByteArray = ByteArray(0)
            private set

        /** 假设备算出的 returnCodeMac。 */
        var expectedReturnCodeMac: ByteArray = ByteArray(0)
            private set

        /** step1 请求里的 seed（step2 要用同一份）。 */
        private var seed: ByteArray = ByteArray(0)

        private val pending = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            written += frame
            pending += respondTo(frame)
        }

        override suspend fun readFrame(): HuaweiFrame = pending.removeFirst()

        override fun close() = Unit

        private fun respondTo(frame: HuaweiFrame): HuaweiFrame = when (frame.command) {
            0x0101 -> realFrame(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD, 0x0101)
            0x012C -> pinCodeResponse()
            0x0133 -> realFrame(HuaweiCaptureVectors.NEGOTIATION_RX_PAYLOAD, 0x0133)
            0x0128 -> deviceAuthResponse(frame)
            else -> error("意外的命令字：${frame.command.toString(16)}")
        }

        private fun realFrame(payloadHex: String, command: Int) = HuaweiFrame(
            command = command,
            payload = HuaweiCaptureVectors.hex(payloadHex),
            control = HuaweiFrameControl.SINGLE,
        )

        /** 0x012C 响应：pin code 用 **AES/CBC**（真机 0x0101 响应没有 TLV 0x0C ⇒ encryptMethod = 0）。 */
        private fun pinCodeResponse(): HuaweiFrame {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(HuaweiPinCode.DIGEST_SECRET_V1, "AES"),
                IvParameterSpec(PIN_IV),
            )
            val cipherText = cipher.doFinal(pinCode)
            return HuaweiFrame(
                command = 0x012C,
                payload = byteArrayOf(0x01, 0x2C) + HuaweiTlvCodec.build(
                    listOf(
                        HuaweiTlv(0x01, cipherText),
                        HuaweiTlv(0x02, PIN_IV),
                    ),
                ),
                control = HuaweiFrameControl.SINGLE,
            )
        }

        /** 0x0128 响应：按 message 号给 step1 / step2 / step4 的响应。 */
        private fun deviceAuthResponse(request: HuaweiFrame): HuaweiFrame {
            val requestJson = request.jsonObject()
            return when (requestJson.long("message")) {
                17L -> step1Response(requestJson.obj("payload")!!)
                18L -> step2Response()
                19L -> realFrame(HuaweiCaptureVectors.DEVICE_AUTH_RX_STEP4_PAYLOAD, 0x0128)
                else -> error("意外的 message：${requestJson.long("message")}")
            }
        }

        private fun step1Response(requestPayload: HuaweiJsonValue.Obj): HuaweiFrame {
            val randSelf = assertNotNull(requestPayload.str("isoSalt")).hexToBytes()!!
            seed = assertNotNull(requestPayload.str("seed")).hexToBytes()!!
            val psk = derivePsk(seed)
            val message = HuaweiMessageOrder.SELF_PEER.buildMessage(
                randPeer = RAND_PEER,
                randSelf = randSelf,
                authIdPeer = DEVICE_AUTH_ID.toByteArray(Charsets.US_ASCII),
                authIdSelf = LOCAL_AUTH_ID.toByteArray(Charsets.US_ASCII),
            )
            expectedToken = HuaweiCrypto.hmacSha256(psk, message)
            val token = if (tamperToken) {
                expectedToken.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
            } else {
                expectedToken
            }
            val json = HuaweiJsonValue.Obj(
                listOf(
                    "authForm" to HuaweiJsonValue.Num(0),
                    "payload" to HuaweiJsonValue.Obj(
                        listOf(
                            "isoSalt" to HuaweiJsonValue.Str(RAND_PEER.toHexUpper()),
                            "token" to HuaweiJsonValue.Str(token.toHexUpper()),
                            "peerAuthId" to HuaweiJsonValue.Str(DEVICE_AUTH_ID.toByteArray(Charsets.US_ASCII).toHexUpper()),
                            "peerUserType" to HuaweiJsonValue.Num(0),
                            "operationCode" to HuaweiJsonValue.Num(2),
                            "version" to HuaweiJsonValue.Obj(
                                listOf(
                                    "minVersion" to HuaweiJsonValue.Str("1.0.0"),
                                    "currentVersion" to HuaweiJsonValue.Str("2.0.16"),
                                ),
                            ),
                        ),
                    ),
                    "message" to HuaweiJsonValue.Num(32785),
                    "groupAndModuleVersion" to HuaweiJsonValue.Str("2.0.1"),
                    "isDeviceLevel" to HuaweiJsonValue.Bool(false),
                ),
            )
            return jsonResponse(json)
        }

        private fun step2Response(): HuaweiFrame {
            val psk = derivePsk(seed)
            expectedReturnCodeMac = HuaweiCrypto.hmacSha256(psk, byteArrayOf(0, 0, 0, 0))
            val json = HuaweiJsonValue.Obj(
                listOf(
                    "authForm" to HuaweiJsonValue.Num(0),
                    "payload" to HuaweiJsonValue.Obj(
                        listOf(
                            "peerAuthId" to HuaweiJsonValue.Str(DEVICE_AUTH_ID.toByteArray(Charsets.US_ASCII).toHexUpper()),
                            "returnCodeMac" to HuaweiJsonValue.Str(expectedReturnCodeMac.toHexUpper()),
                            "operationCode" to HuaweiJsonValue.Num(2),
                            "version" to HuaweiJsonValue.Obj(
                                listOf(
                                    "minVersion" to HuaweiJsonValue.Str("1.0.0"),
                                    "currentVersion" to HuaweiJsonValue.Str("2.0.16"),
                                ),
                            ),
                        ),
                    ),
                    "message" to HuaweiJsonValue.Num(32786),
                    "groupAndModuleVersion" to HuaweiJsonValue.Str("2.0.1"),
                    "isDeviceLevel" to HuaweiJsonValue.Bool(false),
                ),
            )
            return jsonResponse(json)
        }

        private fun jsonResponse(json: HuaweiJsonValue): HuaweiFrame {
            val bytes = HuaweiJson.render(json).toByteArray(Charsets.UTF_8) + byteArrayOf(0)
            return HuaweiFrame(
                command = 0x0128,
                payload = byteArrayOf(0x01, 0x28) + HuaweiTlvCodec.build(
                    listOf(
                        HuaweiTlv(0x01, bytes),
                        HuaweiTlv(0x02, byteArrayOf(0x02)),
                        HuaweiTlv(0x03, REQUEST_ID),
                    ),
                ),
                control = HuaweiFrameControl.SINGLE,
            )
        }

        /** 独立重算 psk（**规格公式**，与生产代码分开写）。 */
        private fun derivePsk(seedBytes: ByteArray): ByteArray {
            val pinHex = pinCode.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
            val key = HuaweiCrypto.sha256(pinHex.toByteArray(Charsets.US_ASCII))
            return HuaweiCrypto.hmacSha256(key, seedBytes)
        }
    }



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

    private companion object {
        const val LOCAL_AUTH_ID = "365ef28a15e17329"

        const val DEVICE_AUTH_ID = "172767E303601339D98F48979C1977DFCE600434A5A5E3F6D2A37CC3A67EA877"

        /** 假 pin code（ASCII）。 */
        val PIN_CODE = "123456".toByteArray(Charsets.US_ASCII)

        /** pin code 加密用的 IV。 */
        val PIN_IV = ByteArray(16) { it.toByte() }

        /** 表侧随机盐（真机 step1 响应的 isoSalt）。 */
        val RAND_PEER = HuaweiCaptureVectors.hex("FDB6B8407453281C2D55FDF1A79C4B33")

        /** requestId（真机 0x0128 的 TLV 0x03）。 */
        val REQUEST_ID = HuaweiCaptureVectors.hex("000001a1ecf59ac8")
    }

}


/** 断言非空并**返回它**（JUnit 的 `assertNotNull` 返回 void；顶层 ⇒ 嵌套类也能用）。 */
private fun <T> assertNotNull(value: T?): T {
    org.junit.Assert.assertNotNull(value)
    return value!!
}

/** 从帧的 TLV 0x01 里取 JSON 对象（顶层 ⇒ 嵌套的假 channel 也能用）。 */
private fun HuaweiFrame.jsonObject(): HuaweiJsonValue.Obj {
    val tlvs = HuaweiTlvCodec.parse(tlvBytes)!!
    return assertNotNull(HuaweiJson.parse(tlvs.first { it.tag == 0x01 }.asString()))
}
