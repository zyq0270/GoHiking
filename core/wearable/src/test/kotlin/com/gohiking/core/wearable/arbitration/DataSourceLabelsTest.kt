package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [DataSourceRef] → 落库 / 导出用的**来源两列**（PRD F-WEAR-25）。
 *
 * 契约：
 * - `sourceId` = 稳定 wire 串（**不含 MAC / 序列号**；与显示名无关）；
 * - `sourceName` = 显示名**快照**（空串归一成 null）；
 * - 无来源 ⇒ `("unknown", null)`。
 */
class DataSourceLabelsTest {

    private fun wearable(
        deviceId: String? = "watch-1",
        deviceName: String? = "HUAWEI WATCH GT 3 Pro",
        channel: String? = "heart-rate",
        displayName: String = "HUAWEI WATCH GT 3 Pro",
    ) = DataSourceRef(
        kind = SourceKind.WEARABLE,
        vendorId = "huawei-watch",
        deviceId = deviceId,
        deviceName = deviceName,
        channel = channel,
        displayName = displayName,
    )

    @Test
    fun `来源标识是稳定wire串`() {
        val source = wearable().toSampleSource()
        assertEquals("WEARABLE|huawei-watch|watch-1|heart-rate", source.sourceId)
    }

    @Test
    fun `来源显示名取displayName快照`() {
        assertEquals("HUAWEI WATCH GT 3 Pro", wearable().toSampleSource().sourceName)
    }

    @Test
    fun `手机传感器链也有自己的标识`() {
        val phone = DataSourceRef(
            kind = SourceKind.PHONE_SENSOR,
            vendorId = "phone",
            deviceId = null,
            deviceName = null,
            channel = "barometer",
            displayName = "本机气压计",
        )
        val source = phone.toSampleSource()
        assertEquals("PHONE_SENSOR|phone||barometer", source.sourceId)
        assertEquals("本机气压计", source.sourceName)
    }

    @Test
    fun `无来源时来源标识是unknown且显示名为null`() {
        val source = (null as DataSourceRef?).toSampleSource()
        assertEquals(UNKNOWN_SOURCE_ID, source.sourceId)
        assertEquals("unknown", source.sourceId)
        assertNull(source.sourceName)
    }

    @Test
    fun `空白显示名归一成null`() {
        val source = wearable(displayName = "  ").toSampleSource()
        assertNull(source.sourceName)
    }

    @Test
    fun `改名不影响来源标识只影响显示名`() {
        val renamed = wearable(deviceName = "我的手表", displayName = "我的手表").toSampleSource()
        assertEquals("WEARABLE|huawei-watch|watch-1|heart-rate", renamed.sourceId)
        assertEquals("我的手表", renamed.sourceName)
    }

    @Test
    fun `标识不含设备名与序列号`() {
        // F-WEAR-18：来源标识里不得出现 MAC / 序列号等设备身份信息
        val source = wearable(deviceName = "HUAWEI WATCH GT 3 Pro").toSampleSource()
        assertEquals(false, source.sourceId.contains("GT 3 Pro"))
        assertEquals(4, source.sourceId.split(DataSourceId.SEPARATOR).size)
    }
}
