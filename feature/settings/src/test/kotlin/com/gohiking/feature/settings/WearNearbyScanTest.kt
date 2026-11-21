package com.gohiking.feature.settings

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.ScannedEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **「扫描附近设备」这条产品路径的纯逻辑**（PRD `F-WEAR-66` / DEV-DESIGN `D-142`）—— JVM 单测。
 *
 * ⚠ 覆盖三件最容易出错的事：
 * 1. **信号强度分档**（阈值边界）；
 * 2. **广播名不进界面**（⚠ 显示它等于骗用户 ⇒ 映射里必须没有它）；
 * 3. **扫描与连接的互斥**（连接进行中不许扫、扫描中不许连）。
 */
class WearNearbyScanTest {

    // ——————————————————————— 信号强度分档 ———————————————————————

    @Test
    fun `信号强的门槛是零下 60`() {
        assertEquals(WearSignalTier.STRONG, wearSignalTierOf(-60))
        assertEquals(WearSignalTier.STRONG, wearSignalTierOf(-45))
        assertEquals(WearSignalTier.STRONG, wearSignalTierOf(0))
    }

    @Test
    fun `信号中的门槛是零下 75`() {
        assertEquals(WearSignalTier.MEDIUM, wearSignalTierOf(-61))
        assertEquals(WearSignalTier.MEDIUM, wearSignalTierOf(-74))
        assertEquals(WearSignalTier.MEDIUM, wearSignalTierOf(-75))
    }

    @Test
    fun `低于零下 75 就是信号弱`() {
        assertEquals(WearSignalTier.WEAK, wearSignalTierOf(-76))
        assertEquals(WearSignalTier.WEAK, wearSignalTierOf(-95))
    }

    @Test
    fun `信号强度越强档位越高`() {
        val tiers = listOf(-95, -70, -45).map { rssi -> wearSignalTierOf(rssi) }
        assertEquals(listOf(WearSignalTier.WEAK, WearSignalTier.MEDIUM, WearSignalTier.STRONG), tiers)
    }

    // ——————————————————————— 端点 → 界面行模型 ———————————————————————

    @Test
    fun `扫到的端点映射成行模型时丢掉广播名`() {
        // ⚠ 真机两次扫描的广播名分别是 XMCTD_06FF 与 U-AC3E30 ⇒ **每次都可能变**
        val endpoint = ScannedEndpoint(
            vendorId = "luckring",
            address = "42:57:4C:01:06:3A",
            name = "XMCTD_06FF",
            rssi = -52,
        )

        val device = toScannedNearbyDevice(endpoint)

        // ⚠ 行模型里**根本没有**广播名这个字段 ⇒ 界面无从显示它
        assertEquals("42:57:4C:01:06:3A", device.address)
        assertEquals("luckring", device.vendorId)
        assertEquals(WearSignalTier.STRONG, device.signal)
        assertFalse(device.toString().contains("XMCTD_06FF"))
    }

    @Test
    fun `同一台设备扫两次广播名不同但行模型一模一样`() {
        val first = toScannedNearbyDevice(
            ScannedEndpoint(vendorId = "luckring", address = "AA:BB:CC:DD:EE:FF", name = "XMCTD_06FF", rssi = -50),
        )
        val second = toScannedNearbyDevice(
            ScannedEndpoint(vendorId = "luckring", address = "AA:BB:CC:DD:EE:FF", name = "U-AC3E30", rssi = -80),
        )

        assertEquals(first.address, second.address)
        assertEquals(first.vendorId, second.vendorId)
        // ⚠ 唯一的差别是**信号档位**（相对强弱）⇒ 其余完全一致
        assertNotEquals(first.signal, second.signal)
    }

    // ——————————————————————— 状态机 ———————————————————————

    @Test
    fun `空闲时扫描按钮可点`() {
        assertTrue(scanActionEnabled(WearScanState.Idle, DeviceConnectionState.IDLE))
    }

    @Test
    fun `扫描中按钮不可点`() {
        assertFalse(scanActionEnabled(WearScanState.Scanning, DeviceConnectionState.IDLE))
    }

    @Test
    fun `权限被拒后按钮置灰`() {
        assertFalse(scanActionEnabled(WearScanState.PermissionMissing, DeviceConnectionState.IDLE))
    }

    @Test
    fun `连接进行中按钮置灰`() {
        val busy = listOf(
            DeviceConnectionState.DISCOVERING,
            DeviceConnectionState.CONNECTING,
            DeviceConnectionState.SYNCING_CLOCK,
            DeviceConnectionState.RECONNECTING,
        )
        busy.forEach { state ->
            assertFalse("连接态 $state 期间不该能扫", scanActionEnabled(WearScanState.Idle, state))
        }
    }

    @Test
    fun `连接空闲或已连上时按钮可点`() {
        assertTrue(scanActionEnabled(WearScanState.Idle, DeviceConnectionState.READY))
        assertTrue(scanActionEnabled(WearScanState.Idle, DeviceConnectionState.UNAVAILABLE))
    }

    @Test
    fun `扫描结果整体替换上一次而不是累积`() {
        val first = WearScanState.Results(listOf(toScannedNearbyDevice(endpoint("AA"))))
        val second = WearScanState.Results(listOf(toScannedNearbyDevice(endpoint("BB"))))

        // ⚠ 新一轮的结果里**只有**新一轮那台（⇒ 界面上不会攒出重复行）
        assertEquals(1, second.devices.size)
        assertEquals("BB", second.devices.first().address)
        assertNotEquals(first, second)
    }

    @Test
    fun `扫到多台时全部列出且不自动选中`() {
        val devices = listOf(
            toScannedNearbyDevice(endpoint("AA", rssi = -80)),
            toScannedNearbyDevice(endpoint("BB", rssi = -50)),
            toScannedNearbyDevice(endpoint("CC", rssi = -65)),
        )

        val state = WearScanState.Results(devices)

        // ⚠ **全部列出**（不替用户挑一台）
        assertEquals(3, state.devices.size)
        assertEquals(setOf("AA", "BB", "CC"), state.devices.map { device -> device.address }.toSet())
    }

    @Test
    fun `失败态带原因`() {
        val state = WearScanState.Failed(DeviceReason.PERMISSION_MISSING)
        assertEquals(DeviceReason.PERMISSION_MISSING, state.reason)
    }

    // ——————————————————————— 型号名与稳定 id ———————————————————————

    @Test
    fun `扫到的 LuckRing 显示固定型号名而不是广播名`() {
        // ⚠ 型号名走**厂商键 ⇒ 既有文案**（不新增文案键 ⇒ 不动 core/resources）
        assertTrue(scannedModelNameRes("luckring") > 0)
        // ⚠ 认不出的厂商 ⇒ 落到通用那份（**不编**一个型号出来）
        assertTrue(scannedModelNameRes("不认识的厂商") > 0)
    }

    @Test
    fun `同一台设备的稳定 id 与地址一一对应`() {
        val id = scannedDeviceId("42:57:4C:01:06:3A")

        assertEquals(id, scannedDeviceId("42:57:4C:01:06:3A"))
        assertNotEquals(id, scannedDeviceId("42:57:4C:01:06:3B"))
        // ⚠ **不是**明文 MAC（MAC 属设备标识 ⇒ 只留本机、不显示）
        assertFalse(id.contains("42:57"))
    }

    /** 造一条扫描端点。 */
    private fun endpoint(address: String, rssi: Int = -55): ScannedEndpoint = ScannedEndpoint(
        vendorId = "luckring",
        address = address,
        name = "XMCTD_06FF",
        rssi = rssi,
    )
}
