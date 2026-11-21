package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiHiChain] —— **0x0133 / 0x0128** 的已知答案向量（KAT）。
 *
 * ⚠ 纪律依据：DEV-DESIGN **D-84「协议事实必须用真实帧复核」** ⇒ 字节全部来自
 * [HuaweiCaptureVectors]（由 `frames_5a.json` 生成，**不是手抄**）。
 *
 * ⚠ **抓包走的是 op = 0x02（绑定 / 复连）** ⇒ 没有 step3。
 */
class HuaweiHiChainTest {

    // ------------------------------------------------------------------ 0x0133

    @Test
    fun `0x0133 请求字节逐字节等于真机 TX`() {
        val frame = HuaweiHiChain.negotiationRequestFrame(
            authId = "365ef28a15e17329",
            deviceName = "hxzhang的手机",
        )

        assertEquals(0x0133, frame.command)
        assertArrayEquals(
            HuaweiCaptureVectors.hex(HuaweiCaptureVectors.NEGOTIATION_TX_PAYLOAD),
            frame.payload,
        )
    }

    @Test
    fun `0x0133 请求的 TLV 逐个对上`() {
        val tlvs = requireNotNull(
            HuaweiTlvCodec.parse(
                HuaweiHiChain.negotiationRequestFrame("365ef28a15e17329", "hxzhang的手机").tlvBytes,
            ),
        )

        assertEquals(7, tlvs.size)
        // ⚠ 真机 TX 的顺序是 01 / 02 / **05** / 03 / 04 / 06 / 07（**tag 05 排在 03 前面**）
        assertEquals(listOf(0x01, 0x02, 0x05, 0x03, 0x04, 0x06, 0x07), tlvs.map { it.tag })
        assertEquals(4L, tlvs[0].asUInt())
        assertEquals(1L, tlvs[1].asUInt())
        assertEquals("365ef28a15e17329", tlvs[2].asString())
        assertEquals(1L, tlvs[3].asUInt())
        assertEquals(0L, tlvs[4].asUInt())
        assertEquals("phoneIdentify", tlvs[5].asString())
        assertEquals("hxzhang的手机", tlvs[6].asString())
    }

    @Test
    fun `0x0133 响应解析出设备 authId 与蓝牙 MAC`() {
        val result = HuaweiHiChain.parseNegotiationResponse(
            frame(HuaweiCaptureVectors.NEGOTIATION_RX_PAYLOAD),
        )

        assertEquals(
            "172767E303601339D98F48979C1977DFCE600434A5A5E3F6D2A37CC3A67EA877",
            result.deviceAuthId,
        )
        assertEquals("24:81:C7:5E:80:2D", result.deviceBtMac)
        assertEquals(4, result.authMode)
        assertEquals(2, result.subMode)
        assertEquals(1, result.supportType)
        assertEquals(0, result.bondState)
    }

    // ------------------------------------------------------------------ 0x0128

    @Test
    fun `step1 请求的 JSON 逐字节等于真机 TX`() {
        val real = frame(HuaweiCaptureVectors.DEVICE_AUTH_TX_STEP1_PAYLOAD)
        val realJson = real.jsonText()

        // 从真机请求里取出随机量 ⇒ 用同样的量重建 ⇒ JSON 必须**逐字节相同**
        // ⚠ 用**官方身份**（`HuaweiIdentity.DEFAULT`）重建：这一条断言的是**协议**（字段名/顺序/长度），
        //   而「我们是谁」（appId/groupId/serviceType）是**客户端配置**（默认 = 官方，可注入）。
        val built = HuaweiHiChain.step1RequestFrame(
            randSelf = realJson.hexField("isoSalt"),
            seed = realJson.hexField("seed"),
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = real.requestId(),
            identity = HuaweiIdentity.DEFAULT,
        )

        assertEquals(realJson, built.jsonText())
        assertArrayEquals(real.payload, built.payload)
    }

    @Test
    fun `step1 请求的 JSON 字段名与值逐个对上`() {
        val real = frame(HuaweiCaptureVectors.DEVICE_AUTH_TX_STEP1_PAYLOAD)
        val json = real.jsonObject()

        assertEquals(0L, json.long("authForm"))
        assertEquals(17L, json.long("message"))
        assertEquals("2.0.1", json.str("groupAndModuleVersion"))
        assertEquals(false, (json["isDeviceLevel"] as HuaweiJsonValue.Bool).value)

        val payload = requireNotNull(json.obj("payload"))
        assertEquals(2L, payload.long("operationCode"))
        assertEquals(0L, payload.long("peerUserType"))
        assertEquals(32L, payload.long("keyLength"))
        assertEquals("com.huawei.devicegroupmanage", payload.str("pkgName"))
        assertEquals(
            "7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989",
            payload.str("serviceType"),
        )
        assertEquals("33363565663238613135653137333239", payload.str("peerAuthId"))
        assertEquals("1.0.0", payload.obj("version")?.str("minVersion"))
        assertEquals("2.0.16", payload.obj("version")?.str("currentVersion"))
    }

    @Test
    fun `step2 请求的 JSON 逐字节等于真机 TX`() {
        val real = frame(HuaweiCaptureVectors.DEVICE_AUTH_TX_STEP2_PAYLOAD)
        val realJson = real.jsonObject()
        val realPayload = requireNotNull(realJson.obj("payload"))
        val token = requireNotNull(requireNotNull(realPayload.str("token")).hexToBytes())

        val built = HuaweiHiChain.step2RequestFrame(
            authIdSelf = "365ef28a15e17329",
            token = token,
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = real.requestId(),
        )

        assertEquals(real.jsonText(), built.jsonText())
        assertArrayEquals(real.payload, built.payload)
    }

    @Test
    fun `step4 请求的 JSON 逐字节等于真机 TX`() {
        val real = frame(HuaweiCaptureVectors.DEVICE_AUTH_TX_STEP4_PAYLOAD)
        val realJson = real.jsonObject()
        val realPayload = requireNotNull(realJson.obj("payload"))
        val nonce = requireNotNull(requireNotNull(realPayload.str("nonce")).hexToBytes())
        val encResult = requireNotNull(requireNotNull(realPayload.str("encResult")).hexToBytes())

        val built = HuaweiHiChain.step4RequestFrame(
            nonce = nonce,
            encResult = encResult,
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = real.requestId(),
        )

        assertEquals(real.jsonText(), built.jsonText())
        assertArrayEquals(real.payload, built.payload)
    }

    @Test
    fun `JSON 里的 NUL 结尾被正确处理`() {
        val real = frame(HuaweiCaptureVectors.DEVICE_AUTH_TX_STEP1_PAYLOAD)
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(real.tlvBytes))
        val jsonTlv = tlvs.first { it.tag == 0x01 }

        // ⚠ 字符串值**带 NUL 结尾**（真机：491 字符 + 1 个 0x00 = 492）
        assertEquals(0, jsonTlv.value.last().toInt())
        assertEquals(492, jsonTlv.value.size)
        // 取字符串时 NUL 被去掉
        assertTrue(jsonTlv.asString().startsWith("{"))
        assertTrue(jsonTlv.asString().endsWith("}"))
    }

    @Test
    fun `message 号规则两套都对`() {
        // op = 0x01（首配）
        assertEquals(1, HuaweiHiChain.messageNumber(1, HuaweiHiChain.OPERATION_FIRST_PAIR))
        assertEquals(2, HuaweiHiChain.messageNumber(2, HuaweiHiChain.OPERATION_FIRST_PAIR))
        assertEquals(3, HuaweiHiChain.messageNumber(3, HuaweiHiChain.OPERATION_FIRST_PAIR))
        assertEquals(4, HuaweiHiChain.messageNumber(4, HuaweiHiChain.OPERATION_FIRST_PAIR))
        // op = 0x02（绑定 / 复连）⇒ + 0x10
        assertEquals(17, HuaweiHiChain.messageNumber(1, HuaweiHiChain.OPERATION_BIND_OR_RECONNECT))
        assertEquals(18, HuaweiHiChain.messageNumber(2, HuaweiHiChain.OPERATION_BIND_OR_RECONNECT))
        assertEquals(19, HuaweiHiChain.messageNumber(4, HuaweiHiChain.OPERATION_BIND_OR_RECONNECT))
        // 响应号 = 请求号 + 0x8000（真机：32785 = 0x8011、32786 = 0x8012）
        assertEquals(32785, HuaweiHiChain.responseMessageNumber(1, HuaweiHiChain.OPERATION_BIND_OR_RECONNECT))
        assertEquals(32786, HuaweiHiChain.responseMessageNumber(2, HuaweiHiChain.OPERATION_BIND_OR_RECONNECT))
    }

    @Test
    fun `真机 step1 响应的 message 号是 32785`() {
        val response = HuaweiHiChain.parseStep1Response(
            frame(HuaweiCaptureVectors.DEVICE_AUTH_RX_STEP1_PAYLOAD),
        )

        assertEquals(32785, response.message)
        assertEquals(16, response.randPeer.size)
        assertEquals(32, response.token.size)
        // peerAuthId 是**表侧 64 字符 authId 的 hex** ⇒ 解码后 = 64 字节的 ASCII
        assertEquals(64, response.peerAuthId.size)
    }

    @Test
    fun `真机 step2 响应能取出 returnCodeMac`() {
        val response = HuaweiHiChain.parseStep2Response(
            frame(HuaweiCaptureVectors.DEVICE_AUTH_RX_STEP2_PAYLOAD),
        )

        assertEquals(32786, response.message)
        assertEquals(32, response.returnCodeMac.size)
        assertEquals(
            "25A9DF4B5EC8C9F3F690506269E06FCCDC4BB403E6D3FA4917B8A66C960FB04F",
            response.returnCodeMac.toHexUpper(),
        )
    }

    @Test
    fun `真机 step4 响应回显 appId`() {
        val appId = HuaweiHiChain.parseStep4Response(
            frame(HuaweiCaptureVectors.DEVICE_AUTH_RX_STEP4_PAYLOAD),
        )

        assertEquals("com.huawei.health", appId)
    }

    @Test
    fun `op 为 0x01 时外层额外字段齐全`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16),
            seed = ByteArray(32),
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8),
        )
        val json = frame.jsonObject()

        assertEquals("365ef28a15e17329", json.str("peerDeviceId"))
        assertEquals("365ef28a15e17329", json.str("connDeviceId"))
        assertEquals("health_group_name", json.str("groupName"))
        assertEquals(HuaweiIdentity.DEFAULT.appId, json.str("appId"))
        assertEquals("", json.str("ownerName"))
        assertEquals(2L, json.long("groupOp"))
        assertEquals(256L, json.long("groupType"))
        assertEquals(
            HuaweiIdentity.DEFAULT.serviceType,
            json.str("groupId"),
        )
        assertNotNull(json.str("requestId"))
    }

    @Test
    fun `op 为 0x02 时没有首配额外字段`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16),
            seed = ByteArray(32),
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = ByteArray(8),
        )
        val json = frame.jsonObject()

        assertEquals(null, json.str("groupId"))
        assertEquals(null, json.str("appId"))
    }

    // ------------------------------------------------------------------ 辅助

    private fun frame(payloadHex: String) = HuaweiFrame(
        command = 0x0128,
        payload = HuaweiCaptureVectors.hex(payloadHex),
        control = HuaweiFrameControl.SINGLE,
    )

    /** 从帧里取 JSON 文本（TLV 0x01，去掉结尾 NUL）。 */
    private fun HuaweiFrame.jsonText(): String {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvBytes))
        return tlvs.first { it.tag == 0x01 }.asString()
    }

    /** 从帧里取 JSON 对象。 */
    private fun HuaweiFrame.jsonObject(): HuaweiJsonValue.Obj {
        val text = jsonText()
        return assertNotNull(HuaweiJson.parse(text))
    }

    /** 从帧里取 requestId（TLV 0x03）。 */
    private fun HuaweiFrame.requestId(): ByteArray {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvBytes))
        return tlvs.first { it.tag == 0x03 }.value
    }

    /** 从 JSON 文本里取一个 hex 字段并解码。 */
    private fun String.hexField(name: String): ByteArray {
        val json = requireNotNull(HuaweiJson.parse(this))
        val payload = requireNotNull(json.obj("payload"))
        return requireNotNull(assertNotNull(payload.str(name)).hexToBytes())
    }

}


