package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **op=0x01（首配）step1 的黄金向量**（**本批次的核心交付物**）。
 *
 * ## 为什么有这份测试
 *
 * 2026-11-18 真机实测：op=0x01（首配）时手表**一个字节都不回**（静默丢弃）；
 * 用我们自己的 appId 时表侧只弹「打开华为运动健康扫描二维码添加设备」的**未绑定横幅**，
 * **不是**给我们的 HiChain 确认框 ⇒ 表仍在忽略我们的 op=1 请求。
 *
 * ⇒ 根因判定：**op=0x01 与 op=0x02 的 JSON 字段集合不一样**
 * （op=0x01 的 payload 里**没有** `pkgName` / `serviceType` / `keyLength`，
 * 外层**没有** `isDeviceLevel`，而是**多** 9 个分组字段）
 * ⇒ 此前两支共用一套字段 ⇒ 表侧走错分支 ⇒ 静默丢弃。
 *
 * ⇒ 本测试把 op=0x01 step1 的报文**逐字节钉死**，与「已跑通的开源实现」对齐：
 *
 * | 量 | 值 |
 * |---|---|
 * | JSON 文本 | **671** 字节（下方 `EXPECTED_JSON` 逐字节） |
 * | TLV 总长 | **687** 字节（tag + VarInt + value 三段之和） |
 * | 帧体（payload，含 2 字节命令字） | **689** 字节 |
 *
 * ⚠ **这三个数字是「尺子」**（外部实现独立复算出来的）⇒ 实现若对不上，
 *   **改实现、不改断言**。
 */
class HuaweiHiChainFirstPairGoldenTest {

    // ------------------------------------------------------------------ ① JSON 逐字节

    @Test
    fun `op1 step1 的 JSON 与已验证的开源实现逐字节一致`() {
        val frame = goldenFrame()

        assertEquals(EXPECTED_JSON, jsonText(frame))
    }

    // ------------------------------------------------------------------ ② JSON 长度

    @Test
    fun `op1 step1 的 JSON 长度是 671 字节`() {
        val json = jsonText(goldenFrame())

        assertEquals(671, json.toByteArray(Charsets.UTF_8).size)
    }

    // ------------------------------------------------------------------ ③ TLV 总长

    @Test
    fun `op1 step1 的 TLV 总长是 687 字节`() {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(goldenFrame().tlvBytes))

        // tag(1) + VarInt(长度) + value(长度)，逐个 TLV 求和
        val total = tlvs.sumOf { 1 + HuaweiTlvCodec.writeVarInt(it.value.size).size + it.value.size }
        assertEquals(687, total)
    }

    // ------------------------------------------------------------------ ④ 帧体长度

    @Test
    fun `op1 step1 的帧体是 689 字节`() {
        val frame = goldenFrame()

        assertEquals(689, frame.payload.size)
        // 帧体 = 2 字节命令字 + TLV
        assertEquals(HuaweiFrame.COMMAND_SIZE + 687, frame.payload.size)
    }

    // ------------------------------------------------------------------ ⑤ peerAuthId

    @Test
    fun `op1 step1 的 peerAuthId 是 authId 的 hex`() {
        val payload = requireNotNull(jsonObject(goldenFrame()).obj("payload"))

        assertEquals(
            "3030303130323033303430353036303730383039304130423043304430453046",
            payload.str("peerAuthId"),
        )
        assertEquals(64, requireNotNull(payload.str("peerAuthId")).length)
    }

    // ------------------------------------------------------------------ ⑥ peer/connDeviceId

    @Test
    fun `op1 step1 的 peerDeviceId 与 connDeviceId 是 authId 原文而不是 hex`() {
        val json = jsonObject(goldenFrame())

        assertEquals(AUTH_ID_SELF, json.str("peerDeviceId"))
        assertEquals(AUTH_ID_SELF, json.str("connDeviceId"))
        // ⚠ **原文**（32 个 ASCII 字符）⇒ 不是 hex（hex 的话就是 64 个字符）
        assertEquals(32, requireNotNull(json.str("peerDeviceId")).length)
    }

    // ------------------------------------------------------------------ ⑦ requestId

    @Test
    fun `op1 step1 的 requestId 是十进制字符串且 TLV3 是 8 字节大端`() {
        val frame = goldenFrame()
        val json = jsonObject(frame)

        // JSON 里是**十进制字符串**（不是 hex）
        assertEquals("1700000000000", json.str("requestId"))
        // TLV 0x03 里是**同一个值**的 8 字节大端
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertArrayEquals(
            HuaweiCaptureVectors.hex("0000018bcfe56800"),
            tlvs.first { it.tag == 0x03 }.value,
        )
    }

    // ------------------------------------------------------------------ 附：op=1 / op=2 的字段集对照

    @Test
    fun `op1 的 payload 没有 pkgName serviceType keyLength 且外层没有 isDeviceLevel`() {
        val json = jsonObject(goldenFrame())
        val payload = requireNotNull(json.obj("payload"))

        assertEquals(null, payload.str("pkgName"))
        assertEquals(null, payload.str("serviceType"))
        assertEquals(null, payload.long("keyLength"))
        assertEquals(null, json.str("isDeviceLevel"))
        // op=1 的 payload 字段与顺序
        assertEquals(
            listOf("version", "isoSalt", "peerAuthId", "operationCode", "seed", "peerUserType"),
            payload.entries.map { it.first },
        )
        // op=1 的外层字段与顺序
        assertEquals(
            listOf(
                "authForm",
                "payload",
                "groupAndModuleVersion",
                "message",
                "requestId",
                "groupId",
                "groupName",
                "groupOp",
                "groupType",
                "peerDeviceId",
                "connDeviceId",
                "appId",
                "ownerName",
            ),
            json.entries.map { it.first },
        )
    }

    @Test
    fun `op2 的字段集与顺序不受影响`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = HuaweiCaptureVectors.hex(ISO_SALT),
            seed = HuaweiCaptureVectors.hex(SEED),
            authIdSelf = AUTH_ID_SELF,
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = HuaweiHiChain.requestIdFrom(REQUEST_ID_MILLIS),
        )
        val json = jsonObject(frame)
        val payload = requireNotNull(json.obj("payload"))

        assertEquals(
            listOf(
                "isoSalt",
                "peerAuthId",
                "operationCode",
                "seed",
                "peerUserType",
                "pkgName",
                "serviceType",
                "keyLength",
                "version",
            ),
            payload.entries.map { it.first },
        )
        assertEquals(
            listOf("authForm", "payload", "message", "groupAndModuleVersion", "isDeviceLevel"),
            json.entries.map { it.first },
        )
        // ⚠ op=2 的 JSON 以 **NUL 结尾**（真机抓包实证）
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertEquals(0.toByte(), tlvs.first { it.tag == 0x01 }.value.last())
    }

    // ------------------------------------------------------------------ 辅助

    @Test
    fun `诊断输出：把 op1 step1 的整帧与 JSON 打到 stdout（抓包比对用）`() {
        val frame = goldenFrame()
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        println("=== HUAWEI_OP1_STEP1_JSON ===")
        println(jsonText(frame))
        println("=== HUAWEI_OP1_STEP1_LEN ===")
        println(
            "json=${jsonText(frame).length} " +
                "tlv=${tlvs.sumOf { 1 + HuaweiTlvCodec.writeVarInt(it.value.size).size + it.value.size }} " +
                "payload=${frame.payload.size}",
        )
        println("=== HUAWEI_OP1_STEP1_HEX ===")
        println(frame.payload.toHex())
        println("=== END ===")
        // ⚠⚠ **审查修复：SPC-2-13** —— 原先是 `assertTrue(true)`（**恒真 ⇒ 什么也不验**）
        //   ⇒ ⇒ 现在把**整帧 payload 逐字钉死**（1378 个 hex 字符 = 689 字节）
        //   ⇒ ⇒ 帧的**任何**改动（字段顺序 / 长度 / 编码 / 密钥派生）**立刻红**
        assertEquals(
            "首配 op1 step1 的整帧 payload 必须逐字不变（改了 ⇒ 表侧解析失败）",
            goldenFrameHex,
            frame.payload.toHex(),
        )
    }

    /** 按黄金向量里的输入造 op=0x01 step1 的请求帧。 */
    private fun goldenFrame(): HuaweiFrame = HuaweiHiChain.step1RequestFrame(
        randSelf = HuaweiCaptureVectors.hex(ISO_SALT),
        seed = HuaweiCaptureVectors.hex(SEED),
        authIdSelf = AUTH_ID_SELF,
        operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
        requestId = HuaweiHiChain.requestIdFrom(REQUEST_ID_MILLIS),
        identity = HuaweiIdentity.DEFAULT,
    )

    /** 取帧 TLV 0x01 里的 JSON 文本。 */
    private fun jsonText(frame: HuaweiFrame): String {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        val raw = tlvs.first { it.tag == 0x01 }.value
        // ⚠ op=0x01 的 JSON **不带** NUL 结尾；op=0x02 带 ⇒ 这里统一去掉（若有）
        val end = if (raw.isNotEmpty() && raw[raw.size - 1] == 0.toByte()) raw.size - 1 else raw.size
        return String(raw, 0, end, Charsets.UTF_8)
    }

    /** 取帧 TLV 0x01 里的 JSON 对象。 */
    private fun jsonObject(frame: HuaweiFrame): HuaweiJsonValue.Obj =
        requireNotNull(HuaweiJson.parse(jsonText(frame)))

    private companion object {

        /** 黄金向量的 `isoSalt`（randSelf，16 B）。 */
        const val ISO_SALT: String = "404142434445464748494A4B4C4D4E4F"

        /** 黄金向量的 `seed`（32 B）。 */
        const val SEED: String = "202122232425262728292A2B2C2D2E2F303132333435363738393A3B3C3D3E3F"

        /** 黄金向量的本机 authId（**32 个 ASCII 字符**）。 */
        const val AUTH_ID_SELF: String = "000102030405060708090A0B0C0D0E0F"

        /** 黄金向量的 requestId（毫秒时间戳）。 */
        const val REQUEST_ID_MILLIS: Long = 1_700_000_000_000L

        /**
         * **首配 op1 step1 的整帧 payload（逐字钉死）**（审查修复：**SPC-2-13**）。
         *
         * ⚠⚠ **为什么要钉整帧**：⚠ 帧里任何一个字节变了（字段顺序 / TLV 长度 / 密钥派生 /
         *   字符串编码）⇒ ⇒ 表侧解析失败 ⇒ ⇒ **握手静默失败** ⇒ ⇒ 而当时**只查长度**查不出来。
         */
        val goldenFrameHex: String =
            "012801851f7b2261757468466f726d223a302c227061796c6f6164223a7b2276657273696f6e223a7b226d696e566572" +
            "73696f6e223a22312e302e30222c2263757272656e7456657273696f6e223a22322e302e3136227d2c2269736f53616c" +
            "74223a223430343134323433343434353436343734383439344134423443344434453446222c22706565724175746849" +
            "64223a223330333033303331333033323330333333303334333033353330333633303337333033383330333933303431" +
            "3330343233303433333034343330343533303436222c226f7065726174696f6e436f6465223a312c2273656564223a22" +
            "323032313232323332343235323632373238323932413242324332443245324633303331333233333334333533363337" +
            "33383339334133423343334433453346222c22706565725573657254797065223a307d2c2267726f7570416e644d6f64" +
            "756c6556657273696f6e223a22322e302e31222c226d657373616765223a312c22726571756573744964223a22313730" +
            "30303030303030303030222c2267726f75704964223a2237423042433043424345343734463643323338443936363143" +
            "363334303042373937423136364541373834394233413337304643373341394132333645393839222c2267726f75704e" +
            "616d65223a226865616c74685f67726f75705f6e616d65222c2267726f75704f70223a322c2267726f75705479706522" +
            "3a3235362c22706565724465766963654964223a22303030313032303330343035303630373038303930413042304330" +
            "4430453046222c22636f6e6e4465766963654964223a2230303031303230333034303530363037303830393041304230" +
            "43304430453046222c226170704964223a22636f6d2e6875617765692e6865616c7468222c226f776e65724e616d6522" +
            "3a22227d02010103080000018bcfe56800"

        /**
         * 期望的 JSON（**逐字节**，671 字节）。
         *
         * ⚠ `isoSalt` 是 **32 个 hex 字符**（16 字节）；`peerAuthId` 是 authId 的 hex（64 个字符）。
         */
        const val EXPECTED_JSON: String =
            """{"authForm":0,"payload":{"version":{"minVersion":"1.0.0","currentVersion":"2.0.16"},"isoSalt":"4""" +
                """04142434445464748494A4B4C4D4E4F","peerAuthId":"3030303130323033303430353036303730383039304130423""" +
                """043304430453046","operationCode":1,"seed":"202122232425262728292A2B2C2D2E2F303132333435363738393""" +
                """A3B3C3D3E3F","peerUserType":0},"groupAndModuleVersion":"2.0.1","message":1,"requestId":"17000000""" +
                """00000","groupId":"7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989","groupName":""" +
                """"health_group_name","groupOp":2,"groupType":256,"peerDeviceId":"000102030405060708090A0B0C0D0E0F""" +
                """","connDeviceId":"000102030405060708090A0B0C0D0E0F","appId":"com.huawei.health","ownerName":""}"""
    }
}
