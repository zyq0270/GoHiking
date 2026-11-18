package com.gohiking.core.wearable.driver.standard

import com.gohiking.core.wearable.domain.DeviceReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [StandardHrsDiscovery] —— 标准 HRS 驱动的**纯逻辑**（认领提示 + 连接结果 → 原因映射）。
 *
 * ⚠ **发现已上提到注册表**（`driver/bt/BondedDeviceLister` 读系统 bond 列表）⇒
 * 这里**不再有「发现」职责**，只锁两件纯逻辑：
 * ① 认领提示（名字线索，**只排序不过滤**）；
 * ② **连接结果 → 失败原因**的映射（注册表据此决定「试下一个」还是「中止」）。
 */
class StandardHrsDiscoveryTest {

    // ------------------------------------------------------------------ 认领提示

    @Test
    fun `名字带 watch 时给出较高提示分`() {
        assertTrue(StandardHrsDiscovery.claimHint("HUAWEI WATCH GT 3") > 0)
        assertTrue(StandardHrsDiscovery.claimHint("Mi Band 8") > 0)
        assertTrue(StandardHrsDiscovery.claimHint("FIT 3") > 0)
    }

    @Test
    fun `名字不含线索时没有提示分`() {
        assertEquals(0, StandardHrsDiscovery.claimHint("HUAWEI WATCH GT 3".replace("WATCH", "X")))
        assertEquals(0, StandardHrsDiscovery.claimHint("Unknown Device"))
    }

    @Test
    fun `名字为空时没有提示分但不代表不能认领`() {
        // ⚠ 名字缺失 ⇒ 0 分（没意见）⇒ **仍会被试**（注册表只排序不过滤）
        assertEquals(0, StandardHrsDiscovery.claimHint(null))
        assertEquals(0, StandardHrsDiscovery.claimHint(""))
    }

    @Test
    fun `认领提示忽略大小写`() {
        assertTrue(StandardHrsDiscovery.claimHint("my watch") > 0)
        assertTrue(StandardHrsDiscovery.claimHint("MY BAND") > 0)
    }

    // ------------------------------------------------------- 连接结果 → 失败原因

    @Test
    fun `连上了没有失败原因`() {
        assertNull(StandardHrsDiscovery.failureReasonOf(HrsConnectOutcome.CONNECTED))
    }

    @Test
    fun `没有标准心率服务是「不是我的设备」`() {
        assertEquals(
            DeviceReason.UNSUPPORTED,
            StandardHrsDiscovery.failureReasonOf(HrsConnectOutcome.SERVICE_MISSING),
        )
    }

    @Test
    fun `连不上是设备没有在工作`() {
        assertEquals(
            DeviceReason.DEVICE_NOT_POWERED,
            StandardHrsDiscovery.failureReasonOf(HrsConnectOutcome.TRANSPORT_FAILED),
        )
    }

    @Test
    fun `连上了但没收到数据也是设备没有在工作而不是不是我的设备`() {
        // ⚠ 关键区分：报 UNSUPPORTED 的话注册表会**继续试别的驱动**
        //   ⇒ 用户最后看到「没有驱动认领」，而不是「设备连上了但没在测」。
        assertEquals(
            DeviceReason.DEVICE_NOT_POWERED,
            StandardHrsDiscovery.failureReasonOf(HrsConnectOutcome.NO_DATA),
        )
    }

    @Test
    fun `厂商标识是唯一口径`() {
        assertEquals("standard-hrs", StandardHrsDiscovery.VENDOR_ID)
    }
}
