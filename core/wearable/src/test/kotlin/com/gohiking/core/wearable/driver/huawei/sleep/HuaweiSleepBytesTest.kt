package com.gohiking.core.wearable.driver.huawei.sleep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * [HuaweiSleepBytes] —— **睡眠原始文件的字节读取**的单元测试（**纯 JVM**）。
 *
 * ## ⚠⚠ 为什么必须有这一份（审查修复：STD-1-05）
 *
 * `HuaweiSleepBytes.kt` 的类 KDoc 自己写着：
 *
 * > ⇒ **单测里用哨兵值 `0x01020304` 钉死字节序**（读成大端 ⇒ 测试必失败）。
 *
 * ⚠⚠ 但**全仓没有这个测试** ⇒ ⇒ 那句 KDoc 一直是**空头支票**。
 * ⇒ ⇒ 本文件把它兑现：**哨兵 `0x01020304`**（大端 / 小端读出来的值**不同**
 * ⇒ ⇒ 字节序一旦被改错 ⇒ 这里立刻红）。
 *
 * ## ⭐ 为什么「小端」是硬约束（不是「习惯」）
 *
 * - 官方 `libDetailSleepJni.so` 的解析器对 `sleep_state.bin` / `sleep_data.bin`
 *   里的 32 位时间戳是按**小端**读的（`memcpy(&m_startTime, content+off, 4)`）；
 * - 取证报告 `SLEEP-FORMAT.md` §6.1 / §6.2 的判据第 2 条明确写着
 *   「第 0/4 字节按 **u32 LE** 解出的是 ≈1.7e9」；
 * - ⇒ ⇒ **读成大端 ⇒ 时间戳变成天文数字 ⇒ 每一夜都解析不出来**。
 */
class HuaweiSleepBytesTest {

    /**
     * **哨兵值**（大端 / 小端读出来**不同** ⇒ 字节序被改错就会红）。
     *
     * ⚠ `0x01020304` 的字节是 `04 03 02 01`（小端）⇒ 读出来必须是 `0x01020304`。
     */
    private val sentinelBytes: ByteArray = byteArrayOf(0x04, 0x03, 0x02, 0x01)

    // ------------------------------------------------------------------ ① u32 小端

    @Test
    fun `u32 小端 哨兵值读出 0x01020304`() {
        // ⚠⚠ **钉死字节序**：小端 ⇒ `0x01020304`；大端 ⇒ `0x04030201`
        assertEquals(0x01020304L, readUInt32LittleEndian(sentinelBytes, 0))
    }

    @Test
    fun `u32 小端 读成大端就会红`() {
        // ⚠⚠ **反向验证点**：把实现改成大端 ⇒ 上面那条必红 ⇒ 这里把「会红」写死
        val asBigEndian = ((sentinelBytes[0].toLong() and 0xFF) shl 24) or
            ((sentinelBytes[1].toLong() and 0xFF) shl 16) or
            ((sentinelBytes[2].toLong() and 0xFF) shl 8) or
            (sentinelBytes[3].toLong() and 0xFF)

        assertEquals(0x04030201L, asBigEndian)
        assertNotEquals(
            "小端与大端读出来的值必须不同（否则哨兵钉不住字节序）",
            readUInt32LittleEndian(sentinelBytes, 0),
            asBigEndian,
        )
    }

    @Test
    fun `u32 小端 偏移量生效`() {
        // ⚠ 前缀是干扰字节 ⇒ 偏移错了就会读出别的值
        val bytes = byteArrayOf(0xAA.toByte(), 0xBB.toByte()) + sentinelBytes

        assertEquals(0x01020304L, readUInt32LittleEndian(bytes, 2))
    }

    @Test
    fun `u32 小端 能装下整个 u32 值域`() {
        // ⚠ 返回类型是 `Long` ⇒ u32 全域 `0..4294967295` 都装得下（**不是 Int 的坑**）
        assertEquals(0xFFFFFFFFL, readUInt32LittleEndian(byteArrayOf(-1, -1, -1, -1), 0))
        assertEquals(0L, readUInt32LittleEndian(byteArrayOf(0, 0, 0, 0), 0))
        assertEquals(1L, readUInt32LittleEndian(byteArrayOf(1, 0, 0, 0), 0))
    }

    @Test
    fun `u32 小端 官方文件里那个时间戳量级`() {
        // ⚠ 取证报告的判据：「第 0/4 字节按 **u32 LE** 解出的是 ≈1.7e9」
        //   ⇒ ⇒ 这条把「字节序」与「真机文件的量级」绑在一起
        val unixSeconds = 1_795_101_000L
        val bytes = byteArrayOf(
            (unixSeconds and 0xFF).toByte(),
            ((unixSeconds shr 8) and 0xFF).toByte(),
            ((unixSeconds shr 16) and 0xFF).toByte(),
            ((unixSeconds shr 24) and 0xFF).toByte(),
        )

        assertEquals(unixSeconds, readUInt32LittleEndian(bytes, 0))
    }

    // ------------------------------------------------------------------ ② u16 小端

    @Test
    fun `u16 小端 哨兵值读出 0x0102`() {
        // ⚠⚠ 同样用哨兵钉死字节序：`02 01` ⇒ 小端读出 `0x0102`、大端读出 `0x0201`
        assertEquals(0x0102, readUInt16LittleEndian(byteArrayOf(0x02, 0x01), 0))
    }

    @Test
    fun `u16 小端 读成大端就会红`() {
        val asBigEndian = ((sentinelBytes[0].toInt() and 0xFF) shl 8) or
            (sentinelBytes[1].toInt() and 0xFF)

        assertEquals(0x0403, asBigEndian)
        assertNotEquals(
            "小端与大端读出来的值必须不同（否则哨兵钉不住字节序）",
            readUInt16LittleEndian(sentinelBytes, 0),
            asBigEndian,
        )
    }

    @Test
    fun `u16 小端 偏移量生效且覆盖整个值域`() {
        val bytes = byteArrayOf(0x11, 0x22, 0x02, 0x01)

        assertEquals(0x0102, readUInt16LittleEndian(bytes, 2))
        assertEquals(0xFFFF, readUInt16LittleEndian(byteArrayOf(-1, -1), 0))
        assertEquals(0, readUInt16LittleEndian(byteArrayOf(0, 0), 0))
    }
}
