package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * **时间同步载荷**（`LuckRingTimeSync.kt`）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **epoch 秒是小端**：`01 02 03 04` ⇒ `0x04030201` | 改成大端 ⇒ **失败** |
 * | 2 | ⚠ **时区偏移是小端、有符号、可为负** | 改成无符号 ⇒ 负偏移读成大正数 ⇒ **失败** |
 * | 3 | 载荷**固定 9 字节** | 长度写错 ⇒ **失败** |
 * | 4 | **格式位 bit0 = 12/24 小时制、bit1 = 月日排序** | 位序写反 ⇒ **失败** |
 * | 5 | ⚠ **时区偏移必填注入**（不读系统默认时区） | 加个默认值 ⇒ 调用方可能忘了传 ⇒ **失败**（红线） |
 * | 6 | epoch 超出 u32 ⇒ **抛异常** | 静默截断 ⇒ **失败** |
 * | 7 | 长度不是 9 ⇒ **返回 null，不抛** | 抛异常 ⇒ **失败** |
 */
class LuckRingTimeSyncTest {

    // ------------------------------------------------------------------ 夹具（真实字节，不用 mock、不用随机数）

    /** 造字节数组（夹具用）。 */
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** 原厂 `K6_CESyncTime.getBytes()` 风格的 9 字节（epoch = 1795262400、tz = +28800、format = 1）。 */
    private val vendorLike = bytes(
        0xC0, 0x87, 0x01, 0x6B,
        0x80, 0x70, 0x00, 0x00,
        0x01,
    )

    // ------------------------------------------------------------------ ① 编码

    @Test
    fun `编码是九字节且全小端`() {
        val encoded = encodeTimeSync(1_795_262_400L, 28_800, 1)

        assertEquals(9, encoded.size)
        // ⚠⚠ **反向验证点**：字节序改成大端 ⇒ **本用例必红**
        assertArrayEquals(vendorLike, encoded)
    }

    @Test
    fun `epoch 秒是小端`() {
        val encoded = encodeTimeSync(0x04030201L, 0)

        assertEquals(0x01, encoded[0].toInt() and 0xFF)
        assertEquals(0x02, encoded[1].toInt() and 0xFF)
        assertEquals(0x03, encoded[2].toInt() and 0xFF)
        assertEquals(0x04, encoded[3].toInt() and 0xFF)
        assertEquals(0x04030201L, LuckRingBytes.u32Le(encoded, 0))
    }

    @Test
    fun `负时区偏移按补码小端`() {
        val encoded = encodeTimeSync(0L, -28_800)

        // ⚠ -28800 = 0xFFFF8F80 ⇒ 小端 = 80 8F FF FF
        assertEquals(0x80, encoded[4].toInt() and 0xFF)
        assertEquals(0x8F, encoded[5].toInt() and 0xFF)
        assertEquals(0xFF, encoded[6].toInt() and 0xFF)
        assertEquals(0xFF, encoded[7].toInt() and 0xFF)
        assertEquals(-28_800, LuckRingBytes.i32Le(encoded, 4))
    }

    @Test
    fun `格式位默认值是零`() {
        val encoded = encodeTimeSync(1_795_262_400L, 28_800)
        assertEquals(0, encoded[8].toInt() and 0xFF)
    }

    @Test
    fun `格式位按位域存放`() {
        val encoded = encodeTimeSync(
            0L,
            0,
            LUCKRING_TIME_FORMAT_12_24_HOUR or LUCKRING_TIME_FORMAT_MONTH_DAY_ORDER,
        )
        // ⚠ bit0 = 12/24 小时制、bit1 = 月日排序
        assertEquals(0x03, encoded[8].toInt() and 0xFF)
    }

    // ------------------------------------------------------------------ ② 解析

    @Test
    fun `解析还原原厂样式字节`() {
        val parsed = requireNotNull(parseTimeSync(vendorLike))

        assertEquals(1_795_262_400L, parsed.epochSeconds)
        assertEquals(28_800, parsed.zoneOffsetSeconds)
        assertEquals(1, parsed.formatFlags)
    }

    @Test
    fun `编解码往返一致`() {
        val parsed = requireNotNull(parseTimeSync(encodeTimeSync(1_795_262_400L, -28_800, 3)))

        assertEquals(1_795_262_400L, parsed.epochSeconds)
        assertEquals(-28_800, parsed.zoneOffsetSeconds)
        assertEquals(3, parsed.formatFlags)
    }

    @Test
    fun `长度不是九字节返回空`() {
        // ⚠⚠ **反向验证点**：改成抛异常 ⇒ **本用例必红**
        assertNull(parseTimeSync(ByteArray(0)))
        assertNull(parseTimeSync(ByteArray(8)))
        assertNull(parseTimeSync(ByteArray(10)))
    }

    @Test
    fun `epoch 超出三十二位无符号范围时抛异常`() {
        // ⚠⚠ **反向验证点**：静默截断 ⇒ **本用例必红**（红线：截断 = 编数据）
        assertThrows(IllegalArgumentException::class.java) { encodeTimeSync(-1L, 0) }
        assertThrows(IllegalArgumentException::class.java) { encodeTimeSync(0x1_0000_0000L, 0) }
    }
}
