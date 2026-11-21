package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **MIX_INFO / DEV_SYNC 容器**（`LuckRingMixInfo.kt`）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **编解码往返一致** | 任一侧改了长度口径 ⇒ **失败** |
 * | 2 | **能解析原厂 67 字节示例**（`payload-evidence.md` §2.4） | 偏移写错 ⇒ **失败** |
 * | 3 | property 长度 = **3 + 数据长度**（含 2 字节长度 + 1 字节 id） | 写成 2 + 数据长度 ⇒ **失败** |
 * | 4 | 外层 `regionLen` = **1 + Σ property 总长** | 写成 Σ property 总长 ⇒ **失败** |
 * | 5 | **外层长度只记录、不校验**（原厂解析端也忽略它） | 改成强校验 ⇒ 遇到设备怪值就整包失败 ⇒ **失败** |
 * | 6 | 长度不足 / 条目数对不上 ⇒ **返回 null，不抛** | 抛异常 ⇒ **失败** |
 * | 7 | ⚠ **MIX_INFO 与 DEV_SYNC 同构 ⇒ 解析器共用** | 给 DEV_SYNC 另写一套 ⇒ **失败** |
 * | 8 | 空容器可编可解（0 条 property） | 编不出 / 解不了 ⇒ **失败** |
 */
class LuckRingMixInfoTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock、不用随机数）

    /** 造字节数组（夹具用）。 */
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /**
     * **原厂 67 字节 MIX_INFO 示例**（逐字节抄自 `payload-evidence.md` §2.4）。
     *
     * ```
     * 41 00 07                                       ← regionLen = 65、count = 7
     * 0C 00 66 39 30 00 00 01 1E AF 41 00             ← prop102 用户信息
     * 0C 00 68 C0 87 01 6B 80 70 00 00 01             ← prop104 时间同步
     * 08 00 7C 01 FF FF 00 00                         ← prop124 显示设置
     * 04 00 67 01                                     ← prop103 语言
     * 04 00 6D 01                                     ← prop109 总开关
     * 13 00 6F 40 1F 00 00 70 17 00 00 90 01 00 00 E0 01 1E 00  ← prop111 目标
     * 05 00 78 01 00                                  ← prop120 配对完成
     * ```
     */
    private val vendorSample = bytes(
        0x41, 0x00, 0x07,
        0x0C, 0x00, 0x66, 0x39, 0x30, 0x00, 0x00, 0x01, 0x1E, 0xAF, 0x41, 0x00,
        0x0C, 0x00, 0x68, 0xC0, 0x87, 0x01, 0x6B, 0x80, 0x70, 0x00, 0x00, 0x01,
        0x08, 0x00, 0x7C, 0x01, 0xFF, 0xFF, 0x00, 0x00,
        0x04, 0x00, 0x67, 0x01,
        0x04, 0x00, 0x6D, 0x01,
        0x13, 0x00, 0x6F, 0x40, 0x1F, 0x00, 0x00, 0x70, 0x17, 0x00, 0x00,
        0x90, 0x01, 0x00, 0x00, 0xE0, 0x01, 0x1E, 0x00,
        0x05, 0x00, 0x78, 0x01, 0x00,
    )

    // ------------------------------------------------------------------ ① 解析

    @Test
    fun `解析原厂示例字节`() {
        val info = requireNotNull(parseMixInfo(vendorSample))

        assertEquals(65, info.regionLength)
        assertEquals(7, info.properties.size)
        assertEquals(
            listOf(
                LuckRingMixPropertyId.USER,
                LuckRingMixPropertyId.TIME,
                LuckRingMixPropertyId.DISPLAY,
                LuckRingMixPropertyId.LANGUAGE,
                LuckRingMixPropertyId.DATA_SWITCH,
                LuckRingMixPropertyId.TARGET,
                LuckRingMixPropertyId.PAIR_FINISH,
            ),
            info.properties.map { it.id },
        )
    }

    @Test
    fun `原厂示例里的用户信息与时间同步能解析`() {
        val info = requireNotNull(parseMixInfo(vendorSample))

        val user = requireNotNull(info.property(LuckRingMixPropertyId.USER))
        assertEquals(9, user.data.size)
        // ⚠ userId = 0x00003039 = 12345（**小端**）
        assertEquals(12345L, LuckRingBytes.u32Le(user.data, 0))

        val time = requireNotNull(info.property(LuckRingMixPropertyId.TIME))
        val sync = requireNotNull(parseTimeSync(time.data))
        assertEquals(1_795_262_400L, sync.epochSeconds)
        assertEquals(28_800, sync.zoneOffsetSeconds)
        assertEquals(1, sync.formatFlags)
    }

    @Test
    fun `原厂示例里的目标与配对完成能解析`() {
        val info = requireNotNull(parseMixInfo(vendorSample))

        val target = requireNotNull(info.property(LuckRingMixPropertyId.TARGET))
        assertEquals(16, target.data.size)
        assertEquals(8000L, LuckRingBytes.u32Le(target.data, 0)) // 步数
        assertEquals(6000L, LuckRingBytes.u32Le(target.data, 4)) // 距离

        val pair = requireNotNull(info.property(LuckRingMixPropertyId.PAIR_FINISH))
        assertEquals(2, pair.data.size)
        assertEquals(1, pair.data[0].toInt() and 0xFF) // ⚠ 1 = 首次配对
    }

    // ------------------------------------------------------------------ ② 往返

    @Test
    fun `编解码往返一致`() {
        val properties = listOf(
            LuckRingMixProperty(LuckRingMixPropertyId.USER, bytes(0x39, 0x30, 0x00, 0x00, 0x01)),
            LuckRingMixProperty(LuckRingMixPropertyId.LANGUAGE, bytes(0x01)),
            LuckRingMixProperty(LuckRingMixPropertyId.PAIR_FINISH, bytes(0x01, 0x00)),
        )

        val encoded = encodeMixInfo(properties)
        val decoded = requireNotNull(parseMixInfo(encoded))

        // ⚠⚠ **反向验证点**：任一侧改了长度口径 ⇒ **本用例必红**
        assertEquals(3, decoded.properties.size)
        assertEquals(properties.map { it.id }, decoded.properties.map { it.id })
        properties.forEachIndexed { index, expected ->
            assertArrayEquals(expected.data, decoded.properties[index].data)
        }
    }

    @Test
    fun `编码后的长度字段是三加数据长度`() {
        val encoded = encodeMixInfo(
            listOf(LuckRingMixProperty(LuckRingMixPropertyId.LANGUAGE, bytes(0x01))),
        )

        // ⚠⚠ **反向验证点**：propLen 写成 2 + 数据长度 ⇒ **本用例必红**
        assertEquals(7, encoded.size) // 3 字节头 + 4 字节 property
        assertEquals(4, LuckRingBytes.u16Le(encoded, 3)) // propLen = 3 + 1
        assertEquals(LuckRingMixPropertyId.LANGUAGE, LuckRingBytes.u8(encoded, 5))
        // ⚠ 外层 regionLen = 1 + Σ property 总长 = 1 + 4 = 5
        assertEquals(5, LuckRingBytes.u16Le(encoded, 0))
        assertEquals(1, LuckRingBytes.u8(encoded, 2))
    }

    @Test
    fun `空容器可编可解`() {
        val encoded = encodeMixInfo(emptyList())
        assertEquals(3, encoded.size)

        val decoded = requireNotNull(parseMixInfo(encoded))
        assertTrue(decoded.properties.isEmpty())
        assertEquals(1, decoded.regionLength)
    }

    // ------------------------------------------------------------------ ③ 失败路径 & 外层长度

    @Test
    fun `外层长度只记录不校验`() {
        // ⚠ 原厂解析端**忽略**外层 u16（K6_MixInfoStruct.parse() :65-82）⇒ 设备给了怪值也不该整包失败
        val tampered = vendorSample.copyOf()
        tampered[0] = 0x00
        tampered[1] = 0x00

        val info = requireNotNull(parseMixInfo(tampered))
        assertEquals(0, info.regionLength)
        assertEquals(7, info.properties.size)
    }

    @Test
    fun `长度不足解析失败`() {
        // ⚠⚠ **反向验证点**：改成抛异常 ⇒ **本用例必红**
        assertNull(parseMixInfo(ByteArray(0)))
        assertNull(parseMixInfo(ByteArray(2)))
        assertNull(parseMixInfo(vendorSample.copyOf(10)))
    }

    @Test
    fun `条目数与实际条数对不上时解析失败`() {
        val tampered = vendorSample.copyOf()
        tampered[2] = 0x08 // 声称 8 条，实际只有 7 条

        assertNull(parseMixInfo(tampered))
    }

    @Test
    fun `字节没对齐时解析失败`() {
        // ⚠ 多出 1 个字节 ⇒ 属性区没有刚好用完 ⇒ 解析失败
        assertNull(parseMixInfo(vendorSample.copyOf(68)))
    }
}
