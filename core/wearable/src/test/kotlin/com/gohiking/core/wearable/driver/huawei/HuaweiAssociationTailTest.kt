package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiAssociationTail] + [HuaweiSession.runAssociation] —— **关联收尾序列的契约**。
 *
 * 覆盖的是「**顺序 / 空账号语义 / 跳过项 / 加密信封形态 / 位图链路**」，
 * 不涉及真机（协议绝对值由抓包向量另行核对）。
 */
class HuaweiAssociationTailTest {

    // ------------------------------------------------------------------ 步骤构造

    @Test
    fun `步骤顺序与官方收尾表一致`() {
        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")

        // 空账号 ⇒ 0x1A01 不发；0x0130 三组同意项语义未确证 ⇒ 整条不发
        val expected = HuaweiBusinessCommand.ASSOCIATION_TAIL_COMMANDS.filter {
            it != HuaweiBusinessCommand.COMMAND_ACCOUNT &&
                it != HuaweiBusinessCommand.COMMAND_PROTOCOL_CONSENT
        }
        assertEquals(expected, steps.map { it.command })
    }

    @Test
    fun `空账号时 1A05 照发且载荷是官方没登录形态`() {
        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")
        val send = steps.first { it.command == HuaweiBusinessCommand.COMMAND_ACCOUNT_SEND }

        // 反编译 mrj.java:152-241：空账号 = 1A 05 01 | 00 | 03 01 01
        assertArrayEquals(
            byteArrayOf(0x1A, 0x05, 0x01, 0x00, 0x03, 0x01, 0x01),
            send.payload,
        )
    }

    @Test
    fun `空账号时 1A01 不在序列里`() {
        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")

        assertTrue(
            "空账号官方整条不发 0x1A01（msc.java:34-39）",
            steps.none { it.command == HuaweiBusinessCommand.COMMAND_ACCOUNT },
        )
    }

    @Test
    fun `合法账号时 1A01 按官方位置在 013D 之后`() {
        val accountId = "abcd1234"
        val steps = HuaweiAssociationTail.steps(accountId = accountId, deviceName = "测试手机")

        val account = steps.first { it.command == HuaweiBusinessCommand.COMMAND_ACCOUNT }
        assertArrayEquals(HuaweiBusinessCommand.accountPayload(accountId), account.payload)
        assertEquals(
            HuaweiBusinessCommand.COMMAND_WEAR_STATUS,
            steps[steps.indexOf(account) - 1].command,
        )
    }

    @Test
    fun `协议同意 0130 不在序列里`() {
        val steps = HuaweiAssociationTail.steps(accountId = "abcd1234", deviceName = "测试手机")

        assertTrue(
            "三组子 TLV 语义未确证 ⇒ 不编造、整条跳过",
            steps.none { it.command == HuaweiBusinessCommand.COMMAND_PROTOCOL_CONSENT },
        )
    }

    @Test
    fun `主设备 013E 官方不回包所以不等响应`() {
        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")
        val primary = steps.first { it.command == HuaweiBusinessCommand.COMMAND_PRIMARY_DEVICE }

        assertFalse(primary.awaitResponse)
    }

    @Test
    fun `位图 0131 在序列里但载荷只是占位`() {
        val steps = HuaweiAssociationTail.steps(accountId = null, deviceName = "测试手机")
        val bitmapStep = steps.first { it.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP }

        // 载荷来自 0x0137 的响应 ⇒ 构造阶段只能是空占位（执行器重建）
        assertArrayEquals(ByteArray(0), bitmapStep.payload)
    }

    // ------------------------------------------------------------------ 执行链路

    @Test
    fun `没有 0137 位图时 0131 被跳过且不发假位图`() = runTest {
        val channel = HuaweiFakeChannel(
            businessResponder = { frame ->
                // ⚠ 故意不回 0x0137（模拟表侧没给位图）
                if (frame.command == HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP) {
                    null
                } else {
                    resultFrame(frame.command)
                }
            },
        )

        val outcomes = session(channel).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 20,
        )

        val bitmapOutcome = outcomes.first {
            it.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP
        }
        assertTrue("拿不到位图必须跳过 0x0131", bitmapOutcome.skipped)
        assertTrue(
            "跳过时不得写出 0x0131（不编造位图）",
            channel.written.none { it.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP },
        )
    }

    @Test
    fun `有 0137 位图时 0131 用响应位图原样重发`() = runTest {
        val bitmap = byteArrayOf(0x05, 0x00, 0x01)
        val channel = HuaweiFakeChannel(
            businessResponder = { frame ->
                if (frame.command == HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP) {
                    bitmapResponseFrame(bitmap)
                } else {
                    resultFrame(frame.command)
                }
            },
        )

        val outcomes = session(channel).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 20,
        )

        assertFalse(
            outcomes.first { it.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP }.skipped,
        )
        val sent = channel.written.first {
            it.command == HuaweiBusinessCommand.COMMAND_SET_BITMAP
        }
        assertArrayEquals(
            "0x0131 的载荷必须是 0x0137 响应里的原始位图",
            HuaweiBusinessCommand.setBitmapPayload(bitmap),
            decryptSent(sent),
        )
    }

    @Test
    fun `业务命令走 7c 7d 7e 加密信封且每次 IV 都不同`() = runTest {
        val channel = HuaweiFakeChannel(
            businessResponder = { frame -> resultFrame(frame.command) },
        )

        session(channel).runAssociation(
            accountId = null,
            deviceName = "测试手机",
            responseTimeoutMs = 20,
        )

        val envelopes = channel.written.mapNotNull { frame ->
            HuaweiTlvCodec.parse(frame.tlvBytes)
                ?.takeIf { HuaweiEncryptedEnvelopeCodec.isEncrypted(it) }
        }
        assertTrue("至少要有两条加密业务命令", envelopes.size >= 2)

        val ivs = mutableListOf<ByteArray>()
        for (tlvs in envelopes) {
            assertEquals(
                "0x7c = 算法 1（AES-GCM）",
                1L,
                HuaweiTlvCodec.findUInt(tlvs, 0x7c),
            )
            val iv = HuaweiTlvCodec.find(tlvs, 0x7d)?.value
            assertNotNull("缺 0x7d（IV）", iv)
            assertEquals("IV 必须是 16 字节", 16, requireNotNull(iv).size)
            val cipher = HuaweiTlvCodec.find(tlvs, 0x7e)?.value
            assertNotNull("缺 0x7e（密文）", cipher)
            assertTrue("0x7e 至少含 16 字节 GCM tag", requireNotNull(cipher).size >= 16)
            ivs += iv
        }
        assertFalse(
            "两帧不得复用同一个 IV（GCM 灾难）",
            ivs[0].contentEquals(ivs[1]),
        )
    }

    // ------------------------------------------------------------------ 辅助

    private fun session(channel: HuaweiChannel) = HuaweiSession(
        device = HealthDevice(
            deviceId = "huawei-1",
            vendorId = null,
            modelName = "HUAWEI WATCH GT 3 Pro",
            identity = null,
            firmwareVersion = null,
            capabilities = emptySet(),
            connection = DeviceConnectionState.READY,
        ),
        channel = channel,
        keys = HuaweiSessionKeys(
            key = ByteArray(32),
            psk = ByteArray(32),
            token = ByteArray(32),
            clientToken = ByteArray(32),
            clientTokenCandidates = listOf(ByteArray(32)),
            sessionKey = SESSION_KEY,
            dataKey = DATA_KEY,
            messageOrder = HuaweiMessageOrder.PEER_SELF,
        ),
    )

    /** 表侧成功响应（明文帧：`7F 04 00 01 86 A0` = 100000）。 */
    private fun resultFrame(command: Int): HuaweiFrame = HuaweiFrame(
        command = command,
        payload = commandBytes(command) + HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(
                    HuaweiBusinessResponse.TAG_RESULT_CODE,
                    byteArrayOf(0x00, 0x01, 0x86.toByte(), 0xA0.toByte()),
                ),
            ),
        ),
        control = HuaweiFrameControl.SINGLE,
    )

    /** `0x0137` 的成功响应 + 位图（`tag=0x01` 的值）。 */
    private fun bitmapResponseFrame(bitmap: ByteArray): HuaweiFrame = HuaweiFrame(
        command = HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP,
        payload = commandBytes(HuaweiBusinessCommand.COMMAND_EXTENDED_BITMAP) +
            HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(
                        HuaweiBusinessResponse.TAG_RESULT_CODE,
                        byteArrayOf(0x00, 0x01, 0x86.toByte(), 0xA0.toByte()),
                    ),
                    HuaweiTlv(0x01, bitmap),
                ),
            ),
        control = HuaweiFrameControl.SINGLE,
    )

    private fun commandBytes(command: Int): ByteArray = byteArrayOf(
        ((command shr 8) and 0xFF).toByte(),
        (command and 0xFF).toByte(),
    )

    /** 解开本会话发出的一帧（用于断言明文载荷）。 */
    private fun decryptSent(frame: HuaweiFrame): ByteArray {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
        assertNotNull("发出的帧不是 TLV", tlvs)
        val envelope = HuaweiEncryptedEnvelopeCodec.of(requireNotNull(tlvs))
        assertNotNull("发出的帧不是加密信封", envelope)
        val outcome = HuaweiDataChannel.decrypt(requireNotNull(envelope), DATA_KEY, SESSION_KEY)
        assertTrue("发出去的帧必须能用 dataKey 解开：$outcome", outcome is HuaweiDecryptOutcome.Decrypted)
        return (outcome as HuaweiDecryptOutcome.Decrypted).plain
    }

    private companion object {
        val DATA_KEY: ByteArray = ByteArray(32) { it.toByte() }
        val SESSION_KEY: ByteArray = ByteArray(32) { (it + 1).toByte() }
    }
}
