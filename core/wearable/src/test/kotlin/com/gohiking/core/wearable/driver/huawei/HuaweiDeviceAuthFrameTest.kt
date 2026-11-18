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
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)!!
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
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)!!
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
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)!!
        assertEquals(listOf(0x01, 0x02, 0x03), tlvs.map { it.tag })
        // TLV1 = JSON，且**以 NUL 结尾**
        val json = tlvs.first { it.tag == 0x01 }.value
        assertEquals("JSON TLV 必须以 NUL 结尾", 0.toByte(), json.last())
        // TLV3 = requestId（8 字节）
        assertEquals(8, tlvs.first { it.tag == 0x03 }.value.size)
    }

    @Test
    fun `op1 的 JSON 顶层键顺序与官方一致且带首配附加字段`() {
        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val json = HuaweiJson.parse(jsonOf(frame))!!
        // 官方 op=2 的顶层顺序：authForm → payload → message → groupAndModuleVersion → isDeviceLevel
        assertEquals(
            listOf(
                "authForm",
                "payload",
                "message",
                "groupAndModuleVersion",
                "isDeviceLevel",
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
        val payload = assertNotNull(json.obj("payload"))
        assertEquals(1L, payload.long("operationCode"))
        assertEquals("com.huawei.devicegroupmanage", payload.str("pkgName"))
        assertEquals(32L, payload.long("keyLength"))
        assertEquals(HuaweiHiChain.SERVICE_TYPE, payload.str("serviceType"))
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
        val json = HuaweiJson.parse(jsonOf(frame))!!
        assertEquals(
            listOf("authForm", "payload", "message", "groupAndModuleVersion", "isDeviceLevel"),
            json.entries.map { it.first },
        )
        assertEquals(17L, json.long("message"))
        val payload = assertNotNull(json.obj("payload"))
        assertEquals(2L, payload.long("operationCode"))
    }

    @Test
    fun `serviceType 等于 groupId 且等于官方抓包里的值`() {
        // 官方 native 的公式：groupId = SHA256("health_group_name" + "|" + appId) 大写 hex
        // 官方 appId=com.huawei.health ⇒ 7B0BC0CB…E989（抓包实测）
        // 我们 appId=com.gohiking.app ⇒ 88EB5D50…D2103（自己的分组，与官方 App 共存）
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

        val frame = HuaweiHiChain.step1RequestFrame(
            randSelf = ByteArray(16) { 0x11 },
            seed = ByteArray(32) { 0x22 },
            authIdSelf = "365ef28a15e17329",
            operationCode = HuaweiHiChain.OPERATION_FIRST_PAIR,
            requestId = ByteArray(8) { 0x33 },
        )
        val json = HuaweiJson.parse(jsonOf(frame))!!
        assertEquals("groupId 必须等于 serviceType", HuaweiHiChain.SERVICE_TYPE, json.str("groupId"))
        assertEquals("payload.serviceType 也必须等于 groupId", HuaweiHiChain.SERVICE_TYPE, assertNotNull(json.obj("payload")).str("serviceType"))
    }

    @Test
    fun `appId 必须是本 App 自己的包名而不是官方的`() {
        // ⚠ **回归护栏**：用官方的 appId ⇒ groupId 与华为运动健康相同
        //   ⇒ 我们在往**别人的分组**里塞自己 ⇒ 表侧静默丢弃（2026-11-18 真机实测）。
        assertEquals("com.gohiking.app", HuaweiHiChain.APP_ID)
        assertNotEquals(
            "我们不能与官方 App 共用同一个分组",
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
        assertTrue(true)
    }

    /** 取帧 TLV 0x01 里的 JSON 文本（去掉结尾 NUL）。 */
    private fun jsonOf(frame: HuaweiFrame): String {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)!!
        val raw = tlvs.first { it.tag == 0x01 }.value
        return String(raw, 0, raw.size - 1, Charsets.UTF_8)
    }
}
