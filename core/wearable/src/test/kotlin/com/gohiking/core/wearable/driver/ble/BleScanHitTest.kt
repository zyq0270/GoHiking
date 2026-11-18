package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * [BleScanHit] —— 扫描命中的**纯数据**语义。
 *
 * 重点锁一条容易踩的坑：**厂商数据是 `ByteArray` ⇒ `data class` 自动生成的 `equals`
 * 是引用相等** ⇒ 「内容相同、数组不同」的两个命中会被判为不等 ⇒ 必须手动按内容比。
 */
class BleScanHitTest {

    @Test
    fun `厂商数据按字节内容判等而不是按数组引用`() {
        val first = hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(1, 2, 3)))
        val second = hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(1, 2, 3)))

        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
    }

    @Test
    fun `厂商数据字节不同则不相等`() {
        val first = hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(1, 2, 3)))
        val second = hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(1, 2, 4)))

        assertNotEquals(first, second)
    }

    @Test
    fun `厂商数据 companyId 不同则不相等`() {
        val first = hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(1)))
        val second = hit(manufacturerData = mapOf(0x0001 to byteArrayOf(1)))

        assertNotEquals(first, second)
    }

    @Test
    fun `广播服务查询按规范化 UUID 比较`() {
        val target = hit(serviceUuids = listOf("0000180d-0000-1000-8000-00805f9b34fb"))

        assertEquals(true, target.hasServiceUuid("180d"))
        assertEquals(true, target.hasServiceUuid("0000180D-0000-1000-8000-00805F9B34FB"))
        assertEquals(false, target.hasServiceUuid("180f"))
    }

    @Test
    fun `厂商数据取用与存在性判定`() {
        val target = hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(7, 8)))

        assertEquals(true, target.hasManufacturerData(0x4A59))
        assertEquals(false, target.hasManufacturerData(0x0001))
        assertEquals(2, target.manufacturerPayload(0x4A59)?.size)
        assertEquals(null, target.manufacturerPayload(0x0001))
    }

    private fun hit(
        serviceUuids: List<String> = emptyList(),
        manufacturerData: Map<Int, ByteArray> = emptyMap(),
    ) = BleScanHit(
        address = "02:0B:6A:C9:72:74",
        name = "Smart_Ring_01_18",
        rssi = -60,
        serviceUuids = serviceUuids,
        manufacturerData = manufacturerData,
    )
}
