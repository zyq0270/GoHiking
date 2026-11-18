package com.gohiking.core.wearable.driver.bt

import com.gohiking.core.wearable.domain.BondedDeviceKind
import com.gohiking.core.wearable.domain.DeviceReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BondedDeviceMeta] —— **已配对设备元数据**的纯数据语义。
 *
 * ⚠ 这层**只读元数据、不连接** ⇒ 纯数据 ⇒ 可 JVM 单测（零 Android 依赖）。
 */
class BondedDeviceMetaTest {

    @Test
    fun `元数据携带地址名字与设备类型`() {
        val meta = BondedDeviceMeta(
            address = "24:81:C7:5E:80:2D",
            name = "HUAWEI WATCH GT 3 Pro-02D",
            kind = BondedDeviceKind.DUAL,
        )

        assertEquals("24:81:C7:5E:80:2D", meta.address)
        assertEquals("HUAWEI WATCH GT 3 Pro-02D", meta.name)
        assertEquals(BondedDeviceKind.DUAL, meta.kind)
    }

    @Test
    fun `设备名可以为空`() {
        val meta = BondedDeviceMeta(
            address = "AA:BB:CC:DD:EE:01",
            name = null,
            kind = BondedDeviceKind.LE_ONLY,
        )

        assertNull(meta.name)
    }

    @Test
    fun `内容相同则相等`() {
        val first = BondedDeviceMeta("AA:BB:CC:DD:EE:01", "Watch", BondedDeviceKind.LE_ONLY)
        val second = BondedDeviceMeta("AA:BB:CC:DD:EE:01", "Watch", BondedDeviceKind.LE_ONLY)

        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
    }

    @Test
    fun `地址不同则不相等`() {
        val first = BondedDeviceMeta("AA:BB:CC:DD:EE:01", "Watch", BondedDeviceKind.LE_ONLY)
        val second = BondedDeviceMeta("AA:BB:CC:DD:EE:02", "Watch", BondedDeviceKind.LE_ONLY)

        assertNotEquals(first, second)
    }

    @Test
    fun `设备类型不同则不相等`() {
        val first = BondedDeviceMeta("AA:BB:CC:DD:EE:01", "Watch", BondedDeviceKind.LE_ONLY)
        val second = BondedDeviceMeta("AA:BB:CC:DD:EE:01", "Watch", BondedDeviceKind.DUAL)

        assertNotEquals(first, second)
    }

    @Test
    fun `设备类型枚举覆盖四种取值`() {
        assertEquals(4, BondedDeviceKind.entries.size)
        assertTrue(BondedDeviceKind.entries.contains(BondedDeviceKind.LE_ONLY))
        assertTrue(BondedDeviceKind.entries.contains(BondedDeviceKind.DUAL))
        assertTrue(BondedDeviceKind.entries.contains(BondedDeviceKind.CLASSIC_ONLY))
        assertTrue(BondedDeviceKind.entries.contains(BondedDeviceKind.UNKNOWN))
    }

    @Test
    fun `列举结果携带设备与失败原因`() {
        val listing = BondedListing(
            devices = listOf(
                BondedDeviceMeta("AA:BB:CC:DD:EE:01", "Watch", BondedDeviceKind.LE_ONLY),
            ),
            failure = null,
        )

        assertEquals(1, listing.devices.size)
        assertNull(listing.failure)
    }

    @Test
    fun `列举结果可以带失败原因`() {
        val listing = BondedListing(emptyList(), DeviceReason.NOT_PAIRED)

        assertTrue(listing.devices.isEmpty())
        assertEquals(DeviceReason.NOT_PAIRED, listing.failure)
    }
}
