package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HuaweiCapabilityMap] —— **能力位图解析**与**能力映射**。
 *
 * ⚠ 「不谎报能力」是 PRD 红线 ⇒ 「全假 ⇒ 空集」必须被钉死。
 */
class HuaweiCapabilityMapTest {

    // ------------------------------------------------------------------ 解析

    @Test
    fun `能力位图解析取出 serviceId 与位图串`() {
        val bitmaps = HuaweiCapabilityMap.parseCapabilityBitmaps(capabilityResponse())

        assertEquals(2, bitmaps.size)
        assertEquals("0101000000", bitmaps[7])
        assertEquals("0100000000", bitmaps[1])
    }

    @Test
    fun `扁平形态的位图响应也认`() {
        val bitmaps = HuaweiCapabilityMap.parseCapabilityBitmaps(flatCapabilityResponse())

        assertEquals(2, bitmaps.size)
        assertEquals("0101000000", bitmaps[7])
        assertEquals("0100000000", bitmaps[1])
    }

    @Test
    fun `默认用官方顺序表展开`() {
        // ⚠ 官方表已找到（华为运动健康 App 的 cot.java）⇒ 默认就用它，不再是「没有表就不展开」
        val caps = HuaweiCapabilityMap.parseCapabilityMap(capabilityResponse())

        // 官方表 service 7 的前 5 位 = commandId 1 / 3 / 5 / 7 / 8
        // 夹具的 service 7 位图 = 01 01 00 00 00
        assertEquals(true, caps["7.1"])
        assertEquals(true, caps["7.3"])
        assertEquals(false, caps["7.5"])
        assertEquals(false, caps["7.7"])
        // 官方表 service 1 的前 5 位 = commandId 4 / 7 / 8 / 9 / 10
        // 夹具的 service 1 位图 = 01 00 00 00 00
        assertEquals(true, caps["1.4"])
        assertEquals(false, caps["1.7"])
        assertEquals(false, caps["1.8"])
    }

    @Test
    fun `位图组数与官方列表长度不等时标出错位`() {
        // ⚠ 夹具的位图只有 5 组，而官方 service 7 是 27 个、service 1 是 30 个
        //   ⇒ 位序对不上 ⇒ 必须**如实标出**（不能静默给出错误结论）
        val report = HuaweiCapabilityMap.parseCapabilityReport(capabilityResponse())

        assertEquals(listOf(1, 7), report.misaligned.sorted())
        assertEquals(5, report.groups[7])
        assertEquals(5, report.groups[1])
    }

    @Test
    fun `位图组数与官方列表长度相等时不错位`() {
        // 造一份**长度刚好**的位图：service 7 = 27 组、service 1 = 30 组
        val bitmap7 = "01".repeat(27)
        val bitmap1 = "01".repeat(30)
        val child7 = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x07)),
                HuaweiTlv(0x04, bitmap7.toByteArray(Charsets.US_ASCII)),
            ),
        )
        val child1 = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x01)),
                HuaweiTlv(0x04, bitmap1.toByteArray(Charsets.US_ASCII)),
            ),
        )
        val payload = HuaweiTlvCodec.build(listOf(HuaweiTlv(0x01, child7 + child1)))

        val report = HuaweiCapabilityMap.parseCapabilityReport(payload)

        assertTrue(report.misaligned.isEmpty())
        // 全 1 ⇒ 官方 service 7 的每一个 commandId 都「支持」
        assertEquals(true, report.caps["7.23"])
        assertEquals(true, report.caps["7.37"])
        assertEquals(true, report.caps["1.7"])
        assertEquals(true, report.caps["1.8"])
    }

    @Test
    fun `位图串里 01 表示支持`() {
        val caps = HuaweiCapabilityMap.parseCapabilityMap(capabilityResponse(), COMMAND_ORDER)

        // service 7 的位图 = 01 01 00 00 00 ⇒ 23 与 28 支持
        assertEquals(true, caps["7.23"])
        assertEquals(true, caps["7.28"])
        assertEquals(false, caps["7.19"])
        assertEquals(false, caps["7.36"])
        // service 1 的位图 = 01 00 00 00 00 ⇒ 8 支持、7 不支持
        assertEquals(true, caps["1.8"])
        assertEquals(false, caps["1.7"])
    }

    @Test
    fun `位图串里没有的位算不支持`() {
        val caps = HuaweiCapabilityMap.parseCapabilityMap(capabilityResponse(), COMMAND_ORDER)

        // service 7 的位图只有 5 组 ⇒ 第 6 个 command（99）没有位 ⇒ 不支持
        assertEquals(false, caps["7.99"])
    }

    @Test
    fun `位图里没有的 service 不出现在结果里`() {
        val caps = HuaweiCapabilityMap.parseCapabilityMap(capabilityResponse(), COMMAND_ORDER)

        assertFalse(caps.containsKey("2.1"))
    }

    @Test
    fun `空载荷解析不出位图`() {
        assertTrue(HuaweiCapabilityMap.parseCapabilityBitmaps(ByteArray(0)).isEmpty())
        assertTrue(HuaweiCapabilityMap.parseCapabilityMap(ByteArray(0), COMMAND_ORDER).isEmpty())
    }

    // ------------------------------------------------------------------ 映射

    @Test
    fun `能力映射认出心率与电量`() {
        val caps = HuaweiCapabilityMap.parseCapabilityMap(capabilityResponse(), COMMAND_ORDER)

        val mapped = HuaweiCapabilityMap.mapToHealthCapabilities(caps)

        assertTrue(mapped.contains(HealthCapability.HEART_RATE))
        assertTrue(mapped.contains(HealthCapability.BATTERY))
        assertFalse(mapped.contains(HealthCapability.SPO2))
        assertFalse(mapped.contains(HealthCapability.DEVICE_INFO))
    }

    @Test
    fun `能力映射任一关键位为真即声明`() {
        val caps = mapOf(
            "7.28" to true, // 持续心率
            "7.37" to true, // 血氧偏低提醒
            "1.7" to true, // 取固件版本
        )

        val mapped = HuaweiCapabilityMap.mapToHealthCapabilities(caps)

        assertTrue(mapped.contains(HealthCapability.HEART_RATE))
        assertTrue(mapped.contains(HealthCapability.SPO2))
        assertTrue(mapped.contains(HealthCapability.DEVICE_INFO))
        assertFalse(mapped.contains(HealthCapability.BATTERY))
    }

    @Test
    fun `全假时不声明任何能力`() {
        val caps = mapOf(
            "7.23" to false,
            "7.28" to false,
            "7.19" to false,
            "7.36" to false,
            "7.37" to false,
            "1.8" to false,
            "1.7" to false,
        )

        assertTrue(HuaweiCapabilityMap.mapToHealthCapabilities(caps).isEmpty())
    }

    @Test
    fun `缺键时不声明任何能力`() {
        assertTrue(HuaweiCapabilityMap.mapToHealthCapabilities(emptyMap()).isEmpty())
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 造一个「父节点 → 子节点列表」的响应载荷（**规格里的嵌套形态**）。
     *
     * ```
     * TLV(0x01 父)
     *   ├─ TLV(0x02 子)
     *   │    ├─ TLV(0x02)=7  TLV(0x04)="0101000000"
     *   └─ TLV(0x02 子)
     *        ├─ TLV(0x02)=1  TLV(0x04)="0100000000"
     * ```
     */
    private fun capabilityResponse(): ByteArray {
        val child7 = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x07)),
                HuaweiTlv(0x04, "0101000000".toByteArray(Charsets.US_ASCII)),
            ),
        )
        val child1 = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x01)),
                HuaweiTlv(0x04, "0100000000".toByteArray(Charsets.US_ASCII)),
            ),
        )
        return HuaweiTlvCodec.build(
            listOf(HuaweiTlv(0x01, child7 + child1)),
        )
    }

    /**
     * 造一个「扁平形态」的响应载荷（`0x02` / `0x04` 交替，没有子节点壳）。
     */
    private fun flatCapabilityResponse(): ByteArray = HuaweiTlvCodec.build(
        listOf(
            HuaweiTlv(0x02, byteArrayOf(0x07)),
            HuaweiTlv(0x04, "0101000000".toByteArray(Charsets.US_ASCII)),
            HuaweiTlv(0x02, byteArrayOf(0x01)),
            HuaweiTlv(0x04, "0100000000".toByteArray(Charsets.US_ASCII)),
        ),
    )

    private companion object {
        /**
         * **调用方提供的** commandId 顺序表（官方那张表在 `cot` 里，我们没有
         * ⇒ 单测里自己给一份**假表**来验证展开逻辑）。
         */
        val COMMAND_ORDER: Map<Int, List<Int>> = mapOf(
            7 to listOf(23, 28, 19, 36, 37, 99),
            1 to listOf(8, 7),
        )
    }
}
