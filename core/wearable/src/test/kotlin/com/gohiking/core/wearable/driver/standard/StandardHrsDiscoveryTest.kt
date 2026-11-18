package com.gohiking.core.wearable.driver.standard

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.driver.ble.BleBondedHit
import com.gohiking.core.wearable.driver.ble.BleGattServiceCatalog
import com.gohiking.core.wearable.driver.ble.BleScanHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [StandardHrsDiscovery] —— **两个发现来源的合并与定因**（纯逻辑，不碰 Android）。
 *
 * 锁住三件事：
 * ① **两源合并**（扫描 + 已配对枚举）；
 * ② **按地址去重**（先到先得：扫描在前）；
 * ③ **失败原因枚举**（权限缺失 / 蓝牙关闭优先暴露；都没找到 ⇒ `NOT_DISCOVERABLE`）。
 */
class StandardHrsDiscoveryTest {

    @Test
    fun `只扫到设备时按扫描结果建设备`() {
        val devices = StandardHrsDiscovery.merge(
            scanned = listOf(scanHit(address = "AA:BB:CC:DD:EE:01", name = "HRS Band")),
            bonded = emptyList(),
        )

        assertEquals(1, devices.size)
        val device = devices.first()
        assertEquals("standard-hrs", device.vendorId)
        assertEquals("HRS Band", device.modelName)
        assertEquals("AA:BB:CC:DD:EE:01", device.identity?.address)
        assertEquals(setOf(HealthCapability.HEART_RATE), device.capabilities)
        assertEquals(DeviceConnectionState.IDLE, device.connection)
    }

    @Test
    fun `两个来源的设备取并集`() {
        val devices = StandardHrsDiscovery.merge(
            scanned = listOf(scanHit(address = "AA:BB:CC:DD:EE:01")),
            bonded = listOf(bondedHit(address = "AA:BB:CC:DD:EE:02")),
        )

        assertEquals(2, devices.size)
        assertEquals(
            listOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02"),
            devices.map { it.identity?.address },
        )
    }

    @Test
    fun `同一地址在两个来源都出现时只保留一个`() {
        val devices = StandardHrsDiscovery.merge(
            scanned = listOf(scanHit(address = "AA:BB:CC:DD:EE:01", name = "扫描到的名字")),
            bonded = listOf(bondedHit(address = "AA:BB:CC:DD:EE:01", name = "枚举到的名字")),
        )

        assertEquals(1, devices.size)
        // 先到先得 ⇒ 扫描源优先
        assertEquals("扫描到的名字", devices.first().modelName)
    }

    @Test
    fun `去重按地址而不是按名字`() {
        val devices = StandardHrsDiscovery.merge(
            scanned = listOf(scanHit(address = "AA:BB:CC:DD:EE:01", name = "Watch")),
            bonded = listOf(bondedHit(address = "AA:BB:CC:DD:EE:01", name = "Watch")),
        )

        assertEquals(1, devices.size)
    }

    @Test
    fun `设备名缺失时用占位型号`() {
        val devices = StandardHrsDiscovery.merge(
            scanned = listOf(scanHit(address = "AA:BB:CC:DD:EE:01", name = null)),
            bonded = emptyList(),
        )

        assertEquals(StandardHrsDiscovery.DEFAULT_MODEL_NAME, devices.first().modelName)
    }

    @Test
    fun `设备名是空白时也用占位型号`() {
        val devices = StandardHrsDiscovery.merge(
            scanned = listOf(scanHit(address = "AA:BB:CC:DD:EE:01", name = "   ")),
            bonded = emptyList(),
        )

        assertEquals(StandardHrsDiscovery.DEFAULT_MODEL_NAME, devices.first().modelName)
    }

    @Test
    fun `设备 ID 按地址派生且不同厂商不撞号`() {
        val id = StandardHrsDiscovery.stableDeviceId("AA:BB:CC:DD:EE:01")

        // 同一地址 ⇒ 同一 ID（可重复发现）
        assertEquals(id, StandardHrsDiscovery.stableDeviceId("AA:BB:CC:DD:EE:01"))
        // 不同地址 ⇒ 不同 ID
        assertNotEquals(id, StandardHrsDiscovery.stableDeviceId("AA:BB:CC:DD:EE:02"))
        // 不同厂商 ⇒ 不同 ID（厂商前缀参与派生）
        assertNotEquals(id, StandardHrsDiscovery.stableDeviceId("AA:BB:CC:DD:EE:01", "jring"))
    }

    @Test
    fun `设备 ID 不是 MAC 本身`() {
        val address = "AA:BB:CC:DD:EE:01"

        assertNotEquals(address, StandardHrsDiscovery.stableDeviceId(address))
        assertTrue(StandardHrsDiscovery.stableDeviceId(address).contains(address) == false)
    }

    @Test
    fun `两个来源都没给原因时按扫不到处理`() {
        assertEquals(
            DeviceReason.NOT_DISCOVERABLE,
            StandardHrsDiscovery.failureReason(scanFailure = null, bondedFailure = null),
        )
    }

    @Test
    fun `权限缺失优先于蓝牙关闭`() {
        assertEquals(
            DeviceReason.PERMISSION_MISSING,
            StandardHrsDiscovery.failureReason(
                scanFailure = DeviceReason.PERMISSION_MISSING,
                bondedFailure = DeviceReason.ADAPTER_OFF,
            ),
        )
        assertEquals(
            DeviceReason.PERMISSION_MISSING,
            StandardHrsDiscovery.failureReason(
                scanFailure = DeviceReason.ADAPTER_OFF,
                bondedFailure = DeviceReason.PERMISSION_MISSING,
            ),
        )
    }

    @Test
    fun `蓝牙关闭优先于扫不到`() {
        assertEquals(
            DeviceReason.ADAPTER_OFF,
            StandardHrsDiscovery.failureReason(
                scanFailure = DeviceReason.ADAPTER_OFF,
                bondedFailure = DeviceReason.NOT_DISCOVERABLE,
            ),
        )
    }

    @Test
    fun `按注册表同源的优先级取更靠前的原因`() {
        // ⚠ 优先级表与 `HealthDriverRegistry` **同源**（D-88）：
        // PERMISSION_MISSING > ADAPTER_OFF > HOST_OCCUPIED > NOT_DISCOVERABLE >
        // NOT_PAIRED > NOT_BOUND_TO_THIS_PHONE > DEVICE_NOT_POWERED > UNSUPPORTED > UNKNOWN
        assertEquals(
            DeviceReason.HOST_OCCUPIED,
            StandardHrsDiscovery.failureReason(
                scanFailure = DeviceReason.NOT_DISCOVERABLE,
                bondedFailure = DeviceReason.HOST_OCCUPIED,
            ),
        )
        assertEquals(
            DeviceReason.DEVICE_NOT_POWERED,
            StandardHrsDiscovery.failureReason(
                scanFailure = DeviceReason.UNSUPPORTED,
                bondedFailure = DeviceReason.DEVICE_NOT_POWERED,
            ),
        )
    }

    @Test
    fun `只有一个来源给原因时就用那个`() {
        assertEquals(
            DeviceReason.PERMISSION_MISSING,
            StandardHrsDiscovery.failureReason(
                scanFailure = DeviceReason.PERMISSION_MISSING,
                bondedFailure = null,
            ),
        )
    }

    @Test
    fun `占位型号是语言中立的常量`() {
        // ⚠ DEV §1.6：core 层不放面向用户的文案（`modelName` 会被配对页**直接显示**）
        //   ⇒ 不能用中文（口径照 JRing 的 "JRing"）
        assertEquals("HRS", StandardHrsDiscovery.DEFAULT_MODEL_NAME)
    }

    private fun scanHit(address: String, name: String? = "HRS") = BleScanHit(
        address = address,
        name = name,
        rssi = -60,
    )

    private fun bondedHit(address: String, name: String? = "HRS") = BleBondedHit(
        address = address,
        name = name,
        catalog = BleGattServiceCatalog(emptyList()),
    )
}
