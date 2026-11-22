package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.DeviceCredential
import com.gohiking.core.wearable.driver.DeviceCredentialSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **authCode 持久化后的重连分流**（本批次的核心契约）。
 *
 * ## 背景（真机实证，2026-11-18）
 *
 * - op=0x01 首配的 step3 响应里解出 **authCode**（32 字节）= **长期密钥**；
 * - op=0x02 的 PSK = `HMAC-SHA256(authCode, seed)`（authCode 充当「PSK 别名」）；
 * - 表侧对**第二次 op=0x01** 会回 `"The peer device already exists in the group!"`
 *   ⇒ **重连不能重跑首配** ⇒ authCode 必须持久化，重连只跑 op=0x02。
 *
 * ⇒ 本测试锁住三件事：
 * 1. **有凭据 ⇒ 只跑 op=0x02**（写出的第一个 0x0128 是 op=2 的 message=17）；
 * 2. **没凭据 ⇒ 跑 op=0x01 并把 authCode 交给编排层**（会话上的 `issuedCredential`）；
 * 3. **PSK 分流**（有凭据 = `HMAC(authCode, seed)`；没凭据 = `HMAC(SHA256(hex(pin)), seed)`）。
 */
class HuaweiAuthCodeFlowTest {

    @Test
    fun `有本机凭据时只跑 op=0x02 不重跑首配`() = runTest {
        val channel = HuaweiFakeChannel(existingAuthCode = HuaweiFakeChannel.AUTH_CODE)
        val subject = driver(channel, credential = DeviceCredential(DEVICE_ID, HuaweiFakeChannel.AUTH_CODE))

        val session = subject.connect(device())

        val deviceAuth = channel.written.filter { it.command == HuaweiHiChain.DEVICE_AUTH_COMMAND }
        // ⚠ op=0x02 只有三步（step1 / step2 / step4）⇒ **没有首配的那四帧**
        assertEquals(3, deviceAuth.size)
        val first = deviceAuth.first().jsonObject()
        // ⚠ **第一个 0x0128 必须是 op=2 的 message=17**（不是 op=1 的 message=1）
        assertEquals(17L, first.long("message"))
        assertEquals(2L, requireNotNull(first.obj("payload")).long("operationCode"))
        // ⚠ **没有新凭据**（用的就是本机存的那一个 ⇒ 没有新的可存）
        assertNull(session.issuedCredential)
    }

    @Test
    fun `没有本机凭据时跑首配并把 authCode 交给编排层`() = runTest {
        val channel = HuaweiFakeChannel()
        val subject = driver(channel, credential = null)

        val session = subject.connect(device())

        val deviceAuth = channel.written.filter { it.command == HuaweiHiChain.DEVICE_AUTH_COMMAND }
        // ⚠ 首配四帧（op=0x01）+ op=0x02 三帧 = 7
        assertEquals(7, deviceAuth.size)
        val first = deviceAuth.first().jsonObject()
        assertEquals(1L, first.long("message"))
        assertEquals(1L, requireNotNull(first.obj("payload")).long("operationCode"))
        // ⚠⚠ **新签发的 authCode 必须交给编排层持久化**
        //   （否则下次重连又去跑首配 ⇒ 表侧回「peer device already exists in the group」）
        val credential = requireNotNull(session.issuedCredential)
        assertEquals(DEVICE_ID, credential.deviceId)
        assertArrayEquals(assertNotNull(channel.authCode), credential.secret)
    }

    @Test
    fun `PSK 有凭据时是 HMAC(authCode, seed) 没有时是 HMAC(SHA256(hex(pin)), seed)`() = runTest {
        // ① 有凭据 ⇒ 只跑 op=0x02，PSK 来自 authCode
        val channelWith = HuaweiFakeChannel(existingAuthCode = HuaweiFakeChannel.AUTH_CODE)
        val withCredential = HuaweiHandshake(
            channel = channelWith,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "hxzhang的手机",
            knownAuthCode = HuaweiFakeChannel.AUTH_CODE,
            random = deterministicRandom(),
        ).handshake()
        assertArrayEquals(
            HuaweiCrypto.hmacSha256(HuaweiFakeChannel.AUTH_CODE, channelWith.seed),
            withCredential.keys.psk,
        )

        // ② 没凭据 ⇒ PSK 来自 pin（`SHA256(hex(pin))`）
        val channelWithout = HuaweiFakeChannel()
        val withoutCredential = HuaweiHandshake(
            channel = channelWithout,
            localAuthId = HuaweiFakeChannel.LOCAL_AUTH_ID,
            localDeviceName = "hxzhang的手机",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            random = deterministicRandom(),
        ).handshake()
        val pinKey = HuaweiCrypto.sha256(
            HuaweiFakeChannel.DEFAULT_PIN_CODE
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
                .toByteArray(Charsets.US_ASCII),
        )
        assertArrayEquals(
            HuaweiCrypto.hmacSha256(pinKey, channelWithout.seed),
            withoutCredential.keys.psk,
        )

        // ⚠⚠ **两者必须不等**（同一个 seed ⇒ 差异只可能来自「PSK 的来源材料」不同）
        //   —— 否则说明「有凭据也走 pin 那一套」，重连必然被表侧拒。
        assertFalse(
            "有凭据与没凭据的 PSK 不应相同",
            withCredential.keys.psk.contentEquals(withoutCredential.keys.psk),
        )
    }

    /**
     * ⚠⚠ **pin 的十六进制大小写必须试两种**（审查修复：**SPC-2-08**）。
     *
     * ⚠ **pin 是 3 个二进制字节**（真机实测 `46 85 10`）⇒ ⇒ 十六进制**约 83% 含 a-f**
     *   ⇒ ⇒ **大写与小写会得出完全不同的 SHA-256** ⇒ ⇒ **只试一种 ⇒ 握手必失败**。
     * ⚠ **此前夹具的 pin 是 ASCII `"123456"`** ⇒ 它的 hex **不含 a-f** ⇒ 大小写相同
     *   ⇒ ⇒ 「只试大写」**测不出来** ⇒ ⇒ 本条先把「两种确实不同」钉死。
     */
    @Test
    fun `pin 的十六进制大小写必须试两种`() {
        val pinHexLower = HuaweiFakeChannel.DEFAULT_PIN_CODE
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        val pinHexUpper = HuaweiFakeChannel.DEFAULT_PIN_CODE
            .joinToString("") { byte -> "%02X".format(byte.toInt() and 0xFF) }

        assertTrue(
            "夹具的 pin 十六进制必须含 a-f（否则大小写变体测不到）：" + pinHexLower,
            pinHexLower.any { it in 'a'..'f' },
        )
        assertFalse(
            "大写与小写必须不同（否则「只试大写」测不出来）",
            pinHexLower == pinHexUpper,
        )
        assertFalse(
            "大写与小写必须得出不同的 SHA-256（⇒ 只试一种 ⇒ 握手必失败）",
            HuaweiCrypto.sha256(pinHexLower.toByteArray(Charsets.US_ASCII))
                .contentEquals(HuaweiCrypto.sha256(pinHexUpper.toByteArray(Charsets.US_ASCII))),
        )
    }

    @Test
    fun `凭据长度不对时当作没有凭据照旧首配`() = runTest {
        val channel = HuaweiFakeChannel()
        // ⚠ 长度不对的凭据 ⇒ 宁可重跑首配，也不要拿它去握手
        val subject = driver(channel, credential = DeviceCredential(DEVICE_ID, ByteArray(8)))

        val session = subject.connect(device())

        val deviceAuth = channel.written.filter { it.command == HuaweiHiChain.DEVICE_AUTH_COMMAND }
        assertEquals(7, deviceAuth.size) // 照旧首配（4 + 3）
        assertEquals(1L, deviceAuth.first().jsonObject().long("message"))
        assertNotNull(session.issuedCredential)
    }

    // ------------------------------------------------------------------ 辅助

    private fun driver(
        channel: HuaweiChannel,
        credential: DeviceCredential?,
    ) = HuaweiHealthDriver(
        channelFactory = { channel },
        localIdentityProvider = {
            HuaweiLocalIdentity(authId = HuaweiFakeChannel.LOCAL_AUTH_ID, deviceName = "测试手机")
        },
        credentialSource = DeviceCredentialSource { credential },
    )

    private fun device() = HealthDevice(
        deviceId = DEVICE_ID,
        vendorId = null,
        modelName = "HUAWEI WATCH GT 3 Pro",
        identity = DeviceIdentity(
            address = "AA:BB:CC:DD:EE:01",
            serial = null,
            vendorCode = null,
            productCode = null,
        ),
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.IDLE,
    )

    /** 确定性随机源（**两次握手用同一份 ⇒ seed 相同 ⇒ PSK 只差在来源材料**）。 */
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
        const val DEVICE_ID = "huawei-device-1"
    }
}
