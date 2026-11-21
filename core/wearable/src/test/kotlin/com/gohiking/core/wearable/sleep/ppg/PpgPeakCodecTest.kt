package com.gohiking.core.wearable.sleep.ppg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **两段 u16 增量 codec** 的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **普通步 = 累加** | 改成乘法 ⇒ 红 |
 * | 2 | **Codec-A 转义 = 绝对赋值**（幅度**可以变小**） | 改成相对 ⇒ 红 |
 * | 3 | **Codec-B 转义 = 相对累加**（时刻**只增**） | 改成绝对 ⇒ 红 |
 * | 4 | **初值是否输出**：A 输出、B 不输出 | 两者都输出 ⇒ 红 |
 * | 5 | **步进偏移**：普通步 +1、转义步 +3 | 写成 +2 ⇒ 红 |
 * | 6 | **原始段 = 直接读 u16** | 走增量 ⇒ 红 |
 * | 7 | **字节不够 ⇒ 失败**（不越界、不抛异常） | 越界读 ⇒ 红 |
 */
class PpgPeakCodecTest {

    /**
     * **按 Int 给字节**（⚠ `byteArrayOf` 的字面量必须落在 Byte 范围 ⇒ ⇒ 统一走这里）。
     *
     * ⚠ 只取低 8 位 ⇒ ⇒ **u16 必须按小端拆成两个字节**（见 [leU16]）。
     */
    private fun bytesOf(vararg values: Int): ByteArray {
        require(values.all { it in 0..255 }) { "字节必须在 0..255（u16 请按小端拆开）" }
        return ByteArray(values.size) { values[it].toByte() }
    }

    /** **小端 u16 ⇒ 两个字节**（⚠ `500` = `F4 01`，**不是** `F4 00`）。 */
    private fun leU16(value: Int): IntArray =
        intArrayOf(value and 0xFF, (value shr 8) and 0xFF)

    // ------------------------------------------------------------------ ① 普通步

    @Test
    fun `幅度段的普通步按累加解码`() {
        // ⚠ 初值 100（2 字节）⇒ 再 +5 ⇒ 再 +7
        val bytes = bytesOf(100, 0, 5, 7)

        val decoded = PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 3)

        assertNotNull(decoded)
        assertEquals(listOf(100, 105, 112), requireNotNull(decoded).values)
        // ⚠ 消耗 = 2（初值）+ 1 + 1 = 4
        assertEquals(4, decoded.consumedBytes)
        assertTrue(decoded.initialValueIncluded)
    }

    @Test
    fun `时刻段的普通步按累加解码但初值不输出`() {
        // ⚠ 基准 100（2 字节，**不输出**）⇒ 第一个增量 5 ⇒ 第二个增量 7
        val bytes = bytesOf(100, 0, 5, 7)

        val decoded = PpgPeakCodec.decodePeakTimeSegment(bytes, 0, 2)

        assertNotNull(decoded)
        // ⚠ Codec-B：第一个值 = 初值 + 第一个增量 = 105
        assertEquals(listOf(105, 112), requireNotNull(decoded).values)
        // ⚠ Codec-B 多走一步 ⇒ 消耗 = 2 + 1 + 1 = 4
        assertEquals(4, decoded.consumedBytes)
        assertTrue(!decoded.initialValueIncluded)
    }

    // ------------------------------------------------------------------ ② 转义

    @Test
    fun `幅度段的绝对转义可以直接变小`() {
        // ⚠ 初值 500（2 字节 = `F4 01`）⇒ 转义 ⇒ 绝对值 10 ⇒ **幅度下降**
        val bytes = bytesOf(*leU16(500), 0xFF, 10, 0)

        val decoded = PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 2)

        assertNotNull(decoded)
        assertEquals(listOf(500, 10), requireNotNull(decoded).values)
        // ⚠ 转义步 = 3 字节 ⇒ 消耗 = 2 + 3 = 5
        assertEquals(5, decoded.consumedBytes)
    }

    @Test
    fun `时刻段的相对转义只会变大`() {
        // ⚠ 基准 100 ⇒ 转义 ⇒ 相对 +50 ⇒ 150（**不是** 50）
        val bytes = bytesOf(*leU16(100), 0xFF, 50, 0)

        val decoded = PpgPeakCodec.decodePeakTimeSegment(bytes, 0, 1)

        assertNotNull(decoded)
        assertEquals(listOf(150), requireNotNull(decoded).values)
        assertEquals(5, decoded.consumedBytes)
    }

    @Test
    fun `两个codec对同一串字节给出不同的值`() {
        // ⚠ 同一串字节：Codec-A 当「绝对」解、Codec-B 当「相对」解
        val bytes = bytesOf(*leU16(100), 0xFF, 50, 0)

        val absolute = PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 2)
        val relative = PpgPeakCodec.decodePeakTimeSegment(bytes, 0, 1)

        assertEquals(listOf(100, 50), requireNotNull(absolute).values)
        assertEquals(listOf(150), requireNotNull(relative).values)
    }

    // ------------------------------------------------------------------ ③ 初值差异

    @Test
    fun `初值是否输出在解码结果里标出来`() {
        val bytes = byteArrayOf(7, 0, 1)

        val amplitude = requireNotNull(PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 2))
        val peakTime = requireNotNull(PpgPeakCodec.decodePeakTimeSegment(bytes, 0, 1))

        // ⚠⚠ **这就是那个坑**：幅度段的初值**输出**，时刻段的初值**不输出**
        assertTrue(amplitude.initialValueIncluded)
        assertTrue(!peakTime.initialValueIncluded)
        assertEquals(7, amplitude.values[0])
        assertEquals(8, peakTime.values[0])
    }

    // ------------------------------------------------------------------ ④ 步进

    @Test
    fun `步进偏移正确普通步一个字节转义步三个字节`() {
        // ⚠ 三个值：初值 + 普通步 + 转义步 ⇒ 消耗 = 2 + 1 + 3 = 6
        val bytes = bytesOf(*leU16(10), 5, 0xFF, 20, 0)

        val decoded = PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 3)

        assertNotNull(decoded)
        assertEquals(listOf(10, 15, 20), requireNotNull(decoded).values)
        assertEquals(6, decoded.consumedBytes)
    }

    @Test
    fun `从非零偏移开始解也能对上`() {
        // ⚠ 前面放 3 个无关字节 ⇒ 解码必须从 offset=3 开始
        val bytes = bytesOf(0xAA, 0xBB, 0xCC, *leU16(100), 5)

        val decoded = PpgPeakCodec.decodeAmplitudeSegment(bytes, 3, 2)

        assertNotNull(decoded)
        assertEquals(listOf(100, 105), requireNotNull(decoded).values)
        assertEquals(3, decoded.consumedBytes)
    }

    // ------------------------------------------------------------------ ⑤ 原始段

    @Test
    fun `原始段直接按小端u16读`() {
        val bytes = bytesOf(0x34, 0x12, 0xFF, 0xFF)

        val decoded = PpgPeakCodec.decodeRawSegment(bytes, 0, 2)

        assertNotNull(decoded)
        assertEquals(listOf(0x1234, 0xFFFF), requireNotNull(decoded).values)
        assertEquals(4, decoded.consumedBytes)
    }

    // ------------------------------------------------------------------ ⑥ 失败

    @Test
    fun `字节不够时返回失败而不是越界读`() {
        // ⚠ 只要 2 个值，但只给了 1 步 ⇒ 解不出来
        val bytes = bytesOf(*leU16(100), 5)

        assertNull(PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 3))
        assertNull(PpgPeakCodec.decodePeakTimeSegment(bytes, 0, 3))
    }

    @Test
    fun `转义字节被截断时返回失败`() {
        // ⚠ 0xFF 后面只有 1 个字节 ⇒ 转义步读不满 3 字节
        val bytes = bytesOf(*leU16(100), 0xFF, 5)

        assertNull(PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 2))
    }

    @Test
    fun `count为零或负数时返回失败`() {
        val bytes = bytesOf(*leU16(100), 5)

        assertNull(PpgPeakCodec.decodeAmplitudeSegment(bytes, 0, 0))
        assertNull(PpgPeakCodec.decodePeakTimeSegment(bytes, 0, 0))
        assertNull(PpgPeakCodec.decodeRawSegment(bytes, 0, 0))
    }

    @Test
    fun `偏移越界时返回失败`() {
        val bytes = bytesOf(*leU16(100), 5)

        assertNull(PpgPeakCodec.decodeAmplitudeSegment(bytes, -1, 2))
        assertNull(PpgPeakCodec.decodeAmplitudeSegment(bytes, 10, 2))
        assertNull(PpgPeakCodec.decodeRawSegment(bytes, 2, 2))
    }

    // ------------------------------------------------------------------ ⑦ 往返自洽

    @Test
    fun `幅度段往返自洽`() {
        val values = listOf(100, 105, 112, 90, 65535, 3)

        val encoded = PpgTestVectors.encodeAmplitudeSegment(values)
        val decoded = PpgPeakCodec.decodeAmplitudeSegment(encoded, 0, values.size)

        assertNotNull(decoded)
        assertEquals(values, requireNotNull(decoded).values)
    }

    @Test
    fun `时刻段往返自洽`() {
        val values = listOf(10, 25, 40, 999, 1000)

        val encoded = PpgTestVectors.encodePeakTimeSegment(values)
        val decoded = PpgPeakCodec.decodePeakTimeSegment(encoded, 0, values.size)

        assertNotNull(decoded)
        assertEquals(values, requireNotNull(decoded).values)
    }
}
