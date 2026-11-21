package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.GeneralSecurityException

/**
 * [HuaweiBusinessCommand] —— **业务命令构造器 + 加密信封 + 结果码**的逐字节向量。
 *
 * ⚠ 全部断言都是 **逐字节相等**（不看长度）—— 协议错一个字节就是错。
 */
class HuaweiBusinessCommandTest {

    // ------------------------------------------------------------------ 命令构造器

    @Test
    fun `能力位图查询逐字节`() {
        val payload = HuaweiBusinessCommand.capabilityQueryPayload(
            listOf(HuaweiCapabilityQueryEntry(serviceId = 7, commandIds = listOf(23))),
        )

        // 81 06 | 02 01 07 03 01 17
        //   └ 81 = 容器 tag；06 = service 条目区字节数
        // ⚠ **载荷里没有命令字 `01 03`** —— 命令字由加密层在密文外拼
        assertArrayEquals(hex("8106020107030117"), payload)
    }

    @Test
    fun `能力位图查询多个 service 时 totalSize 累加`() {
        val payload = HuaweiBusinessCommand.capabilityQueryPayload(
            listOf(
                HuaweiCapabilityQueryEntry(serviceId = 7, commandIds = listOf(23, 28)),
                HuaweiCapabilityQueryEntry(serviceId = 1, commandIds = listOf(8)),
            ),
        )

        // 81 0d | 02 01 07 03 02 17 1c | 02 01 01 03 01 08   （totalSize = 7 + 6 = 13）
        assertArrayEquals(hex("810d0201070302171c020101030108"), payload)
    }

    @Test
    fun `VarInt 沿用既有的大端七位组约定`() {
        // ⚠ 492 → 83 6c（写成小端组会解出 13827 —— 实测踩过的坑）
        assertArrayEquals(hex("836c"), HuaweiTlvCodec.writeVarInt(492))

        // 造一个 service 条目区正好 492 字节的请求 ⇒ totalSize 必须是 83 6c
        // （条目区 = 02 01 07 03 <varint n> <n 个 cmdId> = 3 + 1 + 2 + 486 = 492）
        val payload = HuaweiBusinessCommand.capabilityQueryPayload(
            listOf(HuaweiCapabilityQueryEntry(serviceId = 7, commandIds = List(486) { 23 })),
        )

        // 容器 tag(1) + varint(492)(2) + 条目区(492) = 495
        assertArrayEquals(hex("81836c"), payload.copyOfRange(0, 3))
        assertEquals(3 + 492, payload.size)
    }

    @Test
    fun `写设备时间逐字节`() {
        val payload = HuaweiBusinessCommand.setDeviceTimePayload(unixSeconds = 1700000000L)

        // 65 53 f1 00 | 00 00（unix 秒大端 + 时区 0x0000）
        assertArrayEquals(hex("6553f1000000"), payload)
    }

    @Test
    fun `写设备时间的时区字段`() {
        assertEquals(0x0000, HuaweiBusinessCommand.timezoneField(0))
        assertEquals(0x0800, HuaweiBusinessCommand.timezoneField(8))
        assertEquals(0x8800, HuaweiBusinessCommand.timezoneField(-8))
    }

    @Test
    fun `设备版本信息逐字节`() {
        val payload = HuaweiBusinessCommand.deviceInfoPayload()

        assertArrayEquals(
            hex("01000200070009000a001100120013002000210022002300"),
            payload,
        )
    }

    @Test
    fun `取今日汇总逐字节`() {
        assertArrayEquals(hex("0100"), HuaweiBusinessCommand.todaySummaryPayload())
    }

    @Test
    fun `按帧数取健康数据逐字节`() {
        val payload = HuaweiBusinessCommand.healthByFrameCountPayload(
            startUnixSeconds = 1700000000L,
            endUnixSeconds = 1700086400L,
        )

        // 01 01 00 | 03 04 65 53 f1 00 | 04 04 65 55 42 80
        assertArrayEquals(hex("01010003046553f100040465554280"), payload)
    }

    @Test
    fun `按帧数取健康数据不带结束时间`() {
        val payload = HuaweiBusinessCommand.healthByFrameCountPayload(startUnixSeconds = 1700000000L)

        assertArrayEquals(hex("01010003046553f100"), payload)
    }

    @Test
    fun `按帧取健康数据逐字节`() {
        val payload = HuaweiBusinessCommand.healthByFramePayload(frameIndex = 1, frameIndex2 = 2)

        // 81 08 | 01 02 00 01 | 03 02 00 02
        assertArrayEquals(hex("81080102000103020002"), payload)
    }

    @Test
    fun `设上报阈值逐字节`() {
        val payload = HuaweiBusinessCommand.setReportThresholdPayload(
            listOf(HuaweiReportThreshold(id = 1, flag = 1, threshold = 100, extended = 0)),
        )

        // 81 07 | 02 05 01 01 00 64 00
        assertArrayEquals(hex("810702050101006400"), payload)
    }

    @Test
    fun `设上报阈值多项时长度累加`() {
        val payload = HuaweiBusinessCommand.setReportThresholdPayload(
            listOf(
                HuaweiReportThreshold(id = 1, flag = 1, threshold = 100, extended = 0),
                HuaweiReportThreshold(id = 2, flag = 0, threshold = 300, extended = 7),
            ),
        )

        // 81 0e | 02 05 01 01 00 64 00 | 02 05 02 00 01 2c 07
        assertArrayEquals(hex("810e0205010100640002050200012c07"), payload)
    }

    @Test
    fun `开设备上报逐字节`() {
        assertArrayEquals(hex("010101"), HuaweiBusinessCommand.enableReportPayload())
    }

    // ------------------------------------------------------------------ 加密信封

    @Test
    fun `加密信封的布局与密文逐字节`() {
        val key = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val plain = HuaweiBusinessCommand.enableReportPayload()

        val envelope = HuaweiBusinessEnvelope.encrypt(
            command = HuaweiBusinessCommand.COMMAND_ENABLE_REPORT,
            plainPayload = plain,
            sessionKey = key,
            iv = iv,
        )

        // 07 0f | 7c 01 01 | 7d 10 <16B IV> | 7e 13 <19B 密文‖tag>
        assertEquals(44, envelope.size)
        assertArrayEquals(hex("070f7c01017d10"), envelope.copyOfRange(0, 7))
        assertArrayEquals(iv, envelope.copyOfRange(7, 23))
        assertEquals(0x7E, envelope[23].toInt() and 0xFF)
        assertEquals(0x13, envelope[24].toInt() and 0xFF)
        // ⚠ 固定 key/IV ⇒ 密文是确定的（KAT）
        assertArrayEquals(hex("666da105bfa5f8d645424df0e5269217a5a417"), envelope.copyOfRange(25, 44))
    }

    @Test
    fun `加密的是命令字之后的载荷`() {
        val key = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val plain = HuaweiBusinessCommand.todaySummaryPayload()

        val envelope = HuaweiBusinessEnvelope.encrypt(0x0703, plain, key, iv)

        // 密文长度 = 明文长度 + 16（tag 在尾部）
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(envelope.copyOfRange(2, envelope.size)))
        val cipherText = requireNotNull(HuaweiTlvCodec.find(tlvs, 0x7E)).value
        assertEquals(plain.size + 16, cipherText.size)
    }

    @Test
    fun `解密能还原明文`() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val plain = HuaweiBusinessCommand.todaySummaryPayload()

        val envelope = HuaweiBusinessEnvelope.encrypt(0x0703, plain, key)

        assertArrayEquals(
            plain,
            requireNotNull(HuaweiBusinessEnvelope.decrypt(key, envelope.copyOfRange(2, envelope.size))),
        )
    }

    @Test
    fun `错 key 解不开`() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val wrongKey = ByteArray(32) { (it + 2).toByte() }
        val iv = ByteArray(16) { it.toByte() }
        val plain = HuaweiBusinessCommand.todaySummaryPayload()

        val envelope = HuaweiBusinessEnvelope.encrypt(0x0703, plain, key, iv)
        val tlvBytes = envelope.copyOfRange(2, envelope.size)

        assertNull(HuaweiBusinessEnvelope.decrypt(wrongKey, tlvBytes))
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(tlvBytes))
        val ct = requireNotNull(HuaweiTlvCodec.find(tlvs, 0x7E)).value
        try {
            HuaweiCrypto.aesGcmDecrypt(wrongKey, iv, ct)
            fail("错 key 不该解出明文")
        } catch (expected: GeneralSecurityException) {
            // 预期：tag 校验失败
        }
    }

    // ------------------------------------------------------------------ IV（type=4 ⇒ 全随机）

    @Test
    fun `IV 是 16 字节全随机`() {
        val iv = HuaweiIv.next()

        assertEquals(16, iv.size)
    }

    @Test
    fun `每次取的 IV 都不相同`() {
        val ivs = (1..64).map { HuaweiIv.next() }

        assertTrue(ivs.all { it.size == 16 })
        // ⇒ 64 次全不同的 16 字节（概率上不可能撞）
        assertEquals(64, ivs.map { it.toHex() }.toSet().size)
    }

    @Test
    fun `信封里的 IV 是随机的且每次不同`() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val plain = HuaweiBusinessCommand.todaySummaryPayload()

        val first = HuaweiBusinessEnvelope.encrypt(0x0703, plain, key)
        val second = HuaweiBusinessEnvelope.encrypt(0x0703, plain, key)

        val firstIv = envelopeIv(first)
        val secondIv = envelopeIv(second)

        assertEquals(16, firstIv.size)
        assertEquals(16, secondIv.size)
        assertTrue(firstIv.toHex() != secondIv.toHex())
    }

    @Test
    fun `信封里的 IV 全部 16 字节都参与随机`() {
        // ⚠ type=4 ⇒ **没有计数器**：后 4 字节也不是固定/递增的
        val ivs = (1..64).map {
            envelopeIv(HuaweiBusinessEnvelope.encrypt(0x0703, ByteArray(0), ByteArray(32)))
        }

        // ⇒ 后 4 字节也不能是「同一个常量」
        assertTrue(ivs.map { it.copyOfRange(12, 16).toHex() }.toSet().size > 1)
    }

    // ------------------------------------------------------------------ 0x0102 支持服务

    @Test
    fun `支持服务逐字节`() {
        val payload = HuaweiBusinessCommand.supportedServicesPayload(listOf(1, 7))

        // 01 02 | 01 07
        //   └ tag=0x01、长度=2、**值就是 serviceId 字节序列**（官方形态，**没有 count 前缀**）
        //     （官方 `ckh.java:79`：命令字 `01 02` 之后是 `01` + `varint(46)` + 46 个 id 字节）
        assertArrayEquals(hex("01020107"), payload)
    }

    @Test
    fun `支持服务的响应按官方位图解析`() {
        // 官方响应：`TLV(0x01)` 的值是**位图的 hex 串**（每个候选 service 一个字节，01=支持）
        val candidates = HuaweiCommandOrder.SERVICE_ORDER
        val bytes = ByteArray(candidates.size - 1) { 0 }
        bytes[0] = 1 // ⇒ candidates[1] 那个 service 被支持
        val hexText = bytes.joinToString("") { "%02x".format(it) }
        val payload = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x01, hexText.toByteArray(Charsets.US_ASCII))),
        )

        val parsed = HuaweiBusinessCommand.parseSupportedServices(payload)

        assertTrue(parsed.contains(1)) // ⚠ service 1 官方**无条件**包含
        assertTrue(parsed.contains(candidates[1]))
        assertFalse(parsed.contains(candidates[2])) // 没置位的不能出现
    }

    // ------------------------------------------------------------------ 0x0137 扩展位图

    @Test
    fun `扩展位图请求逐字节`() {
        assertArrayEquals(hex("0100"), HuaweiBusinessCommand.extendedBitmapRequestPayload())
    }

    @Test
    fun `扩展位图的位序是 LSB first`() {
        // bit 0 → byte0 bit0(0x01)；bit 7 → byte0 bit7(0x80)；bit 8 → byte1 bit0
        val payload = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, hex("8101"))))

        assertEquals(setOf(0, 7, 8), HuaweiBusinessCommand.parseExtendedBitmap(payload))
    }

    @Test
    fun `扩展位图的位图可以造出来`() {
        assertArrayEquals(hex("8101"), HuaweiBitmap.build(listOf(0, 7, 8)))
        assertEquals(setOf(0, 7, 8), HuaweiBitmap.enabledBits(hex("8101")))
    }

    // ------------------------------------------------------------------ 0x0131 设置位图

    @Test
    fun `设置位图逐字节`() {
        val payload = HuaweiBusinessCommand.setBitmapPayload(hex("8101"))

        assertArrayEquals(hex("01028101"), payload)
    }

    // ------------------------------------------------------------------ 0x1A01 账号（msc.java 的构造点）

    @Test
    fun `账号逐字节`() {
        // 01 03 61 62 63  （tag=01、len=03、ASCII 原始字节）
        assertArrayEquals(hex("0103616263"), HuaweiBusinessCommand.accountPayload("abc"))
    }

    @Test
    fun `账号的长度按 UTF-8 字节数而不是字符数`() {
        // 「中文」= 3 个字符、**6 个 UTF-8 字节** ⇒ 长度字段是 06
        val payload = HuaweiBusinessCommand.accountPayload("中文")

        assertArrayEquals(hex("0106e4b8ade69687"), payload)
    }

    @Test
    fun `空账号不构造载荷`() {
        // ⚠ 官方 msc.java:34-39 判空后直接 return ⇒ 账号为空时**根本不下发** 0x1A01
        try {
            HuaweiBusinessCommand.accountPayload("")
            fail("空账号不该构造出载荷")
        } catch (expected: IllegalArgumentException) {
            // 预期
        }
        try {
            HuaweiBusinessCommand.accountPayload("   ")
            fail("空白账号不该构造出载荷")
        } catch (expected: IllegalArgumentException) {
            // 预期
        }
    }

    @Test
    fun `账号命令的发送判定走校验器`() {
        assertTrue(HuaweiBusinessCommand.shouldSendAccount("abcde"))
        assertFalse(HuaweiBusinessCommand.shouldSendAccount(""))
        assertFalse(HuaweiBusinessCommand.shouldSendAccount(null))
        assertFalse(HuaweiBusinessCommand.shouldSendAccount("0"))
    }

    // ------------------------------------------------------------------ 0x1A05 账号下发（SendAccountToDeviceCommand）

    @Test
    fun `账号下发逐字节`() {
        // 1A 05 01 | 03 | 61 62 63 | 03 01 01
        assertArrayEquals(
            hex("1a0501" + "03" + "616263" + "030101"),
            HuaweiBusinessCommand.sendAccountPayload("abc"),
        )
    }

    @Test
    fun `账号下发的空账号形态`() {
        // ⚠ 官方「没登录」时把 USER_ID 置成空串并**照发** ⇒ 1A 05 01 | 00 | 03 01 01
        assertArrayEquals(
            hex("1a0501" + "00" + "030101"),
            HuaweiBusinessCommand.sendAccountPayload(""),
        )
    }

    @Test
    fun `账号下发的长度按 UTF-8 字节数`() {
        val payload = HuaweiBusinessCommand.sendAccountPayload("中文")

        // 1A 05 01 | 06 | e4 b8 ad e6 96 87 | 03 01 01
        assertArrayEquals(
            hex("1a0501" + "06" + "e4b8ade69687" + "030101"),
            payload,
        )
    }

    @Test
    fun `账号下发的响应能解析出账号状态码`() {
        // tag=0x02、value=0x01 ⇒ 账号不一致
        val payload = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, byteArrayOf(0x01))))

        assertEquals(1, HuaweiBusinessCommand.parseAccountStatus(payload))
    }

    @Test
    fun `账号下发的响应没有 tag 0x02 时是 null`() {
        assertNull(HuaweiBusinessCommand.parseAccountStatus(ByteArray(0)))
        assertNull(
            HuaweiBusinessCommand.parseAccountStatus(
                HuaweiTlvCodec.build(listOf(HuaweiTlv(0x03, byteArrayOf(0x01)))),
            ),
        )
    }

    // ------------------------------------------------------------------ 0x1A06 确认用户选择

    @Test
    fun `确认用户选择逐字节`() {
        // 7F 04 00 01 86 A0  （tag=7F、len=04、100000 的大端 4 字节）
        assertArrayEquals(hex("7f04000186a0"), HuaweiBusinessCommand.accountConfirmPayload())
    }

    // ------------------------------------------------------------------ 0x013D 查表状态

    @Test
    fun `查表状态逐字节`() {
        assertArrayEquals(hex("0100"), HuaweiBusinessCommand.wearStatusPayload())
    }

    // ------------------------------------------------------------------ 0x0135 关联信息

    @Test
    fun `关联信息逐字节`() {
        assertArrayEquals(hex("010101"), HuaweiBusinessCommand.linkageInfoPayload())
    }

    // ------------------------------------------------------------------ 0x0723 / 0x0729 心率能力下发

    @Test
    fun `下发新静息心率能力逐字节`() {
        val payload = HuaweiBusinessCommand.restingHeartRateCapabilityPayload()

        // 01 04 00 00 00 01  （6 字节，与官方抓包明文 6 字节吻合）
        assertArrayEquals(hex("010400000001"), payload)
        assertEquals(6, payload.size)
    }

    @Test
    fun `中高强度心率区间预置值逐字节`() {
        val payload = HuaweiBusinessCommand.heartRateRangePresetPayload(
            v1 = 0x11,
            v2 = 0x22,
            v6 = 0x66,
            v3 = 0x33,
            v4 = 0x44,
            v5 = 0x55,
        )

        // 官方拼接顺序 = 01 | 02 | 06 | 03 | 04 | 05（⚠ 6 在 2 之后、3 之前）
        assertArrayEquals(
            hex("010111" + "020122" + "060166" + "030133" + "040144" + "050155"),
            payload,
        )
        assertEquals(18, payload.size)
    }

    @Test
    fun `中高强度心率区间预置值的 TLV 顺序被钉死`() {
        val payload = HuaweiBusinessCommand.heartRateRangePresetPayload(
            v1 = 0x11,
            v2 = 0x22,
            v6 = 0x66,
            v3 = 0x33,
            v4 = 0x44,
            v5 = 0x55,
        )

        val tags = requireNotNull(HuaweiTlvCodec.parse(payload)).map { it.tag }

        assertEquals(listOf(0x01, 0x02, 0x06, 0x03, 0x04, 0x05), tags)
    }

    // ------------------------------------------------------------------ 0x0130 协议同意

    @Test
    fun `协议同意逐字节`() {
        val payload = HuaweiBusinessCommand.protocolConsentPayload(
            listOf(
                listOf(HuaweiTlv(0x01, byteArrayOf(0x11))),
                listOf(HuaweiTlv(0x02, byteArrayOf(0x22))),
                listOf(HuaweiTlv(0x03, byteArrayOf(0x33))),
            ),
        )

        // 81 0f | 01 03 01 01 11 | 02 03 02 01 22 | 03 03 03 01 33
        assertArrayEquals(hex("810f010301011102030201220303030133"), payload)
    }

    // ------------------------------------------------------------------ 0x013E 主设备

    @Test
    fun `主设备逐字节`() {
        val payload = HuaweiBusinessCommand.primaryDevicePayload(
            relationship = HuaweiBusinessCommand.PRIMARY_RELATIONSHIP_MAIN,
            deviceName = "HUAWEI Mate 60 Pro",
        )

        // 01 01 01 | 02 12 <18B 设备名> | 03 01 00
        //   └ TLV2 的长度是 **VarInt**（18 < 128 ⇒ 单字节 0x12），**不是 2 字节定长**
        assertArrayEquals(
            hex("010101" + "0212" + "485541574549204d6174652036302050726f" + "030100"),
            payload,
        )
    }

    @Test
    fun `主设备的算术自洽校验能钉死长度字段是 VarInt`() {
        // 官方抓包 0x013E 明文 33 字节：
        //   TLV1(3) + TLV2(1 + varintLen + N) + TLV3(3) = 33 ⇒ varintLen + N = 26
        // 设备名 N = 25 字节 ⇒ varintLen = 1 ⇒ **单字节 VarInt**
        //   （若长度是 2 字节定长 ⇒ N = 33 - 6 - 3 = 24，与「设备名 25 字节」矛盾 ⇒ 证伪）
        val name25 = "A".repeat(25)
        val payload25 = HuaweiBusinessCommand.primaryDevicePayload(deviceName = name25)

        // TLV2 = 02 <len> <25 字节> ⇒ len 落在第 2 个字节，且是**单字节** 0x19
        assertEquals(0x02, payload25[3].toInt() and 0xFF)
        assertEquals(25, payload25[4].toInt() and 0xFF)
        assertEquals(3 + 1 + 1 + 25 + 3, payload25.size)

        // 25 字符时长度仍是**单字节 VarInt**
        assertEquals(0x19, payload25[4].toInt() and 0xFF)
    }

    @Test
    fun `主设备的设备名超过 127 字节时长度变成 2 字节 VarInt`() {
        val payload = HuaweiBusinessCommand.primaryDevicePayload(deviceName = "A".repeat(128))

        // TLV2 = 02 | 81 00（VarInt 128 = 高位组 1 带续位 + 低位组 0）| <128 字节>
        assertEquals(0x02, payload[3].toInt() and 0xFF)
        assertEquals(0x81, payload[4].toInt() and 0xFF)
        assertEquals(0x00, payload[5].toInt() and 0xFF)
        assertEquals(3 + 1 + 2 + 128 + 3, payload.size)
    }

    @Test
    fun `主设备的辅助设备关系`() {
        val payload = HuaweiBusinessCommand.primaryDevicePayload(
            relationship = HuaweiBusinessCommand.PRIMARY_RELATIONSHIP_ASSISTANT,
            deviceName = "ABC",
        )

        // TLV1 = 02（辅助设备）
        assertArrayEquals(hex("010102"), payload.copyOfRange(0, 3))
    }

    @Test
    fun `主设备的 relationShip 非法值抛异常`() {
        // ⚠ 官方值域只有 1（主）/ 2（辅助）⇒ 旧的 0 非法
        try {
            HuaweiBusinessCommand.primaryDevicePayload(relationship = 3, deviceName = "ABC")
            fail("relationShip=3 不该被接受")
        } catch (expected: IllegalArgumentException) {
            // 预期
        }
        try {
            HuaweiBusinessCommand.primaryDevicePayload(relationship = 0, deviceName = "ABC")
            fail("relationShip=0 不该被接受")
        } catch (expected: IllegalArgumentException) {
            // 预期
        }
    }

    @Test
    fun `主设备不等响应`() {
        assertTrue(HuaweiBusinessCommand.COMMANDS_WITHOUT_RESPONSE.contains(0x013E))
    }

    // ------------------------------------------------------------------ 0x0108 电量

    @Test
    fun `电量请求逐字节`() {
        assertArrayEquals(hex("0100"), HuaweiBusinessCommand.batteryRequestPayload())
    }

    // ------------------------------------------------------------------ 0x0717 / 0x0724

    @Test
    fun `开自动心率与自动血氧逐字节`() {
        assertArrayEquals(hex("010101"), HuaweiBusinessCommand.autoHeartRatePayload(true))
        assertArrayEquals(hex("010100"), HuaweiBusinessCommand.autoHeartRatePayload(false))
        assertArrayEquals(hex("010101"), HuaweiBusinessCommand.autoSpo2Payload(true))
        assertArrayEquals(hex("010100"), HuaweiBusinessCommand.autoSpo2Payload(false))
    }

    // ------------------------------------------------------------------ 命令字与关联收尾顺序

    @Test
    fun `命令字按反编译结论订正`() {
        // 账号下发 = 0x1A05（mrj.java：SendAccountToDeviceCommand，TAG "1A05"）
        assertEquals(0x1A05, HuaweiBusinessCommand.COMMAND_ACCOUNT_SEND)
        // 0x1A01（msc.java：setServiceID(26) + setCommandID(1)）是另一条账号相关命令
        assertEquals(0x1A01, HuaweiBusinessCommand.COMMAND_ACCOUNT)
        assertEquals(0x1A06, HuaweiBusinessCommand.COMMAND_ACCOUNT_CONFIRM)
        assertEquals(0x013D, HuaweiBusinessCommand.COMMAND_WEAR_STATUS)
        assertEquals(0x0135, HuaweiBusinessCommand.COMMAND_LINKAGE_INFO)
        assertEquals(0x0723, HuaweiBusinessCommand.COMMAND_RESTING_HEART_RATE_CAPABILITY)
        assertEquals(0x0729, HuaweiBusinessCommand.COMMAND_HEART_RATE_RANGE_PRESET)
    }

    @Test
    fun `响应集合按反编译结论订正`() {
        assertTrue(HuaweiBusinessCommand.COMMANDS_WITH_RESPONSE.contains(0x1A06))
        assertTrue(HuaweiBusinessCommand.COMMANDS_WITH_RESPONSE.contains(0x013D))
        assertTrue(HuaweiBusinessCommand.COMMANDS_WITHOUT_RESPONSE.contains(0x013E))
    }

    @Test
    fun `官方关联收尾的命令顺序`() {
        // 真机抓包的 phone→watch 顺序：能力查询 0x0103 在握手终结 0x0137 **之前**
        assertEquals(
            listOf(
                0x0107, 0x0105, 0x0102, 0x0103, 0x0137, 0x1A05,
                0x0131, 0x0135, 0x013E, 0x013D,
            ),
            HuaweiBusinessCommand.OFFICIAL_ASSOCIATION_TAIL_COMMANDS,
        )
    }

    @Test
    fun `本仓关联收尾以官方序列为前缀`() {
        val official = HuaweiBusinessCommand.OFFICIAL_ASSOCIATION_TAIL_COMMANDS
        val ours = HuaweiBusinessCommand.ASSOCIATION_TAIL_COMMANDS

        assertEquals(official, ours.subList(0, official.size))
        assertEquals(
            listOf(
                0x0107, 0x0105, 0x0102, 0x0103, 0x0137, 0x1A05,
                0x0131, 0x0135, 0x013E, 0x013D,
                0x1A01, 0x0130, 0x0108, 0x0717, 0x0724,
            ),
            ours,
        )
    }

    // ------------------------------------------------------------------ 0x070A 分钟数据计数

    @Test
    fun `分钟数据计数请求逐字节`() {
        val payload = HuaweiBusinessCommand.minuteCountPayload(
            startUnixSeconds = 1727040000L,
            endUnixSeconds = 1727126400L,
        )

        // ⚠ 官方 App 的载荷**前面带一个空的 0x81 容器**（反编译 `mdv.e(long,long)`：
        //   `put(bArr)`，其中 `bArr = {-127, 0}` = `81 00`）⇒ 它是**平级**的两个 TLV。
        //   逐字节：81 00 | 03 04 66 f0 8a 00 | 04 04 66 f1 db 80
        assertArrayEquals(hex("8100030466f08a00040466f1db80"), payload)
    }

    @Test
    fun `分钟数据计数的块数能取出来`() {
        // 响应 = 81 { 2 = 块数（2B 大端） }
        val payload = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x81, HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, hex("0012")))))),
        )

        assertEquals(18, HuaweiBusinessCommand.parseMinuteBlockCount(payload))
    }

    @Test
    fun `分钟数据计数的块数取不出来时是 null`() {
        assertNull(HuaweiBusinessCommand.parseMinuteBlockCount(ByteArray(0)))
        assertNull(HuaweiBusinessCommand.parseMinuteBlockCount(hex("00010203")))
    }

    // ------------------------------------------------------------------ 0x070B 按块取分钟数据

    @Test
    fun `按块取分钟数据请求逐字节`() {
        val payload = HuaweiBusinessCommand.minuteBlockPayload(blockNumber = 7)

        // 81 04 02 02 00 07
        assertArrayEquals(hex("810402020007"), payload)
    }

    @Test
    fun `按块取分钟数据的块号与块起始秒能取出来`() {
        val payload = minuteBlockResponse(
            blockNumber = 7,
            blockStartSeconds = 1727040000L,
            minutes = listOf(0 to hex("4E00500004003C48")),
        )

        assertEquals(7, HuaweiBusinessCommand.parseMinuteBlockNumber(payload))
        assertEquals(1727040000L, HuaweiBusinessCommand.parseMinuteBlockStartSeconds(payload))
    }

    @Test
    fun `按块取分钟数据的 0x84 原始字节能取出来`() {
        val minute0 = hex("4E00500004003C48")
        val minute1 = hex("CE0300640005004B50623A")
        val payload = minuteBlockResponse(
            blockNumber = 7,
            blockStartSeconds = 1727040000L,
            minutes = listOf(0 to minute0, 1 to minute1),
        )

        val raws = HuaweiBusinessCommand.parseMinuteRawBytes(payload)

        assertEquals(2, raws.size)
        assertArrayEquals(minute0, raws[0])
        assertArrayEquals(minute1, raws[1])
    }

    @Test
    fun `0x84 原始字节与解析侧口径一致`() {
        // ⇒ 解析侧 [HuaweiMinuteData.parseBlock] 能把同一份字节解出分钟
        val minute0 = hex("4E00500004003C48")
        val payload = minuteBlockResponse(
            blockNumber = 0,
            blockStartSeconds = 1727040000L,
            minutes = listOf(0 to minute0),
        )

        val raws = HuaweiBusinessCommand.parseMinuteRawBytes(payload)
        val records = HuaweiMinuteData.parseBlock(payload)

        assertEquals(1, raws.size)
        assertArrayEquals(minute0, raws[0])
        assertEquals(1, records.size)
        assertEquals(72, records[0].heartRateBpm)
        assertEquals(80, records[0].stepCount)
    }

    @Test
    fun `没有 0x84 时原始字节是空列表`() {
        val payload = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(
                    0x81,
                    HuaweiTlvCodec.build(
                        listOf(
                            HuaweiTlv(0x02, hex("0007")),
                            HuaweiTlv(0x03, hex("67319b00")),
                        ),
                    ),
                ),
            ),
        )

        assertTrue(HuaweiBusinessCommand.parseMinuteRawBytes(payload).isEmpty())
        assertNull(HuaweiBusinessCommand.parseMinuteBlockStartSeconds(ByteArray(0)))
    }

    // ------------------------------------------------------------------ 结果码

    @Test
    fun `通用结果码解析取 4 字节大端`() {
        // 7F 04 00 01 86 A0  ⇒ 100000（mri.java：ego.i(100000) = 4 字节大端）
        assertEquals(100000, HuaweiBusinessCommand.parseResultCode(hex("7f04000186a0")))
    }

    @Test
    fun `通用结果码解析在没有 0x7F 时是 null`() {
        assertNull(HuaweiBusinessCommand.parseResultCode(ByteArray(0)))
        assertNull(HuaweiBusinessCommand.parseResultCode(hex("0100")))
        assertNull(
            HuaweiBusinessCommand.parseResultCode(
                HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, byteArrayOf(0x00)))),
            ),
        )
    }

    @Test
    fun `通用结果码解析在 0x7F 不在首位时也能找到`() {
        val payload = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x01, byteArrayOf(0x00)),
                HuaweiTlv(0x7F, hex("000186a0")),
            ),
        )

        assertEquals(100000, HuaweiBusinessCommand.parseResultCode(payload))
    }

    @Test
    fun `结果码 100000 判定成功`() {
        val payload = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x7F, HuaweiTlvCodec.writeVarInt(100000))),
        )

        val code = HuaweiBusinessResponse.resultCodeOf(payload)

        assertEquals(100000, code)
        assertTrue(HuaweiBusinessResponse.isSuccess(requireNotNull(code)))
    }

    @Test
    fun `结果码用大端整数写也认`() {
        val payload = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x7F, hex("000186a0"))),
        )

        assertEquals(100000, HuaweiBusinessResponse.resultCodeOf(payload))
    }

    @Test
    fun `其它结果码是错误码`() {
        val payload = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x7F, HuaweiTlvCodec.writeVarInt(16390))),
        )

        val code = requireNotNull(HuaweiBusinessResponse.resultCodeOf(payload))

        assertEquals(16390, code)
        assertFalse(HuaweiBusinessResponse.isSuccess(code))
    }

    @Test
    fun `首个 TLV 不是 0x7F 时没有结果码`() {
        val payload = HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x01, byteArrayOf(0x02)), HuaweiTlv(0x7F, HuaweiTlvCodec.writeVarInt(100000))),
        )

        assertNull(HuaweiBusinessResponse.resultCodeOf(payload))
    }

    @Test
    fun `空载荷没有结果码`() {
        assertNull(HuaweiBusinessResponse.resultCodeOf(ByteArray(0)))
    }

    // ------------------------------------------------------------------ 工具

    /** 断言非空并**返回它**（JUnit 的 `assertNotNull` 返回 void）。 */
    private fun <T> requireNotNull(value: T?): T {
        org.junit.Assert.assertNotNull(value)
        // ⚠ 审查修复：STD-2-10 —— 原为 `return value!!`（禁 `!!`）；这里用 **stdlib** 的
        //   `checkNotNull` ⇒ **不与本文件同名的 `requireNotNull` 递归**（曾因批量改名造成栈溢出）。
        return checkNotNull(value) { "期望非 null，实际为 null" }
    }

    /** 从信封里取出 TLV `0x7D` 的 **IV**。 */
    private fun envelopeIv(envelope: ByteArray): ByteArray {
        val tlvs = requireNotNull(HuaweiTlvCodec.parse(envelope.copyOfRange(2, envelope.size)))
        return requireNotNull(HuaweiTlvCodec.find(tlvs, 0x7D)).value
    }

    /**
     * 造一个完整的 `0x070B` 块响应载荷（`0x81 { 2=块号, 3=块起始秒, 0x84×N }`）。
     */
    private fun minuteBlockResponse(
        blockNumber: Int,
        blockStartSeconds: Long,
        minutes: List<Pair<Int, ByteArray>>,
    ): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, hex("%04x".format(blockNumber))),
                HuaweiTlv(
                    0x03,
                    byteArrayOf(
                        ((blockStartSeconds shr 24) and 0xFF).toByte(),
                        ((blockStartSeconds shr 16) and 0xFF).toByte(),
                        ((blockStartSeconds shr 8) and 0xFF).toByte(),
                        (blockStartSeconds and 0xFF).toByte(),
                    ),
                ),
            ) + minutes.map { (offset, raw) ->
                HuaweiTlv(
                    0x84,
                    HuaweiTlvCodec.build(
                        listOf(
                            HuaweiTlv(0x05, byteArrayOf(offset.toByte())),
                            HuaweiTlv(0x06, raw),
                        ),
                    ),
                )
            },
        )
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
    }

    private fun hex(raw: String): ByteArray {
        val out = ByteArray(raw.length / 2)
        for (index in out.indices) {
            out[index] = raw.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
}
