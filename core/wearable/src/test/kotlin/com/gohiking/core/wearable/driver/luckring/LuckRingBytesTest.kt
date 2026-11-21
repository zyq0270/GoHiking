package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * **小端字节读写**（[LuckRingBytes]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **多字节整数一律小端**（`01 02 03 04` ⇒ `0x04030201`） | 改成大端 ⇒ **失败** |
 * | 2 | 无符号字节读出 **0..255**（`0xFF` ⇒ 255，不是 -1） | 改成有符号 ⇒ **失败** |
 * | 3 | **i32 保留符号**（`FF FF FF FF` ⇒ -1） | 改成无符号 ⇒ **失败** |
 * | 4 | **越界一律抛异常**（⚠ **不返回 0 糊弄**） | 改成返回 0 ⇒ **失败**（红线：不编数据） |
 * | 5 | 写侧与读侧**互为逆运算** | 任一侧改字节序 ⇒ **失败** |
 */
class LuckRingBytesTest {

    @Test
    fun `无符号字节读出零到二百五十五`() {
        assertEquals(0, LuckRingBytes.u8(byteArrayOf(0x00), 0))
        assertEquals(1, LuckRingBytes.u8(byteArrayOf(0x01), 0))
        // ⚠⚠ 0xFF 在 Java 的 byte 里是 -1 ⇒ 必须按无符号读
        assertEquals(255, LuckRingBytes.u8(byteArrayOf(0xFF.toByte()), 0))
    }

    @Test
    fun `十六位是小端`() {
        // ⚠⚠ **反向验证点**：字节序改成大端 ⇒ 这里会变成 0x0102 ⇒ **本用例必红**
        assertEquals(0x0201, LuckRingBytes.u16Le(byteArrayOf(0x01, 0x02), 0))
        assertEquals(0xFFFF, LuckRingBytes.u16Le(byteArrayOf(0xFF.toByte(), 0xFF.toByte()), 0))
    }

    @Test
    fun `三十二位是小端`() {
        // ⚠⚠ **反向验证点**：`01 02 03 04` 必须解析成 `0x04030201`
        val bytes = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        assertEquals(0x04030201L, LuckRingBytes.u32Le(bytes, 0))
        assertEquals(0x04030201L, LuckRingBytes.u32Le(bytes, 0))
    }

    @Test
    fun `有符号三十二位保留符号`() {
        assertEquals(
            -1,
            LuckRingBytes.i32Le(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), 0),
        )
        assertEquals(1, LuckRingBytes.i32Le(byteArrayOf(0x01, 0x00, 0x00, 0x00), 0))
    }

    @Test
    fun `偏移量生效`() {
        val bytes = byteArrayOf(0xAA.toByte(), 0x01, 0x02, 0x03, 0x04)
        assertEquals(0x01, LuckRingBytes.u8(bytes, 1))
        assertEquals(0x0302, LuckRingBytes.u16Le(bytes, 2))
        assertEquals(0x04030201L, LuckRingBytes.u32Le(bytes, 1))
    }

    @Test
    fun `写十六位是小端`() {
        // ⚠⚠ **反向验证点**：字节序改成大端 ⇒ **本用例必红**
        assertArrayEquals(byteArrayOf(0x01, 0x02), LuckRingBytes.u16LeToBytes(0x0201))
    }

    @Test
    fun `写三十二位是小端`() {
        assertArrayEquals(
            byteArrayOf(0x01, 0x02, 0x03, 0x04),
            LuckRingBytes.u32LeToBytes(0x04030201L),
        )
    }

    @Test
    fun `写有符号三十二位是补码小端`() {
        // ⚠ -28800 = 0xFFFF8F80 ⇒ 小端 = 80 8F FF FF
        assertArrayEquals(
            byteArrayOf(0x80.toByte(), 0x8F.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            LuckRingBytes.i32LeToBytes(-28800),
        )
    }

    @Test
    fun `写读互为逆运算`() {
        val value = 0x04030201L
        assertEquals(value, LuckRingBytes.u32Le(LuckRingBytes.u32LeToBytes(value), 0))
        val signed = -28800
        assertEquals(signed, LuckRingBytes.i32Le(LuckRingBytes.i32LeToBytes(signed), 0))
        val unsigned = 0xBEEF
        assertEquals(unsigned, LuckRingBytes.u16Le(LuckRingBytes.u16LeToBytes(unsigned), 0))
    }

    @Test
    fun `越界读取抛异常而不是返回零`() {
        // ⚠⚠ **反向验证点**：改成返回 0 ⇒ **本用例必红**（红线：读不出来 ≠ 读到 0）
        val bytes = byteArrayOf(0x01, 0x02)
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u8(bytes, 2) }
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u16Le(bytes, 1) }
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u32Le(bytes, 0) }
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u8(bytes, -1) }
    }

    @Test
    fun `写入越界抛异常`() {
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u16LeToBytes(0x10000) }
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u16LeToBytes(-1) }
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u32LeToBytes(0x1_0000_0000L) }
        assertThrows(IllegalArgumentException::class.java) { LuckRingBytes.u32LeToBytes(-1L) }
    }

    @Test
    fun `切片是拷贝不受源数组影响`() {
        val source = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val slice = LuckRingBytes.slice(source, 1, 2)
        source[1] = 0x7F
        // ⚠ 切片必须是**拷贝** ⇒ 源数组改了也不影响它
        assertArrayEquals(byteArrayOf(0x02, 0x03), slice)
    }
}
