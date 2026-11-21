package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * **握手阶段的超时预算**（审查修复：**STD-2-05** / **SPC-2-10**）。
 *
 * ## ⚠⚠ 为什么必须有这一份（此前**两个预算常量一条断言都没有**）
 *
 * - DEV §9.3 **D-97 ②** 登记的契约是「**超时上限**（普通步 **30 s** / 首配 step1 **90 s**，
 *   构造参数可注入）」；
 * - ⚠⚠ 而 [HuaweiHandshake] 里原先的首配预算是 `180_000L`（**与登记的契约不一致**）
 *   ⇒ 现已订正为 **90 s**（**以已登记的契约为准** ⇒ 不擅自改规格）；
 * - ⚠⚠ 此前**无任何断言** ⇒ ⇒ 把 90 s 改成无界 / 改小，**测试不会红**。
 *
 * ## ⭐ 这组测试要钉死的红线
 *
 * | # | 钉死的点 | 反向验证（改动必须让这些测试变红） |
 * |---|---|---|
 * | 1 | 普通步预算 = **30 s** | 改小 ⇒ 真机表侧慢一点就误判超时 |
 * | 2 | 首配 step1 预算 = **90 s**（D-97 ②） | 改回 180 s ⇒ 与登记契约不一致 |
 * | 3 | **构造参数注入的预算真的被用上** | 注入值没被用上 ⇒ 参数形同虚设 |
 */
class HuaweiHandshakeTimeoutTest {

    // ------------------------------------------------------------------ ① 常量

    @Test
    fun `普通步的超时预算是 30 秒`() {
        // ⚠ D-97 ②：「超时上限（普通步 30 s …）」
        assertEquals(30_000L, HuaweiHandshake.DEFAULT_RESPONSE_TIMEOUT_MS)
    }

    @Test
    fun `首配 step1 的超时预算是 90 秒`() {
        // ⚠⚠ D-97 ② 登记的契约就是「首配 step1 90 s」
        //   ⇒ 原值 180_000L 与契约不一致 ⇒ **已订正为 90_000L**
        //   ⇒ ⇒ 这里把它钉死（改小 / 改大都要人明确改契约并同步这里）
        assertEquals(90_000L, HuaweiHandshake.DEFAULT_FIRST_PAIR_TIMEOUT_MS)
        // ⚠ 首配预算**必须比普通步长**（要等用户在表上确认配对）
        assertTrue(
            "首配预算必须 ≥ 普通步预算",
            HuaweiHandshake.DEFAULT_FIRST_PAIR_TIMEOUT_MS >= HuaweiHandshake.DEFAULT_RESPONSE_TIMEOUT_MS,
        )
    }

    // ------------------------------------------------------------------ ② 注入的预算真的被用上

    @Test
    fun `注入的普通步超时会被真正用上`() = runTest {
        // ⚠⚠ **反向验证点**：把 `responseTimeoutMs` 忽略掉（写死 30 s）⇒ 这里必红
        val channel = SilentDeviceAuthChannel(respondLinkParams = false)
        val subject = HuaweiHandshake(
            channel = channel,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "测试手机",
            responseTimeoutMs = 777L,
            deadline = VirtualHuaweiDeadline(),
        )

        val error = expectFailure { subject.handshake() }

        assertEquals(DeviceReason.DEVICE_NOT_POWERED, error.reason)
        val message = requireNotNull(error.message)
        assertTrue("超时消息里必须写明等了多久：" + message, message.contains("等待 777 ms"))
        assertTrue("超时消息里必须写明等的是哪条命令：" + message, message.contains("0x0101"))
    }

    @Test
    fun `注入的首配超时会被真正用上`() = runTest {
        // ⚠⚠ **反向验证点**：把 `firstPairTimeoutMs` 忽略掉（写死 90 s）⇒ 这里必红
        val channel = SilentDeviceAuthChannel()
        val subject = HuaweiHandshake(
            channel = channel,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "测试手机",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            firstPairTimeoutMs = 1234L,
            deadline = VirtualHuaweiDeadline(),
        )

        val error = expectFailure { subject.handshake() }

        val message = requireNotNull(error.message)
        assertTrue("超时消息里必须写明等了多久：" + message, message.contains("等待 1234 ms"))
        assertTrue("超时消息里必须写明等的是哪条命令：" + message, message.contains("0x0128"))
    }

    // ------------------------------------------------------------------ 辅助

    /** 跑一段会抛 `DeviceConnectionException` 的代码 ⇒ 返回那个异常。 */
    private suspend fun expectFailure(block: suspend () -> Unit): DeviceConnectionException {
        try {
            block()
        } catch (e: DeviceConnectionException) {
            return e
        }
        fail("期望抛出 DeviceConnectionException")
        throw IllegalStateException("不会到这里")
    }

    /**
     * **假通道**：握手的前几步**照答**，但 **`0x0128` 一律不回**
     * （⇒ 用来观察「等不到回包」那条路径用的**超时预算**）。
     *
     * @param respondLinkParams `false` ⇒ 连 `0x0101` 也不答（⇒ 观察普通步的预算）。
     */
    private class SilentDeviceAuthChannel(
        private val respondLinkParams: Boolean = true,
    ) : HuaweiChannel {

        private val pending = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            when (frame.command) {
                0x0101 -> if (respondLinkParams) {
                    pending += realFrame(HuaweiCaptureVectors.LINK_PARAMS_RX_PAYLOAD, 0x0101)
                }

                0x0116 -> pending += queryAvailableResponse()
                0x0133 -> pending += realFrame(HuaweiCaptureVectors.NEGOTIATION_RX_PAYLOAD, 0x0133)
                0x012C -> pending += pinCodeResponse()
                // ⚠ **`0x0128` 一律不回**（⇒ 表侧拒绝 / 表息屏 / 表没醒）
                else -> Unit
            }
        }

        override suspend fun readFrame(): HuaweiFrame {
            // ⚠ 队列空了 ⇒ **永远挂起**（⇒ 只有截止时间能掐断 ⇒ 走「超时」那条路）
            return pending.removeFirstOrNull() ?: awaitCancellation()
        }

        override fun close() = Unit

        /** `0x0116` 的响应（真机 RX 逐字节）。 */
        private fun queryAvailableResponse(): HuaweiFrame = HuaweiFrame(
            command = 0x0116,
            payload = byteArrayOf(0x01, 0x16, 0x01, 0x01, 0x01),
            control = HuaweiFrameControl.SINGLE,
        )

        /** `0x012C` 的响应（pin code 用 AES/CBC 加密）。 */
        private fun pinCodeResponse(): HuaweiFrame {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(HuaweiPinCode.DIGEST_SECRET_V1, "AES"),
                IvParameterSpec(PIN_IV),
            )
            val cipherText = cipher.doFinal(PIN_CODE)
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

        /** 真机抓包的帧（**逐字节**）。 */
        private fun realFrame(payloadHex: String, command: Int) = HuaweiFrame(
            command = command,
            payload = HuaweiCaptureVectors.hex(payloadHex),
            control = HuaweiFrameControl.SINGLE,
        )

        private companion object {
            val PIN_CODE: ByteArray = "123456".toByteArray(Charsets.US_ASCII)

            val PIN_IV: ByteArray = ByteArray(16) { it.toByte() }
        }
    }
}
