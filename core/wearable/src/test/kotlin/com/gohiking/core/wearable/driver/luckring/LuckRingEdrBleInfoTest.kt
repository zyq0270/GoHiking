package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **`dt=25`（EDR / 音频蓝牙 MAC + 固件自报 BLE 名）载荷解析**（[parseEdrBlePayload]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **载荷足够 ⇒ 解析出 6 字节 MAC + 名字** | 改偏移 / 改长度 ⇒ **失败** |
 * | 2 | ⚠ **MAC 两个字节序**（固件小端 ⇒ **逆序显示**） | 把显示序写正 ⇒ **失败** |
 * | 3 | ⚠ **载荷 < 6 字节 ⇒ 三项一律 `null`**（**不编数据**） | 补默认值 ⇒ **失败** |
 * | 4 | ⚠ **名字里的非可打印字节用 `?` 占位** | 直接吐乱码 ⇒ **失败** |
 * | 5 | ⚠ **载荷恰好 6 字节 ⇒ 有 MAC、没名字** | 名字凭空出现 ⇒ **失败** |
 *
 * ⚠ **固件字节序样例**：`3a 06 01 4c 57 42` ⇒ 常规显示序 = `42:57:4C:01:06:3A`
 * （⚠ **逆序** —— 原厂 `formatBelMac` 就是这么重排的 ⇒ **别看反了**）。
 */
class LuckRingEdrBleInfoTest {

    /** 固件字节序的 6 字节 MAC（⚠ **故意用「逆序才好看」的值** ⇒ 一眼能看出有没有写反）。 */
    private val firmwareMacBytes: ByteArray = byteArrayOf(0x3A, 0x06, 0x01, 0x4C, 0x57, 0x42)

    /** 固件自报的 BLE 名（ASCII）。 */
    private val deviceName: String = "XMCTD_06FF"

    // ------------------------------------------------------------------ ① 载荷足够

    @Test
    fun `载荷足够时解析出MAC与固件自报名`() {
        val payload = firmwareMacBytes + deviceName.toByteArray(Charsets.US_ASCII)

        val parsed = parseEdrBlePayload(payload)

        assertEquals("42:57:4C:01:06:3A", parsed.macDisplay)
        assertEquals("XMCTD_06FF", parsed.deviceName)
    }

    // ------------------------------------------------------------------ ② 两个字节序

    @Test
    fun `MAC两个字节序都钉死`() {
        val payload = firmwareMacBytes + deviceName.toByteArray(Charsets.US_ASCII)

        val parsed = parseEdrBlePayload(payload)

        // ⚠⚠ **反向验证点**：显示序 = **固件字节序的逆序**（固件小端）
        assertEquals("42:57:4C:01:06:3A", parsed.macDisplay)
        // ⚠ 固件字节序**原样**（留一份 ⇒ 真机上一眼比对）
        assertEquals("3a 06 01 4c 57 42", parsed.macFirmwareOrder)
    }

    @Test
    fun `全零MAC也能解析出全零显示序`() {
        val parsed = parseEdrBlePayload(ByteArray(6))

        assertEquals("00:00:00:00:00:00", parsed.macDisplay)
        assertEquals("00 00 00 00 00 00", parsed.macFirmwareOrder)
        assertNull(parsed.deviceName)
    }

    // ------------------------------------------------------------------ ③ 载荷不足

    @Test
    fun `载荷不足六字节时不编数据`() {
        // ⚠⚠ **反向验证点**：不足 6 字节 ⇒ MAC / 名字**一律 null**（**不编数据**）
        val parsed = parseEdrBlePayload(byteArrayOf(0x3A, 0x06, 0x01, 0x4C, 0x57))

        assertNull(parsed.macDisplay)
        assertNull(parsed.macFirmwareOrder)
        assertNull(parsed.deviceName)
    }

    @Test
    fun `空载荷时不编数据`() {
        val parsed = parseEdrBlePayload(ByteArray(0))

        assertNull(parsed.macDisplay)
        assertNull(parsed.macFirmwareOrder)
        assertNull(parsed.deviceName)
    }

    // ------------------------------------------------------------------ ④ 非可打印字符

    @Test
    fun `名字里的非可打印字节用问号占位`() {
        // "AB" + 0x00 + 0xFF + "CD"
        val payload = firmwareMacBytes + byteArrayOf(0x41, 0x42, 0x00, 0xFF.toByte(), 0x43, 0x44)

        val parsed = parseEdrBlePayload(payload)

        assertEquals("AB??CD", parsed.deviceName)
    }

    @Test
    fun `名字里的空格算可打印`() {
        val payload = firmwareMacBytes + "U-AC 3E30".toByteArray(Charsets.US_ASCII)

        val parsed = parseEdrBlePayload(payload)

        assertEquals("U-AC 3E30", parsed.deviceName)
    }

    // ------------------------------------------------------------------ ⑤ 恰好 6 字节

    @Test
    fun `载荷恰好六字节时有MAC但没名字`() {
        val parsed = parseEdrBlePayload(firmwareMacBytes)

        assertEquals("42:57:4C:01:06:3A", parsed.macDisplay)
        assertEquals("3a 06 01 4c 57 42", parsed.macFirmwareOrder)
        // ⚠⚠ **反向验证点**：没有名字字节 ⇒ 名字**必须是 null**（不许凭空造一个）
        assertNull(parsed.deviceName)
    }
}
