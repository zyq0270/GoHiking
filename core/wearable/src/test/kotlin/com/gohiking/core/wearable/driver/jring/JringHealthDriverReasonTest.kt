package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.domain.DeviceReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [JringHealthDriver] 的**三态 → 失败原因**映射（DEV-DESIGN §9.3 D-92）。
 *
 * ⚠ **「连不上」不等于「绑在别的手机上」** —— 真机实测「已配对但离线」的戒指也走这条路
 * ⇒ 报 `NOT_BOUND_TO_THIS_PHONE` 会把用户**误导**去「原来那台手机解绑」（而手机就是这台）。
 */
class JringHealthDriverReasonTest {

    @Test
    fun `连上了没有失败原因`() {
        assertNull(JringHealthDriver.failureReasonOf(RingConnectOutcome.CONNECTED))
    }

    @Test
    fun `服务缺失是「不是我的设备」`() {
        assertEquals(
            DeviceReason.UNSUPPORTED,
            JringHealthDriver.failureReasonOf(RingConnectOutcome.SERVICE_MISSING),
        )
    }

    @Test
    fun `GATT 连不上是设备没有在工作而不是绑在别的手机上`() {
        assertEquals(
            DeviceReason.DEVICE_NOT_POWERED,
            JringHealthDriver.failureReasonOf(RingConnectOutcome.TRANSPORT_FAILED),
        )
    }

    @Test
    fun `认领提示只认名字里带 ring 的设备`() {
        assertTrue(JringHealthDriver.CLAIM_HINT_SCORE > 0)
        assertEquals("ring", JringHealthDriver.CLAIM_NAME_FRAGMENT)
        assertEquals("jring", JringHealthDriver.VENDOR_ID)
    }
}
