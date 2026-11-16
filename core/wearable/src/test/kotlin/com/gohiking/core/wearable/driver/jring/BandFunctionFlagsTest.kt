package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `0x20` 的 96 位功能位图展开（SDK `utils/m.smali:55-65`：掩码 `{1,2,4,8,16,32,64,128}`，bit0 在前）。
 *
 * 断言对象是**实机抓包帧** `20 62 E0 07 28 09 0A FE BB 00…` 与案卷记录的机型画像：
 * 心率 / 血压血氧 / 心率自动间隔 / 经期 / 振动 / 新版距离 = 1，**ECG = 0、离线血氧 = 0**。
 */
class BandFunctionFlagsTest {

    @Test
    fun `实机位图展开出 96 位`() {
        assertEquals(96, flags().bitCount)
    }

    @Test
    fun `实机位图共有 28 个置位`() {
        assertEquals(28, flags().enabledIndices().size)
    }

    @Test
    fun `实机位图的心率位是 1`() {
        assertTrue(flags().isEnabled(RingBandFunction.HEART))
    }

    @Test
    fun `实机位图的血压血氧位是 1`() {
        assertTrue(flags().isEnabled(RingBandFunction.BLOOD))
    }

    @Test
    fun `实机位图的心率自动间隔位是 1`() {
        assertTrue(flags().isEnabled(RingBandFunction.HEART_AUTO_INTERVAL))
    }

    @Test
    fun `实机位图的心电位是 0`() {
        assertFalse(flags().isEnabled(RingBandFunction.ECG))
    }

    @Test
    fun `实机位图的离线血氧位是 0`() {
        assertFalse(flags().isEnabled(RingBandFunction.HAS_OXYGEN_OFFLINE))
    }

    @Test
    fun `实机位图的体温位是 0`() {
        assertFalse(flags().isEnabled(RingBandFunction.TEMPERATURE))
    }

    @Test
    fun `位号越界时不算置位`() {
        assertFalse(flags().isEnabled(96))
    }

    @Test
    fun `位图映射出心率能力`() {
        assertTrue(RingCapabilityMapper.fromBandFunctions(flags()).contains(HealthCapability.HEART_RATE))
    }

    @Test
    fun `位图映射出血氧能力`() {
        assertTrue(RingCapabilityMapper.fromBandFunctions(flags()).contains(HealthCapability.SPO2))
    }

    @Test
    fun `位图不映射出表盘与通知这类手表功能`() {
        assertEquals(2, RingCapabilityMapper.fromBandFunctions(flags()).size)
    }

    @Test
    fun `协议级能力是电量与设备信息`() {
        assertEquals(
            setOf(HealthCapability.BATTERY, HealthCapability.DEVICE_INFO),
            RingCapabilityMapper.PROTOCOL_CAPABILITIES,
        )
    }

    @Test
    fun `全零位图不映射出任何能力`() {
        val empty = BandFunctionFlags.parse(ByteArray(12))

        assertTrue(RingCapabilityMapper.fromBandFunctions(empty).isEmpty())
    }

    /** 实机抓包帧 `0x20` 的功能位区（命令码之后的 12 字节）。 */
    private fun flags(): BandFunctionFlags = BandFunctionFlags.parse(
        byteArrayOf(
            0x62, 0xE0.toByte(), 0x07, 0x28, 0x09, 0x0A, 0xFE.toByte(), 0xBB.toByte(),
            0x00, 0x00, 0x00, 0x00,
        ),
    )
}
