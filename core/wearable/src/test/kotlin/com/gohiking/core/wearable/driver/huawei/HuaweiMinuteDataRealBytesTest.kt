package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiMinuteData] —— **真机字节夹具**（2026-11-19 真机日志 `caplog14.txt`）。
 *
 * ## 这组夹具要钉死什么
 *
 * 2026-11-19 所有者反馈：「**心率和血氧的数据应该还是不对的，还是从 0 点开始，
 * 实际上 0 点我没戴手表**」⇒ 怀疑「**血氧被当成心率读了**」。
 *
 * ⚠ **取证结论：协议层没有错位**（详见下面的逐字节复算）：
 *
 * 1. 库里 11-19 00:00~01:00 的读数与**真机原始字节**逐条对得上
 *    （详见 [00 点到 1 点这十分钟的读数与真机字节逐条一致]）。
 * 2. 华为官方 App 的反编译实现（`meb.java` / `mdi.java`）用的**位长表、位序、取值顺序**
 *    与本类**完全一致** ⇒ 本类的解析结果 ≡ 官方 App 的解析结果。
 * 3. 「95 / 93」那两个字节**确实落在心率槽位**（mask1 的 `0x40`），
 *    **不是**血氧槽位（mask2 的 `0x01`）被错读 ⇒ **不是错位，是表侧原始读数**。
 *
 * ⚠ **所以这些夹具的作用是「防止后来人凭感觉改位长表」** —— 位长一旦错一个字节，
 * 后面所有值全错，而且**错位后的值域会非常像血氧**（血氧 88~98 vs 心率 55~110），
 * 肉眼很难发现 ⇒ 用真机字节把每一步钉死。
 *
 * ## 字节出处（**不是手抄**，逐字节来自真机日志）
 *
 * - `MINUTE_BLOCK_160_RX` ⇒ `caplog14.txt` **第 274 行**
 *   （`wearable.huawei.fetch block=160 raw=…`，同帧解密明文 `plainLen=441` 逐字节一致 ⇒ 未截断）
 * - `MINUTE_BLOCK_161_RX` ⇒ `caplog14.txt` **第 268 行**
 *   （同帧解密明文 `plainLen=403` 逐字节一致 ⇒ 未截断）
 *
 * ## 手工逐字节复算（block 160，块起始 = 2026-11-18 23:50，offset 10 = 11-19 00:00）
 *
 * ```
 * 分钟条目 = 84 <len> 05 <offset> 06 <len> <原始字节>
 * 原始字节 = [mask1] [mask2?] [值…]
 *   mask1 = 0xC0 → 0x40 置位 ⇒ **心率（1 字节）**；0x80 置位 ⇒ 紧随一个 mask2
 *   mask2 = 0x03 → 0x01 ⇒ **血氧（1 字节）**；0x02 ⇒ **静息心率（1 字节）**
 *   取值顺序 = mask1 的位升序（0x01→0x40），再 mask2 的位升序（0x01→0x80）
 * ```
 *
 * | 时刻 | 原始字节 | mask1 | mask2 | 心率 | 血氧 | 静息心率 |
 * |---|---|---|---|---|---|---|
 * | 23:55 | `c0 02 3a 00` | 0xC0 | 0x02 | **58** | – | 0 |
 * | 00:04 | `c0 03 44 60 00` | 0xC0 | 0x03 | **68** | **96** | 0 |
 * | 00:08 | `c0 02 5f 00` | 0xC0 | 0x02 | **95** | – | 0 |
 * | 00:09 | `c0 02 5f 00` | 0xC0 | 0x02 | **95** | – | 0 |
 * | 00:14 | `c0 02 5f 00` | 0xC0 | 0x02 | **95** | – | 0 |
 * | 00:18 | `c0 02 49 00` | 0xC0 | 0x02 | **73** | – | 0 |
 * | 00:19 | `c0 02 51 00` | 0xC0 | 0x02 | **81** | – | 0 |
 * | 00:24 | `c0 02 58 00` | 0xC0 | 0x02 | **88** | – | 0 |
 * | 00:29 | `c0 02 56 00` | 0xC0 | 0x02 | **86** | – | 0 |
 * | 00:34 | `c0 03 5d 60 00` | 0xC0 | 0x03 | **93** | **96** | 0 |
 * | 00:38 | `c0 02 5f 00` | 0xC0 | 0x02 | **95** | – | 0 |
 *
 * ⚠ **「95 的分钟」与「血氧 96 的分钟」的 mask 只差 mask2 的 `0x01` 位**（有没有血氧），
 * 心率槽位（mask1 `0x40`）**在两种分钟里都在同一位置** ⇒
 * **95 就是表侧放在心率槽位里的值**（不是血氧串位）。
 */
class HuaweiMinuteDataRealBytesTest {

    /** 11-19 00:00（本地 UTC+8）的 Unix 毫秒。 */
    private val midnight110 = 1795017600000L

    // ------------------------------------------------------------------ ① 块 160（23:50 ~ 00:37）

    @Test
    fun `块 160 解析出 48 个分钟且时间逐分钟递增`() {
        val records = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_160_RX))

        assertEquals(48, records.size)
        // 块起始 = 2026-11-18 23:50
        assertEquals(1795017000000L, records.first().timeMs)
        assertEquals(midnight110, records[10].timeMs) // offset 10 = 00:00
        assertTrue(records.zipWithNext().all { (a, b) -> a.timeMs < b.timeMs })
    }

    @Test
    fun `块 160 的 00 点那一分钟是空分钟`() {
        val records = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_160_RX))
        val at0000 = records.first { it.timeMs == midnight110 }

        // 原始字节 = 00 ⇒ mask1 = 0x00 ⇒ 该分钟**任何量都没有测**
        assertNull(at0000.heartRateBpm)
        assertNull(at0000.spo2Percent)
        assertNull(at0000.restingHeartRateBpm)
        assertNull(at0000.stepCount)
        assertNull(at0000.calories)
        assertNull(at0000.distance)
    }

    @Test
    fun `00 点 04 分的分钟逐字节复算`() {
        // 原始字节 = c0 03 44 60 00
        //   mask1 = 0xC0 ⇒ 0x40 心率（1B）+ 0x80 有 mask2
        //   mask2 = 0x03 ⇒ 0x01 血氧（1B）+ 0x02 静息心率（1B）
        //   取值顺序 = mask1 在前、mask2 在后 ⇒ 心率 = 0x44 = 68，血氧 = 0x60 = 96
        val records = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_160_RX))
        val at0004 = records.first { it.timeMs == midnight110 + 4 * 60_000L }

        assertEquals(68, at0004.heartRateBpm)
        assertEquals(96, at0004.spo2Percent)
        assertEquals(0, at0004.restingHeartRateBpm)
    }

    @Test
    fun `00 点 08 分的 95 落在心率槽位不是血氧槽位`() {
        // 原始字节 = c0 02 5f 00
        //   mask2 = 0x02 ⇒ **没有血氧位（0x01 未置位）** ⇒ 这一分钟**根本没有血氧**
        //   ⇒ 心率槽位（mask1 的 0x40）里放的就是 0x5f = 95
        val records = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_160_RX))
        val at0008 = records.first { it.timeMs == midnight110 + 8 * 60_000L }

        assertEquals(95, at0008.heartRateBpm)
        // ⚠ 没有血氧位 ⇒ 血氧必须是 null（**不能**把 95 当成血氧）
        assertNull(at0008.spo2Percent)
        assertEquals(0, at0008.restingHeartRateBpm)
    }

    @Test
    fun `块 160 里所有有数据的分钟都被逐分钟钉死`() {
        val records = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_160_RX))
        val byOffset = records.associateBy { it.timeMs }

        // 块起始 = 23:50 ⇒ 相对块的分钟序号
        val expected = listOf(
            5 to (58 to null),   // 23:55
            6 to (68 to null),   // 23:56
            7 to (66 to null),   // 23:57
            8 to (61 to null),   // 23:58
            14 to (68 to 96),    // 00:04
            18 to (95 to null),  // 00:08
            19 to (95 to null),  // 00:09
            24 to (95 to null),  // 00:14
            28 to (73 to null),  // 00:18
            29 to (81 to null),  // 00:19
            34 to (88 to null),  // 00:24
            39 to (86 to null),  // 00:29
            44 to (93 to 96),    // 00:34
        )

        for ((offset, pair) in expected) {
            val record = byOffset[1795017000000L + offset * 60_000L]
            assertTrue("缺少 offset=$offset 的分钟", record != null)
            assertEquals("offset=$offset 的心率", pair.first, requireNotNull(record).heartRateBpm)
            assertEquals("offset=$offset 的血氧", pair.second, record.spo2Percent)
        }
    }

    // ------------------------------------------------------------------ ② 块 161（00:38 ~ 01:25）

    @Test
    fun `块 161 的 00 点 38 分是心率 95`() {
        val records = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_161_RX))

        assertEquals(48, records.size)
        assertEquals(1795019880000L, records.first().timeMs) // 2026-11-19 00:38

        val at0038 = records.first { it.timeMs == 1795019880000L }
        assertEquals(95, at0038.heartRateBpm)
        assertNull(at0038.spo2Percent)

        // ⚠ 00:38 之后**整整 47 分钟都是空分钟** ⇒ 表侧从 00:39 起就没有再报任何测量
        assertTrue(records.filter { it.timeMs > 1795019880000L }.all { it.heartRateBpm == null })
    }

    // ------------------------------------------------------------------ ③ 与库里读数逐条对上

    @Test
    fun `00 点到 1 点这十分钟的读数与真机字节逐条一致`() {
        val records = parseBothBlocks()

        // 窗口 A = 11-19 00:00 ~ 00:30（库里 value=85.125 min=68 max=95 n=8）
        val heartA = records
            .filter { it.timeMs in midnight110 until midnight110 + 30 * 60_000L }
            .mapNotNull { it.heartRateBpm }
        assertEquals(listOf(68, 95, 95, 95, 73, 81, 88, 86), heartA)
        assertEquals(8, heartA.size)
        assertEquals(68, heartA.min())
        assertEquals(95, heartA.max())
        assertEquals(85.125, heartA.average(), 1e-9)

        // 窗口 B = 11-19 00:30 ~ 01:00（库里 value=94.0 min=93 max=95 n=2）
        val heartB = records
            .filter { it.timeMs in midnight110 + 30 * 60_000L until midnight110 + 60 * 60_000L }
            .mapNotNull { it.heartRateBpm }
        assertEquals(listOf(93, 95), heartB)
        assertEquals(2, heartB.size)
        assertEquals(93, heartB.min())
        assertEquals(95, heartB.max())
        assertEquals(94.0, heartB.average(), 1e-9)

        // 血氧：00:04 与 00:34 各一次 96（库里两个窗口各 n=1、value=96）
        val spo2 = records
            .filter { it.timeMs in midnight110 until midnight110 + 60 * 60_000L }
            .mapNotNull { it.spo2Percent }
        assertEquals(listOf(96, 96), spo2)
    }

    @Test
    fun `血氧字节在原始字节里的位置是第三个字节而不是心率槽位`() {
        // 00:04 的原始字节 = c0 03 44 60 00
        //   [0] = mask1 = 0xC0
        //   [1] = mask2 = 0x03
        //   [2] = 心率   = 0x44 = 68
        //   [3] = 血氧   = 0x60 = 96
        //   [4] = 静息心率 = 0x00
        val raw = HuaweiCaptureVectors.hex("c003446000")

        assertEquals(0xC0, raw[0].toInt() and 0xFF)
        assertEquals(0x03, raw[1].toInt() and 0xFF)
        assertEquals(0x44, raw[2].toInt() and 0xFF) // 心率槽位 ⇒ 68
        assertEquals(0x60, raw[3].toInt() and 0xFF) // 血氧槽位 ⇒ 96

        val record = requireNotNull(HuaweiMinuteData.parseMinute(raw))
        assertEquals(0x44, record.heartRateBpm)
        assertEquals(0x60, record.spo2Percent)
    }

    // ------------------------------------------------------------------ 辅助

    /** 两块真机块合起来的分钟列表（按时间升序）。 */
    private fun parseBothBlocks(): List<HuaweiMinuteRecord> {
        val a = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_160_RX))
        val b = HuaweiMinuteData.parseBlock(HuaweiCaptureVectors.hex(HuaweiCaptureVectors.MINUTE_BLOCK_161_RX))
        return (a + b).sortedBy { it.timeMs }
    }
}
