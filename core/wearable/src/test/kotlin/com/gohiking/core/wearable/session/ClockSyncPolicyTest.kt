package com.gohiking.core.wearable.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 时钟同步策略（docs/WEARABLE-HEALTH-DEVICE.md §6.1）。
 *
 * 覆盖的核心断言：**设备无时钟 ⇒ 不需要同步且恒为可信**（§12 差异 1：标准 BLE HRS 不带时间戳）。
 */
class ClockSyncPolicyTest {

    @Test
    fun `偏差超过一分钟需要同步`() {
        assertTrue(ClockSyncPolicy.needsSync(deviceTimeMs = 0L, phoneTimeMs = 61_000L))
    }

    @Test
    fun `偏差正好一分钟不需要同步`() {
        assertFalse(ClockSyncPolicy.needsSync(deviceTimeMs = 0L, phoneTimeMs = 60_000L))
    }

    @Test
    fun `设备无时钟不需要同步`() {
        assertFalse(ClockSyncPolicy.needsSync(deviceTimeMs = null, phoneTimeMs = 1_000_000L))
    }

    @Test
    fun `设备时钟比手机快很多时需要同步`() {
        assertTrue(ClockSyncPolicy.needsSync(deviceTimeMs = 1_000_000L, phoneTimeMs = 0L))
    }

    @Test
    fun `设备无时钟恒为可信`() {
        assertTrue(ClockSyncPolicy.isTrustworthy(deviceTimeMs = null, phoneTimeMs = 1_000_000L))
    }

    @Test
    fun `偏差在可接受范围内可信`() {
        assertTrue(ClockSyncPolicy.isTrustworthy(deviceTimeMs = 0L, phoneTimeMs = 300_000L))
    }

    @Test
    fun `偏差超过可接受范围不可信`() {
        assertFalse(ClockSyncPolicy.isTrustworthy(deviceTimeMs = 0L, phoneTimeMs = 300_001L))
    }

    @Test
    fun `同步阈值是一分钟`() {
        assertTrue(ClockSyncPolicy.SKEW_THRESHOLD_MS == 60_000L)
    }

    @Test
    fun `可接受偏差上限是五分钟`() {
        assertTrue(ClockSyncPolicy.MAX_ACCEPTABLE_SKEW_MS == 300_000L)
    }
}
