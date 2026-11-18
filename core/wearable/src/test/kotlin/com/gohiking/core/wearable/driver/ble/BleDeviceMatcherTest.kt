package com.gohiking.core.wearable.driver.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [BleDeviceMatcher] —— **厂商指纹**的判定逻辑。
 *
 * 用构造好的 [BleScanHit] 判定，**不碰 Android**。
 *
 * 三个判据积木对应三类真实的识别方式：
 * - **广播名片段**（JRing 一类：广播名里带型号字样）；
 * - **广播服务 UUID**（华为一类：广播里带厂商私有服务）；
 * - **厂商数据 companyId**（标准 HRS 一类：广播里带标准心率服务 / 厂商数据）。
 *
 * ⚠ **厂商私有指纹由各厂商驱动在自己的私有包里组装** —— 本层只提供积木，
 * 通用层不出现任何厂商私有 UUID（纪律见 `core/wearable/driver/HealthDriver.kt`）。
 */
class BleDeviceMatcherTest {

    @Test
    fun `广播名片段匹配忽略大小写`() {
        val matcher = NameFragmentMatcher("smart_ring")

        assertTrue(matcher.matches(hit(name = "Smart_Ring_01_18")))
        assertTrue(matcher.matches(hit(name = "SMART_RING")))
        assertFalse(matcher.matches(hit(name = "Ordinary Watch")))
    }

    @Test
    fun `广播名片段按原文匹配（空格写法要另给一个片段）`() {
        val matcher = NameFragmentMatcher("smart ring")

        assertTrue(matcher.matches(hit(name = "Smart Ring 01")))
        // 下划线写法与空格写法是两个片段 ⇒ 不互相命中
        assertFalse(matcher.matches(hit(name = "Smart_Ring_01_18")))
    }

    @Test
    fun `广播名为空时名称片段不匹配`() {
        val matcher = NameFragmentMatcher("smart_ring")

        assertFalse(matcher.matches(hit(name = null)))
    }

    @Test
    fun `空片段不匹配任何设备`() {
        val matcher = NameFragmentMatcher("   ")

        assertFalse(matcher.matches(hit(name = "Smart_Ring")))
    }

    @Test
    fun `广播服务匹配按规范化 UUID 比较`() {
        val matcher = AdvertisedServiceMatcher("180d")

        assertTrue(matcher.matches(hit(serviceUuids = listOf("0000180d-0000-1000-8000-00805f9b34fb"))))
        assertTrue(matcher.matches(hit(serviceUuids = listOf("0000180D-0000-1000-8000-00805F9B34FB"))))
        assertFalse(matcher.matches(hit(serviceUuids = listOf("0000180f-0000-1000-8000-00805f9b34fb"))))
        assertFalse(matcher.matches(hit(serviceUuids = emptyList())))
    }

    @Test
    fun `厂商数据按 companyId 匹配`() {
        val matcher = ManufacturerIdMatcher(0x4A59)

        assertTrue(matcher.matches(hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(1, 2, 3)))))
        assertFalse(matcher.matches(hit(manufacturerData = mapOf(0x0001 to byteArrayOf(1)))))
        assertFalse(matcher.matches(hit(manufacturerData = emptyMap())))
    }

    @Test
    fun `fingerprint 三类判据之间是任一命中即可`() {
        val matcher = BleDeviceMatcher.fingerprint(
            nameFragments = listOf("smart_ring"),
            serviceUuids = listOf("0000fef5-0000-1000-8000-00805f9b34fb"),
            manufacturerIds = listOf(0x4A59),
        )

        // 命中名字
        assertTrue(matcher.matches(hit(name = "Smart_Ring_01_18")))
        // 命中广播服务
        assertTrue(
            matcher.matches(hit(serviceUuids = listOf("0000fef5-0000-1000-8000-00805f9b34fb"))),
        )
        // 命中厂商数据
        assertTrue(matcher.matches(hit(manufacturerData = mapOf(0x4A59 to byteArrayOf(9)))))
        // 一条都不命中
        assertFalse(matcher.matches(hit(name = "Other Device")))
    }

    @Test
    fun `fingerprint 三类全空时匹配任何设备`() {
        val matcher = BleDeviceMatcher.fingerprint()

        assertTrue(matcher.matches(hit(name = "whatever")))
    }

    @Test
    fun `anyOf 任一命中即可_allOf 全部命中才算`() {
        val byName = NameFragmentMatcher("smart_ring")
        val byService = AdvertisedServiceMatcher("180d")

        assertTrue(BleDeviceMatcher.anyOf(byName, byService).matches(hit(name = "Smart_Ring")))
        assertTrue(BleDeviceMatcher.anyOf(byName, byService).matches(hit(serviceUuids = listOf("180d"))))
        assertFalse(BleDeviceMatcher.anyOf(byName, byService).matches(hit(name = "Other")))

        assertTrue(
            BleDeviceMatcher.allOf(byName, byService).matches(
                hit(name = "Smart_Ring", serviceUuids = listOf("180d")),
            ),
        )
        assertFalse(
            BleDeviceMatcher.allOf(byName, byService).matches(hit(name = "Smart_Ring")),
        )
    }

    @Test
    fun `anyDevice 匹配所有设备`() {
        assertTrue(BleDeviceMatcher.anyDevice().matches(hit(name = null)))
        assertTrue(BleDeviceMatcher.anyDevice().matches(hit(name = "anything")))
    }

    @Test
    fun `标准心率服务匹配器只认标准 HRS 服务`() {
        val matcher = AdvertisedServiceMatcher(StandardBleUuids.HEART_RATE_SERVICE)

        assertTrue(
            matcher.matches(hit(serviceUuids = listOf(StandardBleUuids.HEART_RATE_SERVICE))),
        )
        assertFalse(
            matcher.matches(hit(serviceUuids = listOf(StandardBleUuids.BATTERY_SERVICE))),
        )
    }

    private fun hit(
        name: String? = null,
        serviceUuids: List<String> = emptyList(),
        manufacturerData: Map<Int, ByteArray> = emptyMap(),
    ) = BleScanHit(
        address = "02:0B:6A:C9:72:74",
        name = name,
        rssi = -60,
        serviceUuids = serviceUuids,
        manufacturerData = manufacturerData,
    )
}
