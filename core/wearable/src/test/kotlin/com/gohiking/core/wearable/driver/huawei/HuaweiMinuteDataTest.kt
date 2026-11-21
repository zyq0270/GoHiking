package com.gohiking.core.wearable.driver.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiMinuteData] —— **service `0x07`「分钟数据块」**的已知答案向量（KAT）。
 *
 * ## 两条官方向量（逐字节复算 ⇒ 锁死「位掩码 + 偏移」两处最易写错的地方）
 *
 * ```
 * minute0 = 4E 00 50 00 04 00 3C 48
 *   mask1 = 0x4E（0x02 步数 / 0x04 卡路里 / 0x08 距离 / 0x40 心率；**无 0x80 ⇒ 无 mask2**）
 *   ⇒ 步数 = 0x0050 = 80；卡路里 = 0x0004 = 4；距离 = 0x003C = 60；心率 = 0x48 = 72
 *
 * minute1 = CE 03 00 64 00 05 00 4B 50 62 3A
 *   mask1 = 0xCE（… / **0x80 ⇒ 紧随 mask2 = 0x03**）
 *   ⇒ 步数 = 100；卡路里 = 5；距离 = 75；心率 = 0x50 = 80；血氧 = 0x62 = 98；静息心率 = 0x3A = 58
 * ```
 *
 * ⚠ **未知字段的长度必须对**：mask1 的 `0x01` / `0x10` 是 **2 字节**、`0x20` 是 **1 字节**
 * ⇒ 长度错一个字节，后面所有值都会错位。
 */
class HuaweiMinuteDataTest {

    // ------------------------------------------------------------------ 官方向量

    /** 官方向量 0（**无 mask2**）。 */
    private val minute0 = hex("4E00500004003C48")

    /** 官方向量 1（**有 mask2**）。 */
    private val minute1 = hex("CE0300640005004B50623A")

    // ------------------------------------------------------------------ ① 两个官方向量逐字节复算

    @Test
    fun `官方向量 minute0 逐字段复算`() {
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(minute0))

        // mask1 = 0x4E：0x02 步数 → 0x04 卡路里 → 0x08 距离 → 0x40 心率
        assertEquals(80, record.stepCount)
        assertEquals(4, record.calories)
        assertEquals(60, record.distance)
        assertEquals(72, record.heartRateBpm)
        // ⚠ 没有 mask2 ⇒ 没有血氧、没有静息心率
        assertNull(record.spo2Percent)
        assertNull(record.restingHeartRateBpm)
    }

    @Test
    fun `官方向量 minute1 逐字段复算`() {
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(minute1))

        // mask1 = 0xCE：0x02 步数 → 0x04 卡路里 → 0x08 距离 → 0x40 心率（0x80 只表示「有 mask2」）
        assertEquals(100, record.stepCount)
        assertEquals(5, record.calories)
        assertEquals(75, record.distance)
        assertEquals(80, record.heartRateBpm)
        // mask2 = 0x03：0x01 血氧 → 0x02 静息心率
        assertEquals(98, record.spo2Percent)
        assertEquals(58, record.restingHeartRateBpm)
    }

    // ------------------------------------------------------------------ ② 哨兵 0xFF

    @Test
    fun `心率的哨兵 0xFF 是无测量而不是 255`() {
        // C0 = 0x40（心率）+ 0x80（有 mask2）；mask2 = 0x03（血氧 + 静息心率）
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("C003FF623A")))

        assertNull(record.heartRateBpm)
        assertEquals(98, record.spo2Percent)
        assertEquals(58, record.restingHeartRateBpm)
    }

    @Test
    fun `血氧与静息心率的哨兵 0xFF 是无测量`() {
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("C00348FF3A")))

        assertEquals(72, record.heartRateBpm)
        assertNull(record.spo2Percent)
        assertEquals(58, record.restingHeartRateBpm)
    }

    @Test
    fun `心跳为 0 是合法值不是无测量`() {
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("4000")))

        assertEquals(0, record.heartRateBpm)
    }

    // ------------------------------------------------------------------ ③ mask2 有无两条路径

    @Test
    fun `mask1 无 0x80 时没有 mask2`() {
        // 42 = 0x02（步数，2B）+ 0x40（心率，1B）⇒ 00 0A 是步数，48 是心率
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("42000A48")))

        assertEquals(10, record.stepCount)
        assertEquals(72, record.heartRateBpm)
        assertNull(record.spo2Percent)
        assertNull(record.restingHeartRateBpm)
    }

    @Test
    fun `mask1 有 0x80 时多一个 mask2 字节`() {
        // C2 = 0x02（步数，2B）+ 0x40（心率，1B）+ 0x80（有 mask2）；mask2 = 0x01（血氧）
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("C201000A4855")))

        assertEquals(10, record.stepCount)
        assertEquals(72, record.heartRateBpm)
        assertEquals(85, record.spo2Percent)
        assertNull(record.restingHeartRateBpm)
    }

    @Test
    fun `mask2 的未知位只占一个字节`() {
        // 80 = 只有 0x80（有 mask2）；mask2 = 0x04（未知，1 字节）⇒ 后面什么都没有
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("8004FF")))

        assertNull(record.heartRateBpm)
        assertNull(record.spo2Percent)
        assertNull(record.restingHeartRateBpm)
        assertNull(record.stepCount)
    }

    // ------------------------------------------------------------------ ④ 未知 bit 的长度

    @Test
    fun `mask1 的未知位 0x01 和 0x10 是两字节 0x20 是一字节`() {
        // 71 = 0x01（未知，2B）+ 0x10（未知，2B）+ 0x20（未知，1B）+ 0x40（心率，1B）
        //   ⇒ AA BB | CC DD | EE | 48
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("71AABBCCDDEE48")))

        assertEquals(72, record.heartRateBpm)
        assertNull(record.stepCount)
        assertNull(record.calories)
        assertNull(record.distance)
        assertNull(record.spo2Percent)
    }

    @Test
    fun `只有未知位时全部为无测量`() {
        // 11 = 0x01（未知，2B）+ 0x10（未知，2B）⇒ 4 个字节全部被吃掉
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("11AABBCCDD")))

        assertNull(record.heartRateBpm)
        assertNull(record.spo2Percent)
        assertNull(record.restingHeartRateBpm)
        assertNull(record.stepCount)
        assertNull(record.calories)
        assertNull(record.distance)
    }

    @Test
    fun `未知位在已知位之前时偏移不偏`() {
        // 50 = 0x10（未知，2B）+ 0x40（心率，1B）⇒ AA BB 是未知，心率是 48
        val record = assertNotNullRecord(HuaweiMinuteData.parseMinute(hex("50AABB48")))

        assertEquals(72, record.heartRateBpm)
    }

    // ------------------------------------------------------------------ ⑤ 块结构

    @Test
    fun `块结构解析出两个分钟且时间是块起始加偏移`() {
        val payload = buildBlock(
            blockNumber = 7,
            blockStartSeconds = 1727040000L,
            minutes = listOf(0 to minute0, 1 to minute1),
        )

        val records = HuaweiMinuteData.parseBlock(payload)

        assertEquals(2, records.size)

        // ⚠ 偏移是**分钟序号**（反编译 `meb.c()`：`j2 = i * 60`）⇒ 时间 = 块起始秒 + 偏移 × 60
        assertEquals((1727040000L + 0) * 1000L, records[0].timeMs)
        assertEquals((1727040000L + 60) * 1000L, records[1].timeMs)

        assertEquals(80, records[0].stepCount)
        assertEquals(72, records[0].heartRateBpm)
        assertEquals(100, records[1].stepCount)
        assertEquals(80, records[1].heartRateBpm)
        assertEquals(98, records[1].spo2Percent)
        assertEquals(58, records[1].restingHeartRateBpm)
    }

    @Test
    fun `块内偏移是有符号的`() {
        val payload = buildBlock(
            blockNumber = 0,
            blockStartSeconds = 1727040000L,
            minutes = listOf(-1 to minute0, 3 to minute1),
        )

        val records = HuaweiMinuteData.parseBlock(payload)

        assertEquals(2, records.size)
        assertEquals((1727040000L - 60) * 1000L, records[0].timeMs)
        assertEquals((1727040000L + 180) * 1000L, records[1].timeMs)
    }

    @Test
    fun `块内的分钟按时间升序返回`() {
        val payload = buildBlock(
            blockNumber = 1,
            blockStartSeconds = 1727040000L,
            minutes = listOf(5 to minute1, 0 to minute0),
        )

        val records = HuaweiMinuteData.parseBlock(payload)

        assertEquals(2, records.size)
        assertTrue(records[0].timeMs < records[1].timeMs)
        assertEquals(72, records[0].heartRateBpm)
        assertEquals(80, records[1].heartRateBpm)
    }

    @Test
    fun `含命令字的整包也能解析`() {
        val payload = buildBlock(
            blockNumber = 0,
            blockStartSeconds = 1727040000L,
            minutes = listOf(0 to minute0),
        )

        // 容错：调用方误传「命令字 + TLV」整包 ⇒ 自动去掉前 2 字节命令字。
        val withCommand = byteArrayOf(0x07, 0x0B) + payload

        val records = HuaweiMinuteData.parseBlock(withCommand)

        assertEquals(1, records.size)
        assertEquals(72, records[0].heartRateBpm)
        assertEquals(1727040000L * 1000L, records[0].timeMs)
    }

    // ------------------------------------------------------------------ ⑥ 容错

    @Test
    fun `空载荷返回空列表`() {
        assertEquals(emptyList<HuaweiMinuteRecord>(), HuaweiMinuteData.parseBlock(ByteArray(0)))
    }

    @Test
    fun `截断的块载荷不抛异常`() {
        // 81 长度说 16 字节但后面只有 1 个字节 ⇒ 解析不出完整 TLV
        val records = HuaweiMinuteData.parseBlock(byteArrayOf(0x81.toByte(), 0x10, 0x03))

        assertEquals(emptyList<HuaweiMinuteRecord>(), records)
    }

    @Test
    fun `截断的分钟原始字节返回 null`() {
        // mask1 = 0x4E 需要 8 个字节，这里只有 2 个
        assertNull(HuaweiMinuteData.parseMinute(byteArrayOf(0x4E.toByte(), 0x00)))
        // mask1 = 0xCE 需要 11 个字节，这里只有 3 个
        assertNull(HuaweiMinuteData.parseMinute(hex("CE0364")))
        // mask1 的 0x80 置位但没有 mask2 字节
        assertNull(HuaweiMinuteData.parseMinute(byteArrayOf(0xC0.toByte())))
        // 空
        assertNull(HuaweiMinuteData.parseMinute(ByteArray(0)))
    }

    @Test
    fun `块内分钟残缺时只返回已解析的部分`() {
        // 手工拼一个块：第 1 个分钟完整，第 2 个分钟的原始字节被截断
        val minutes = listOf(
            minuteTlv(0, minute0),
            minuteTlv(1, hex("CE0364")),
        )
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x00, 0x01)),
                HuaweiTlv(0x03, uint32BigEndian(1727040000L)),
            ) + minutes,
        )
        val payload = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))

        val records = HuaweiMinuteData.parseBlock(payload)

        assertEquals(1, records.size)
        assertEquals(72, records[0].heartRateBpm)
    }

    @Test
    fun `无法识别的载荷不抛异常`() {
        assertEquals(emptyList<HuaweiMinuteRecord>(), HuaweiMinuteData.parseBlock(hex("0001020304")))
        // 只有块壳、没有块起始时间 ⇒ 解析不出分钟
        val inner = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x02, byteArrayOf(0x00, 0x01))))
        val payload = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
        assertEquals(emptyList<HuaweiMinuteRecord>(), HuaweiMinuteData.parseBlock(payload))
    }

    // ------------------------------------------------------------------ 辅助

    /** 断言解析成功并返回记录。 */
    private fun assertNotNullRecord(record: HuaweiMinuteRecord?): HuaweiMinuteRecord {
        assertTrue("分钟解析失败", record != null)
        return requireNotNull(record)
    }

    /** 造一个 `0x84` 分钟条目（`{ 5 = 偏移, 6 = 原始字节 }`）。 */
    private fun minuteTlv(offset: Int, raw: ByteArray): HuaweiTlv {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x05, byteArrayOf(offset.toByte())),
                HuaweiTlv(0x06, raw),
            ),
        )
        return HuaweiTlv(0x84, inner)
    }

    /** 造一个完整的 `0x070B` 块响应载荷。 */
    private fun buildBlock(
        blockNumber: Int,
        blockStartSeconds: Long,
        minutes: List<Pair<Int, ByteArray>>,
    ): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf((blockNumber shr 8).toByte(), blockNumber.toByte())),
                HuaweiTlv(0x03, uint32BigEndian(blockStartSeconds)),
            ) + minutes.map { (offset, raw) -> minuteTlv(offset, raw) },
        )
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
    }

    /** 4 字节大端。 */
    private fun uint32BigEndian(value: Long): ByteArray = byteArrayOf(
        ((value shr 24) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    /** 十六进制字符串 ⇒ 字节数组。 */
    private fun hex(raw: String): ByteArray {
        val clean = raw.filterNot { it.isWhitespace() }
        require(clean.length % 2 == 0) { "hex 长度必须是偶数：$raw" }
        return ByteArray(clean.length / 2) { index ->
            clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
