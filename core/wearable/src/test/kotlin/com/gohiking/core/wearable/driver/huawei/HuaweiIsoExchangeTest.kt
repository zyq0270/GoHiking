package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.GeneralSecurityException

/**
 * **HiChain ISO 交换层**（step3 / step4 + op=0x02 的派生链）的单元测试。
 *
 * ## 权威算法
 *
 * OpenHarmony `security_device_auth`（Apache-2.0）：
 * `services/legacy/authenticators/src/account_unrelated/iso_task/lite_exchange_task/iso_client_bind_exchange_task.c`
 * 与 `.../iso_task_common/iso_task_common.c`。
 *
 * ```
 * EXCHANGE_AAD = "hichain_iso_exchange"   RESULT_AAD = "hichain_iso_result"
 * CHALLENGE_SIZE = 16   NONCE_SIZE = 12   TAG_LEN = 16
 * ```
 *
 * ## 本文件钉住的东西
 *
 * 1. **GCM 封装**：长度、往返、**aad 不匹配 ⇒ 解密失败**（这就是「encData 留空 ⇒ 表解不开」的护栏）；
 * 2. **step3 / step4 的 JSON 字段与顺序**（nonce 在前、hex **大写**）；
 * 3. **op=0x02 的 PSK** = `HMAC(authCode, seed)`（**不是** `SHA256(pin)` 那一套）；
 * 4. **op=0x02 的 dataKey** 的 IKM 是 **sessionKey**（不是 psk）。
 */
class HuaweiIsoExchangeTest {

    // ------------------------------------------------------------------ ① GCM 封装

    @Test
    fun `step3 的 encData 是 32 字节`() {
        val exchange = step3Exchange()

        // ct(16) ‖ tag(16)
        assertEquals(32, exchange.encData.size)
        assertEquals(HuaweiHiChain.ENC_DATA_BYTES, exchange.encData.size)
        // challenge 是 16 字节、nonce 是 12 字节
        assertEquals(16, exchange.challenge.size)
        assertEquals(12, exchange.nonce.size)
    }

    @Test
    fun `step4 的 encResult 是 20 字节`() {
        val exchange = step4Exchange()

        // ct(4) ‖ tag(16)
        assertEquals(20, exchange.encResult.size)
        assertEquals(HuaweiHiChain.ENC_RESULT_BYTES, exchange.encResult.size)
        assertEquals(12, exchange.nonce.size)
    }

    @Test
    fun `encData 能用同一个 key 与 aad 解回 challenge`() {
        val exchange = step3Exchange()

        val plain = HuaweiCrypto.aesGcmDecrypt(
            key = SESSION_KEY,
            iv = exchange.nonce,
            ciphertextWithTag = exchange.encData,
            aad = HuaweiHiChain.EXCHANGE_AAD.toByteArray(Charsets.US_ASCII),
        )

        assertArrayEquals(exchange.challenge, plain)
    }

    @Test
    fun `encResult 能用同一个 key 与 aad 解回 00000000`() {
        val exchange = step4Exchange()

        val plain = HuaweiCrypto.aesGcmDecrypt(
            key = SESSION_KEY,
            iv = exchange.nonce,
            ciphertextWithTag = exchange.encResult,
            aad = HuaweiHiChain.RESULT_AAD.toByteArray(Charsets.US_ASCII),
        )

        assertArrayEquals(byteArrayOf(0, 0, 0, 0), plain)
    }

    @Test
    fun `aad 不匹配时解密失败`() {
        val exchange = step3Exchange()

        try {
            HuaweiCrypto.aesGcmDecrypt(
                key = SESSION_KEY,
                iv = exchange.nonce,
                ciphertextWithTag = exchange.encData,
                aad = "hichain_iso_result".toByteArray(Charsets.US_ASCII),
            )
            fail("aad 不匹配竟然解密成功（说明 GCM 的 aad 没生效）")
        } catch (e: GeneralSecurityException) {
            assertTrue(true)
        }
    }

    @Test
    fun `step3 响应的 aad 是二进制的 challenge 而不是它的 hex 字符串`() {
        val exchange = step3Exchange()
        // 表侧模拟：把 authCode 用 challenge 当 aad 加密回去
        val encAuthToken = HuaweiCrypto.aesGcmEncrypt(
            key = SESSION_KEY,
            iv = SERVER_NONCE,
            plaintext = AUTH_CODE,
            aad = exchange.challenge,
        )
        val frame = step3ResponseFrame(encAuthToken, SERVER_NONCE)

        val authCode = HuaweiHiChain.parseStep3Response(frame, SESSION_KEY, exchange.challenge)

        assertArrayEquals(AUTH_CODE, authCode)
        assertEquals(HuaweiHiChain.AUTH_CODE_BYTES, authCode.size)
    }

    @Test
    fun `用 challenge 的 hex 字符串当 aad 会解密失败`() {
        val exchange = step3Exchange()
        val encAuthToken = HuaweiCrypto.aesGcmEncrypt(
            key = SESSION_KEY,
            iv = SERVER_NONCE,
            plaintext = AUTH_CODE,
            aad = exchange.challenge,
        )
        val frame = step3ResponseFrame(encAuthToken, SERVER_NONCE)

        try {
            HuaweiCrypto.aesGcmDecrypt(
                key = SESSION_KEY,
                iv = SERVER_NONCE,
                ciphertextWithTag = encAuthToken,
                aad = exchange.challenge.toHexUpper().toByteArray(Charsets.US_ASCII),
            )
            fail("拿 hex 字符串当 aad 竟然解密成功")
        } catch (e: GeneralSecurityException) {
            assertTrue(true)
        }
    }

    // ------------------------------------------------------------------ ② JSON 字段与顺序

    @Test
    fun `step3 的 payload 字段顺序是 nonce encData`() {
        val exchange = step3Exchange()
        val payload = requireNotNull(exchange.frame.jsonObject().obj("payload"))

        // ⚠ OpenHarmony 的 ISO 交换层只有这两个字段；
        //   华为的 device-auth 包装层另外带 operationCode / version（**真机抓包实证**）
        assertEquals(listOf("nonce", "encData"), payload.entries.take(2).map { it.first })
        assertEquals(
            listOf("nonce", "encData", "operationCode", "version"),
            payload.entries.map { it.first },
        )
        // nonce 是 12 字节、encData 是 32 字节
        val nonceBytes = requireNotNull(requireNotNull(payload.str("nonce")).hexToBytes())
        val encDataBytes = requireNotNull(requireNotNull(payload.str("encData")).hexToBytes())
        assertEquals(HuaweiHiChain.NONCE_BYTES, nonceBytes.size)
        assertEquals(HuaweiHiChain.ENC_DATA_BYTES, encDataBytes.size)
    }

    @Test
    fun `step4 的 payload 字段顺序是 nonce encResult operationCode`() {
        val exchange = step4Exchange()
        val payload = requireNotNull(exchange.frame.jsonObject().obj("payload"))

        assertEquals(
            listOf("nonce", "encResult", "operationCode"),
            payload.entries.take(3).map { it.first },
        )
        assertEquals(
            listOf("nonce", "encResult", "operationCode", "version"),
            payload.entries.map { it.first },
        )
        val nonceBytes = requireNotNull(requireNotNull(payload.str("nonce")).hexToBytes())
        val encResultBytes = requireNotNull(requireNotNull(payload.str("encResult")).hexToBytes())
        assertEquals(HuaweiHiChain.NONCE_BYTES, nonceBytes.size)
        assertEquals(HuaweiHiChain.ENC_RESULT_BYTES, encResultBytes.size)
    }

    @Test
    fun `JSON 里的二进制是大写 hex`() {
        val step3 = requireNotNull(step3Exchange().frame.jsonObject().obj("payload"))
        val step4 = requireNotNull(step4Exchange().frame.jsonObject().obj("payload"))

        assertEquals(step3.str("nonce"), requireNotNull(step3.str("nonce")).uppercase())
        assertEquals(step3.str("encData"), requireNotNull(step3.str("encData")).uppercase())
        assertEquals(step4.str("nonce"), requireNotNull(step4.str("nonce")).uppercase())
        assertEquals(step4.str("encResult"), requireNotNull(step4.str("encResult")).uppercase())
        // 长度 = 2 × 字节数
        assertEquals(2 * HuaweiHiChain.NONCE_BYTES, requireNotNull(step3.str("nonce")).length)
        assertEquals(2 * HuaweiHiChain.ENC_DATA_BYTES, requireNotNull(step3.str("encData")).length)
        assertEquals(2 * HuaweiHiChain.ENC_RESULT_BYTES, requireNotNull(step4.str("encResult")).length)
    }

    @Test
    fun `nonce 与 challenge 每次都不相同`() {
        // ⚠ **同一个随机源**连出两次 ⇒ 两次的 nonce / challenge 必须不同
        val random = deterministicRandom()
        val first = step3Exchange(random)
        val second = step3Exchange(random)

        assertFalse(first.nonce.contentEquals(second.nonce))
        assertFalse(first.challenge.contentEquals(second.challenge))
        assertFalse(first.encData.contentEquals(second.encData))
    }

    // ------------------------------------------------------------------ ③ op=0x02 的 PSK

    @Test
    fun `op02 的 PSK 是 HMAC(authCode, seed)`() {
        val keys = deriveOp02()

        assertArrayEquals(
            HuaweiCrypto.hmacSha256(AUTH_CODE, SEED),
            keys.psk,
        )
        // ⚠ **不是** SHA256(pin) 那一套
        val pinKey = HuaweiCrypto.sha256("313233343536".toByteArray(Charsets.US_ASCII))
        val pinPsk = HuaweiCrypto.hmacSha256(pinKey, SEED)
        assertFalse(pinPsk.contentEquals(keys.psk))
        assertNotEquals(pinPsk.toHex(), keys.psk.toHex())
    }

    @Test
    fun `op02 的 sessionKey 是 HKDF(psk, salt, hichain_iso_session_key)`() {
        val keys = deriveOp02()

        assertArrayEquals(
            HuaweiCrypto.hkdfSha256(
                ikm = keys.psk,
                salt = RAND_SELF + RAND_PEER,
                info = "hichain_iso_session_key".toByteArray(Charsets.US_ASCII),
                length = 32,
            ),
            keys.sessionKey,
        )
    }

    // ------------------------------------------------------------------ ④ op=0x02 的 dataKey

    @Test
    fun `op02 的 dataKey 的 IKM 是 sessionKey 而不是 psk`() {
        val keys = deriveOp02()

        // 正确：IKM = sessionKey
        assertArrayEquals(
            HuaweiCrypto.hkdfSha256(
                ikm = keys.sessionKey,
                salt = RAND_SELF + RAND_PEER,
                info = "hichain_return_key".toByteArray(Charsets.US_ASCII),
                length = 32,
            ),
            keys.dataKey,
        )
        // ⚠ **错误做法**：IKM = psk ⇒ 结果必须不同（否则测不出这个错）
        val wrong = HuaweiCrypto.hkdfSha256(
            ikm = keys.psk,
            salt = RAND_SELF + RAND_PEER,
            info = "hichain_return_key".toByteArray(Charsets.US_ASCII),
            length = 32,
        )
        assertFalse(wrong.contentEquals(keys.dataKey))
    }

    @Test
    fun `op02 的 salt 顺序是 randSelf 在前`() {
        val keys = deriveOp02()

        val wrong = HuaweiCrypto.hkdfSha256(
            ikm = keys.psk,
            salt = RAND_PEER + RAND_SELF,
            info = "hichain_iso_session_key".toByteArray(Charsets.US_ASCII),
            length = 32,
        )
        assertFalse(wrong.contentEquals(keys.sessionKey))
    }

    // ------------------------------------------------------------------ 辅助

    private fun step3Exchange(
        random: () -> ByteArray = deterministicRandom(),
    ): HuaweiStep3Exchange = HuaweiHiChain.step3Exchange(
        sessionKey = SESSION_KEY,
        authIdSelf = AUTH_ID_SELF,
        operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
        requestId = HuaweiHiChain.requestIdFrom(1_700_000_000_000L),
        random = random,
    )

    private fun step4Exchange(): HuaweiStep4Exchange = HuaweiHiChain.step4Exchange(
        sessionKey = SESSION_KEY,
        authIdSelf = AUTH_ID_SELF,
        operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
        requestId = HuaweiHiChain.requestIdFrom(1_700_000_000_000L),
        random = deterministicRandom(),
    )

    private fun deriveOp02(): HuaweiSessionKeys = HuaweiSessionKeys.deriveFromKey(
        key = AUTH_CODE,
        seed = SEED,
        randSelf = RAND_SELF,
        randPeer = RAND_PEER,
        authIdSelf = AUTH_ID_SELF.toByteArray(Charsets.US_ASCII),
        authIdPeer = PEER_AUTH_ID.toByteArray(Charsets.US_ASCII),
        expectedToken = null,
        authCode = AUTH_CODE,
    )

    /** 造一个 step3 响应帧（payload = `{encAuthToken, nonce}`）。 */
    private fun step3ResponseFrame(encAuthToken: ByteArray, nonce: ByteArray): HuaweiFrame {
        val json = HuaweiJsonValue.Obj(
            listOf(
                "authForm" to HuaweiJsonValue.Num(0),
                "payload" to HuaweiJsonValue.Obj(
                    listOf(
                        "encAuthToken" to HuaweiJsonValue.Str(encAuthToken.toHexUpper()),
                        "nonce" to HuaweiJsonValue.Str(nonce.toHexUpper()),
                    ),
                ),
                "message" to HuaweiJsonValue.Num(0x8003L),
                "groupAndModuleVersion" to HuaweiJsonValue.Str("2.0.1"),
            ),
        )
        val bytes = HuaweiJson.render(json).toByteArray(Charsets.UTF_8) + byteArrayOf(0)
        return HuaweiFrame(
            command = HuaweiHiChain.DEVICE_AUTH_COMMAND,
            payload = byteArrayOf(0x01, 0x28) + HuaweiTlvCodec.build(
                listOf(
                    HuaweiTlv(0x01, bytes),
                    HuaweiTlv(0x02, byteArrayOf(1)),
                    HuaweiTlv(0x03, ByteArray(8)),
                ),
            ),
            control = HuaweiFrameControl.SINGLE,
        )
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
        const val AUTH_ID_SELF = "365ef28a15e17329"
        const val PEER_AUTH_ID = "172767E303601339D98F48979C1977DF"

        val SESSION_KEY: ByteArray = ByteArray(32) { it.toByte() }
        val AUTH_CODE: ByteArray = ByteArray(32) { (it + 1).toByte() }
        val SERVER_NONCE: ByteArray = ByteArray(12) { (it + 0x40).toByte() }
        val RAND_SELF: ByteArray = ByteArray(16) { it.toByte() }
        val RAND_PEER: ByteArray = ByteArray(16) { (it + 0x80).toByte() }
        val SEED: ByteArray = ByteArray(32) { (it * 3).toByte() }
    }
}
