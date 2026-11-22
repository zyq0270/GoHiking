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

    // ------------------------------------------------------------------ 真机样本

    /**
     * **真机回包**（2026-11-19，华为手表 GT 3 Pro，`0x0103` 能力位图查询，明文 69 字节）。
     *
     * ⚠ **真机的回包形态 = `0x81` 容器内部 `0x02`(serviceId) / `0x04`(位图) 兄弟交替**：
     *
     * ```
     * 81 43                        <- 容器（tag=0x81, len=0x43=67）
     *   02 01 01                   <- serviceId = 1
     *   04 1e <30 字节 0x00/0x01>  <- service 1 的位图（30 组）
     *   02 01 07                   <- serviceId = 7
     *   04 1b <27 字节 0x00/0x01>  <- service 7 的位图（27 组）
     * ```
     *
     * ⚠ **位图是原始字节**（每字节 `0x00`/`0x01`），**不是** hex 字符串
     * ⇒ 解析层必须能把它转成「2 个 hex 字符 = 1 组」的形式。
     */
    @Test
    fun `真机回包解出两个 service 的位图`() {
        val bitmaps = HuaweiCapabilityMap.parseCapabilityBitmaps(realDeviceCapabilityResponse())

        assertEquals(setOf(1, 7), bitmaps.keys)
        assertEquals(30, bitmapGroups(bitmaps.getValue(1)).size)
        assertEquals(27, bitmapGroups(bitmaps.getValue(7)).size)
    }

    @Test
    fun `真机回包的位序与官方表完全对齐`() {
        val report = HuaweiCapabilityMap.parseCapabilityReport(realDeviceCapabilityResponse())

        // ⚠ 组数刚好 = 官方列表长度（30 / 27）⇒ 位序对得上 ⇒ **没有错位**
        assertTrue(report.misaligned.isEmpty())
        assertEquals(30, report.groups[1])
        assertEquals(27, report.groups[7])
        // ⚠ 表侧自述「支持」的条数（service 1 = 17 / service 7 = 22，合计 39 / 57）
        assertEquals(39, report.caps.count { it.value })
        assertEquals(57, report.caps.size)
    }

    @Test
    fun `真机回包的系统能力位逐个核对`() {
        val caps = HuaweiCapabilityMap.parseCapabilityReport(realDeviceCapabilityResponse()).caps

        // ⚠ 下标 ↔ commandId 的对应见 [HuaweiCommandOrder.OFFICIAL]（**按下标映射**，不是按数值）
        assertEquals(true, caps["1.4"]) // 支持设置时间
        assertEquals(true, caps["1.7"]) // 取固件版本
        assertEquals(true, caps["1.8"]) // 取电量
        assertEquals(true, caps["1.9"]) // 自动亮屏
        assertEquals(true, caps["1.13"]) // 恢复出厂
        assertEquals(true, caps["1.14"]) // 支持配对设备
        assertEquals(true, caps["1.17"]) // 通知间隔
        assertEquals(true, caps["1.19"]) // 支持认证设备
        assertEquals(true, caps["1.29"])
        assertEquals(true, caps["1.33"])
        assertEquals(true, caps["1.34"]) // 智能家居联动
        assertEquals(true, caps["1.41"]) // 遥控拍照
        assertEquals(true, caps["1.42"])
        assertEquals(true, caps["1.43"]) // AppId
        assertEquals(true, caps["1.49"]) // 相关设置
        assertEquals(true, caps["1.53"]) // 连接状态
        assertEquals(true, caps["1.55"]) // 扩展能力
        // 反面：这几位表侧**不支持**
        assertEquals(false, caps["1.10"]) // 免打扰
        assertEquals(false, caps["1.16"]) // 取手机信息
        assertEquals(false, caps["1.18"]) // 活动类型
        assertEquals(false, caps["1.20"])
        assertEquals(false, caps["1.26"])
        assertEquals(false, caps["1.27"])
        assertEquals(false, caps["1.35"]) // 设备广播通知
        assertEquals(false, caps["1.36"])
        assertEquals(false, caps["1.46"]) // 支持 HTTPS
        assertEquals(false, caps["1.47"]) // 同步 WiFi
        assertEquals(false, caps["1.48"])
        assertEquals(false, caps["1.50"]) // 时区 ID
        assertEquals(false, caps["1.54"]) // 同步时间
    }

    @Test
    fun `真机回包的健康能力位逐个核对`() {
        val caps = HuaweiCapabilityMap.parseCapabilityReport(realDeviceCapabilityResponse()).caps

        assertEquals(true, caps["7.19"]) // 心率区间
        assertEquals(true, caps["7.23"]) // 心率测量开关
        assertEquals(true, caps["7.28"]) // 持续心率
        assertEquals(true, caps["7.36"]) // 血氧周期测量
        assertEquals(true, caps["7.37"]) // 血氧偏低提醒
        assertEquals(true, caps["7.14"]) // 上报阈值
        assertEquals(true, caps["7.22"]) // 核心睡眠
        assertEquals(false, caps["7.5"]) // 压缩帧
        assertEquals(false, caps["7.8"]) // 普通帧
        assertEquals(false, caps["7.16"])
        assertEquals(false, caps["7.21"])
        assertEquals(false, caps["7.27"])
    }

    @Test
    fun `真机回包只声明设备信息电量心率血氧`() {
        val caps = HuaweiCapabilityMap.parseCapabilityReport(realDeviceCapabilityResponse()).caps

        val mapped = HuaweiCapabilityMap.mapToHealthCapabilities(caps)

        assertEquals(
            setOf(
                HealthCapability.DEVICE_INFO,
                HealthCapability.BATTERY,
                HealthCapability.HEART_RATE,
                HealthCapability.SPO2,
            ),
            mapped,
        )
        // ⚠ 官方位图里**没有**步数 / 距离 / 卡路里的对应位 ⇒ 绝不谎报（PRD 红线）
        assertFalse(mapped.contains(HealthCapability.STEPS))
        assertFalse(mapped.contains(HealthCapability.DISTANCE))
        assertFalse(mapped.contains(HealthCapability.CALORIES))
    }

    @Test
    fun `容器之外的尾字节被忽略`() {
        // ⚠ 解析层**只认容器长度（`0x43` = 67）内的内容** ⇒ 后面多出来的字节一律忽略
        val padded = HuaweiCaptureVectors.hex(CAPABILITY_RESPONSE_HEX + CAPABILITY_RESPONSE_PADDING_HEX)

        val bitmaps = HuaweiCapabilityMap.parseCapabilityBitmaps(padded)

        assertEquals(setOf(1, 7), bitmaps.keys)
        assertEquals(30, bitmapGroups(bitmaps.getValue(1)).size)
        assertEquals(27, bitmapGroups(bitmaps.getValue(7)).size)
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

    /**
     * **真机回包**（2026-11-19，华为手表 GT 3 Pro，`0x0103` 能力位图查询）—— **69 字节明文**。
     *
     * ```
     * 81 43                        <- 容器（tag=0x81, len=0x43=67）
     *   02 01 01                   <- serviceId = 1
     *   04 1e <30 字节 0x00/0x01>  <- service 1 的位图（30 组）
     *   02 01 07                   <- serviceId = 7
     *   04 1b <27 字节 0x00/0x01>  <- service 7 的位图（27 组）
     * ```
     */
    private fun realDeviceCapabilityResponse(): ByteArray =
        HuaweiCaptureVectors.hex(CAPABILITY_RESPONSE_HEX)

    /** 位图 hex 串 → 每 2 个 hex 字符一组（**与实现里的分组规则一致**）。 */
    private fun bitmapGroups(bitmap: String): List<String> = bitmap.chunked(2)

    private companion object {
        /**
         * **真机回包的 69 字节明文**（2026-11-19，华为手表 GT 3 Pro，`0x0103`）。
         *
         * ⚠ **位图是原始字节**（每字节 `0x00`/`0x01`）：
         * - service 1 = 30 字节 ⇒ 下标 ↔ [HuaweiCommandOrder.OFFICIAL] 的 30 项一一对应；
         * - service 7 = 27 字节 ⇒ 同上（27 项）。
         */
        /**
         * **真机回包的 69 字节明文**（2026-11-19 13:29:45.591，华为手表 GT 3 Pro，`0x0103` 响应）。
         *
         * ⚠ **逐字节取自设备 logcat**（`wearable.huawei.enc cmd=0103 … plain=…`），
         * **不是手抄** ⇒ 位序映射错了这里立刻会红。
         *
         * ⚠ **位图是原始字节**（每字节 `0x00`/`0x01`）：
         * - service 1 = 30 字节 ⇒ 下标 ↔ [HuaweiCommandOrder.OFFICIAL] 的 30 项一一对应
         *   （**17 项支持**）；
         * - service 7 = 27 字节 ⇒ 同上（27 项，**22 项支持**）。
         */
        const val CAPABILITY_RESPONSE_HEX: String =
            "8143020101041e0101010100010100010001000000010101000001010100000100010001" +
                "00020107041b010100010001010100010100010100010101010101010101010101"

        /**
         * **容器之外的尾字节**（容错测试用）—— 真机回包**没有**它们，
         * 合成出来只为钉死一条性质：**解析层只认容器长度（`0x43` = 67）内的内容**。
         */
        const val CAPABILITY_RESPONSE_PADDING_HEX: String =
            "010101010101"

        /**
         * **调用方提供的** commandId 顺序表（**单测专用的假表** ⇒ 只用来验证展开逻辑）。
         *
         * ⚠⚠ **审查修复：SPC-2-15** —— 原注释写「官方那张表在 `cot` 里，**我们没有**
         *   ⇒ 单测里自己给一份**假表**」⇒ ⇒ **与本文件自己的断言矛盾**
         *   （`parseCapabilityMap` **默认用官方表**，⚠ 官方表在 `cot.java` 里、**我们已经有了**
         *   ⇒ 见 `HuaweiCommandOrder.OFFICIAL`）⇒ ⇒ 把「我们没有」这句**过期描述**留在这里
         *   ⇒ ⇒ 误导后人以为官方表缺失。
         * ⇒ ⇒ 订正为「**单测专用的假表**」（⚠ **只**用于验证展开逻辑；⚠ **不是**官方表）。
         */
        val COMMAND_ORDER: Map<Int, List<Int>> = mapOf(
            7 to listOf(23, 28, 19, 36, 37, 99),
            1 to listOf(8, 7),
        )
    }
}
