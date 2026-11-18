package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 源身份（§3.1）：稳定标识 = kind + vendorId + deviceId + channel 拼成的 wire 串。
 */
class DataSourceRefTest {

    @Test
    fun `稳定标识由四段组成`() {
        val ref = DataSourceRef(
            kind = SourceKind.WEARABLE,
            vendorId = "huawei-watch",
            deviceId = "watch-1",
            deviceName = "HUAWEI WATCH GT 3 Pro",
            channel = "barometer",
            displayName = "HUAWEI WATCH GT 3 Pro",
        )

        assertEquals("WEARABLE|huawei-watch|watch-1|barometer", ref.id.wire)
    }

    @Test
    fun `手机侧无设备号与无通道时留空段`() {
        val ref = DataSourceRef(
            kind = SourceKind.PHONE_SENSOR,
            vendorId = "phone",
            deviceId = null,
            deviceName = null,
            channel = null,
            displayName = "本机计步器",
        )

        assertEquals("PHONE_SENSOR|phone||", ref.id.wire)
    }

    @Test
    fun `相等性只看四段 与显示名无关`() {
        val a = DataSourceRef(
            kind = SourceKind.WEARABLE,
            vendorId = "huawei-watch",
            deviceId = "watch-1",
            deviceName = "HUAWEI WATCH GT 3 Pro",
            channel = "heart-rate",
            displayName = "HUAWEI WATCH GT 3 Pro",
        )
        val renamed = a.copy(deviceName = "我的手表", displayName = "我的手表")

        assertEquals("改名不影响稳定标识", a.id, renamed.id)
        assertEquals(a.id.hashCode(), renamed.id.hashCode())
        assertNotEquals("源本身仍按全部字段比较", a, renamed)
    }

    @Test
    fun `通道不同则是不同源`() {
        val phoneBarometer = phoneSource(channel = "barometer")
        val phoneStep = phoneSource(channel = "step-counter")

        assertNotEquals("手机的五条链不能混成一个源", phoneBarometer.id, phoneStep.id)
    }

    @Test
    fun `wire 串可以反解回稳定标识`() {
        val id = DataSourceId(
            kind = SourceKind.WEARABLE,
            vendorId = "jring",
            deviceId = "ring-1",
            channel = "heart-rate",
        )

        assertEquals(id, DataSourceId.fromWire(id.wire))
        assertEquals("jring", DataSourceId.fromWire(id.wire)?.vendorId)
    }

    @Test
    fun `非法 wire 串降级为 null 不崩`() {
        assertNull(DataSourceId.fromWire(null))
        assertNull(DataSourceId.fromWire(""))
        assertNull(DataSourceId.fromWire("WEARABLE|only|two"))
        assertNull(DataSourceId.fromWire("NOT_A_KIND|vendor|device|channel"))
    }
}
