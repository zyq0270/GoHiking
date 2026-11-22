package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **deviceAuth(0x0128) 帧的结构不变式**（2026-11-18 新增）。
 *
 * ## 背景
 *
 * 2026-11-18 反编译分析（华为运动健康 `libhichain_sdk_jni.so` + Java 层）证实：
 *
 * - 0x0128 帧的 **TLV2 不是 operationCode，而是「模块类型」**：
 *   `1` = group-manage（**首配 op=1 走这条**）、`2` = device-auth（绑定/复连 op=2）、
 *   `0` = HiChain2 遗留；
 * - 官方 App 的 op=2 step1 抓包帧结构是
 *   `0128 | 01 836c <492B JSON+NUL> | 02 01 02 | 03 08 <8B requestId>`；
 * - 官方 native 的 `groupId` 公式 = `SHA256("health_group_name" + "|" + "com.huawei.health")`
 *   大写 hex（已复算命中抓包逐字节一致）。
 *
 * ⇒ **本测试把这些当不变式钉死**：帧的 TLV 标签/顺序、JSON 顶层键与顺序、
 * JSON 以 NUL 结尾、`payload.operationCode` 与 TLV2 的对应关系、`message` 号规则。
 */
class HuaweiDeviceAuthFrameTest {

    @Test
    fun `op1 帧的 TLV2 必须是 1（group-manage 模块）`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertTrue(
            "op=1 必须用 group-manage 模块（TLV2=1）",
            tlvs.first { it.tag == 0x02 }.value.contentEquals(byteArrayOf(0x01)),
        )
    }

    @Test
    fun `op2 帧的 TLV2 必须是 2（device-auth 模块）`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = ByteArray(8) { 0x33 },
        )
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertTrue(
            "op=2 必须用 device-auth 模块（TLV2=2）",
            tlvs.first { it.tag == 0x02 }.value.contentEquals(byteArrayOf(0x02)),
        )
    }

    @Test
    fun `帧的 TLV 顺序是 01、02、03`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        assertEquals(listOf(0x01, 0x02, 0x03), tlvs.map { it.tag })
        // ⚠ op=1（group-manage 模块）的 JSON **不带** NUL 结尾
        //   （与已跑通的开源实现逐字节一致 ⇒ 帧体 689 字节）
        val json = tlvs.first { it.tag == 0x01 }.value
        assertEquals('{'.code.toByte(), json.first())
        assertEquals('}'.code.toByte(), json.last())
        // TLV3 = requestId（8 字节）
        assertEquals(8, tlvs.first { it.tag == 0x03 }.value.size)
    }

    @Test
    fun `op2 的 JSON 以 NUL 结尾而 op1 不带`() {
        val op1 = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val op2 = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = ByteArray(8) { 0x33 },
        )

        val op1Json = requireNotNull(HuaweiTlvCodec.parse(op1.tlvBytes)).first { it.tag == 0x01 }.value
        val op2Json = requireNotNull(HuaweiTlvCodec.parse(op2.tlvBytes)).first { it.tag == 0x01 }.value
        // ⚠ op=2（device-auth 模块）**带** NUL（真机抓包实证）
        assertEquals(0.toByte(), op2Json.last())
        // ⚠ op=1（group-manage 模块）**不带**
        assertNotEquals(0.toByte(), op1Json.last())
    }

    @Test
    fun `op1 的 JSON 顶层键顺序与已验证的开源实现一致且带首配附加字段`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val json = requireNotNull(HuaweiJson.parse(jsonOf(frame)))
        // ⚠ op=1 的外层顺序：authForm → payload → groupAndModuleVersion → message → 9 个首配字段
        //   （**没有** isDeviceLevel）
        assertEquals(
            listOf(
                "authForm",
                "payload",
                "groupAndModuleVersion",
                "message",
                // op=1 追加的首配字段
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
        assertEquals(1L, json.long("message"))
        assertEquals("2.0.1", json.str("groupAndModuleVersion"))
        assertEquals("health_group_name", json.str("groupName"))
        assertEquals(256L, json.long("groupType"))
        assertEquals(HuaweiIdentity.DEFAULT.appId, json.str("appId"))
        // ⚠ op=1 的外层**没有** isDeviceLevel
        assertEquals(null, json.str("isDeviceLevel"))
        val payload = requireNotNull(json.obj("payload"))
        assertEquals(1L, payload.long("operationCode"))
        // ⚠ op=1 的 payload **没有** pkgName / serviceType / keyLength
        assertEquals(
            listOf("version", "isoSalt", "peerAuthId", "operationCode", "seed", "peerUserType"),
            payload.entries.map { it.first },
        )
        assertEquals(null, payload.str("pkgName"))
        assertEquals(null, payload.str("serviceType"))
        assertEquals(null, payload.long("keyLength"))
    }

    @Test
    fun `op2 的 JSON 顶层键顺序与官方抓包一致且不带首配附加字段`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = ByteArray(8) { 0x33 },
        )
        val json = requireNotNull(HuaweiJson.parse(jsonOf(frame)))
        assertEquals(
            listOf("authForm", "payload", "message", "groupAndModuleVersion", "isDeviceLevel"),
            json.entries.map { it.first },
        )
        assertEquals(17L, json.long("message"))
        val payload = requireNotNull(json.obj("payload"))
        assertEquals(2L, payload.long("operationCode"))
    }

    @Test
    fun `serviceType 等于 groupId 且等于官方抓包里的值`() {
        // 官方 native 的公式：groupId = SHA256("health_group_name" + "|" + appId) 大写 hex
        // 官方 appId=com.huawei.health ⇒ 7B0BC0CB…E989（抓包实测）
        assertEquals(
            "7B0BC0CBCE474F6C238D9661C63400B797B166EA7849B3A370FC73A9A236E989",
            expectedGroupId("com.huawei.health"),
        )
        assertEquals(
            "88EB5D5049D0840F329D1308B1FF75B9AE9C06ECAE33BA6333C61B9E11ED2103",
            expectedGroupId("com.gohiking.app"),
        )
        assertEquals(
            "我们的 SERVICE_TYPE 必须等于按公式算出的 groupId",
            expectedGroupId(HuaweiHiChain.APP_ID),
            HuaweiHiChain.SERVICE_TYPE,
        )

        // op=1：外层的 groupId == SERVICE_TYPE
        val op1 = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val op1Json = requireNotNull(HuaweiJson.parse(jsonOf(op1)))
        assertEquals("groupId 必须等于 serviceType", HuaweiHiChain.SERVICE_TYPE, op1Json.str("groupId"))

        // op=2：payload.serviceType == groupId（== SERVICE_TYPE）
        val op2 = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_BIND_OR_RECONNECT,
            requestId = ByteArray(8) { 0x33 },
        )
        val op2Json = requireNotNull(HuaweiJson.parse(jsonOf(op2)))
        assertEquals(
            "payload.serviceType 也必须等于 groupId",
            HuaweiHiChain.SERVICE_TYPE,
            assertNotNull(op2Json.obj("payload")).str("serviceType"),
        )
    }

    @Test
    fun `appId 必须是官方的 com huawei health`() {
        // ⚠ **回归护栏**（2026-11-18 订正）：appId 一变，groupId 就变
        //   ⇒ 表侧的 group 服务对不上 ⇒ op=0x01 首配请求被**静默丢弃**
        //   （真机实测：用我们自己的 appId 时表侧只弹「打开华为运动健康扫描二维码添加设备」
        //     的未绑定横幅，**不是**给我们的 HiChain 确认框 ⇒ 该假设已被证伪）。
        assertEquals("com.huawei.health", HuaweiHiChain.APP_ID)
        assertEquals(
            "我们必须与已跑通的开源实现用同一个分组",
            expectedGroupId("com.huawei.health"),
            HuaweiHiChain.SERVICE_TYPE,
        )
    }

    /** 按官方公式算 groupId（= `SHA256(groupName + "|" + appId)` 大写 hex）。 */
    private fun expectedGroupId(appId: String): String =
        HuaweiCrypto.sha256(
            (HuaweiHiChain.GROUP_NAME + "|" + appId).toByteArray(Charsets.US_ASCII),
        ).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }.uppercase()

    @Test
    fun `诊断输出：把 op1 的整帧与 JSON 打到 stdout（抓包比对用）`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        println("=== HUAWEI_FRAME_OP1_STEP1_HEX ===")
        println(frame.payload.toHex())
        println("=== HUAWEI_JSON_OP1_STEP1 ===")
        println(jsonOf(frame))
        println("=== END ===")
        // ⚠⚠ **审查修复：SPC-2-14** —— 原先是 `assertTrue(true)`（**恒真 ⇒ 什么也不验**）
        //   ⇒ ⇒ 现在把**整帧 payload 逐字钉死**（1262 个 hex 字符 = 631 字节）
        //   ⇒ ⇒ 帧的**任何**改动（字段顺序 / TLV 长度 / 编码 / 密钥派生）**立刻红**
        assertEquals(
            "设备鉴权 op1 step1 的整帧 payload 必须逐字不变（改了 ⇒ 表侧解析失败）",
            goldenFrameHex,
            frame.payload.toHex(),
        )
    }

    /** 取帧 TLV 0x01 里的 JSON 文本（**去掉结尾 NUL**；op=1 的 JSON 本来就没有 NUL）。 */
    private fun jsonOf(frame: HuaweiFrame): String {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(frame.tlvBytes))
        val raw = tlvs.first { it.tag == 0x01 }.value
        val end = if (raw.isNotEmpty() && raw[raw.size - 1] == 0.toByte()) raw.size - 1 else raw.size
        return String(raw, 0, end, Charsets.UTF_8)
    }
    /**
     * **设备鉴权 op1 step1 的整帧 payload（逐字钉死）**（审查修复：**SPC-2-14**）。
     *
     * ⚠⚠ **为什么要钉整帧**：⚠ 帧里任何一个字节变了 ⇒ ⇒ 表侧解析失败
     *   ⇒ ⇒ **握手静默失败** ⇒ ⇒ 而当时**只查长度**查不出来。
     */
    private val goldenFrameHex: String =
        "01280184657b2261757468466f726d223a302c227061796c6f6164223a7b2276657273696f6e223a7b226d696e566572" +
        "73696f6e223a22312e302e30222c2263757272656e7456657273696f6e223a22322e302e3136227d2c2269736f53616c" +
        "74223a223131313131313131313131313131313131313131313131313131313131313131222c22706565724175746849" +
        "64223a223333333633353635363633323338363133313335363533313337333333323339222c226f7065726174696f6e" +
        "436f6465223a312c2273656564223a223232323232323232323232323232323232323232323232323232323232323232" +
        "3232323232323232323232323232323232323232323232323232323232323232222c2270656572557365725479706522" +
        "3a307d2c2267726f7570416e644d6f64756c6556657273696f6e223a22322e302e31222c226d657373616765223a312c" +
        "22726571756573744964223a2233363839333438383134373431393130333233222c2267726f75704964223a22374230" +
        "424330434243453437344636433233384439363631433633343030423739374231363645413738343942334133373046" +
        "43373341394132333645393839222c2267726f75704e616d65223a226865616c74685f67726f75705f6e616d65222c22" +
        "67726f75704f70223a322c2267726f757054797065223a3235362c22706565724465766963654964223a223336356566" +
        "3238613135653137333239222c22636f6e6e4465766963654964223a2233363565663238613135653137333239222c22" +
        "6170704964223a22636f6d2e6875617765692e6865616c7468222c226f776e65724e616d65223a22227d020101030833" +
        "33333333333333"

}
