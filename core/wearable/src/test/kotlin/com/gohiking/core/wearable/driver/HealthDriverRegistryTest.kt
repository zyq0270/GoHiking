package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HealthDriverRegistry]（DEV-DESIGN §9.3 D-88「厂商驱动注册表」）。
 *
 * 锁住的是**行为契约**（注册表类 KDoc 里的聚合规则）：
 * ① 单驱动时行为**与直接调驱动完全一致**（不能因为加了注册表就变味）；
 * ② 多驱动时设备取并集、同 `deviceId` 去重（先到先得）；
 * ③ 单个驱动异常**不得中断整体**；
 * ④ 失败原因按**优先级**选（权限缺失 / 蓝牙关闭优先暴露）。
 */
class HealthDriverRegistryTest {

    @Test
    fun `单驱动时发现结果与直接调用该驱动完全一致`() = runTest {
        val driver = StubDriver(vendorId = "jring", devices = listOf(device("d1", "jring")))
        val registry = HealthDriverRegistry(listOf(driver))

        val expected = driver.discover()
        val actual = registry.discover()

        assertEquals(expected, actual)
        assertEquals(1, actual.devices.size)
        assertNull(actual.failure)
    }

    @Test
    fun `单驱动时失败原因也与直接调用该驱动完全一致`() = runTest {
        val driver = StubDriver(vendorId = "jring", failure = DeviceReason.ADAPTER_OFF)
        val registry = HealthDriverRegistry(listOf(driver))

        val expected = driver.discover()
        val actual = registry.discover()

        assertEquals(expected, actual)
        assertEquals(DeviceReason.ADAPTER_OFF, actual.failure)
    }

    @Test
    fun `两个驱动的设备取并集`() = runTest {
        val jring = StubDriver(vendorId = "jring", devices = listOf(device("d1", "jring")))
        val huawei = StubDriver(vendorId = "huawei", devices = listOf(device("d2", "huawei")))

        val result = HealthDriverRegistry(listOf(jring, huawei)).discover()

        assertEquals(2, result.devices.size)
        assertEquals(listOf("d1", "d2"), result.devices.map { it.deviceId })
        assertNull(result.failure)
    }

    @Test
    fun `同一个 deviceId 去重后只剩一台且取列表顺序靠前驱动的数据`() = runTest {
        val jring = StubDriver(
            vendorId = "jring",
            devices = listOf(device("shared", "jring", modelName = "JRing")),
        )
        val huawei = StubDriver(
            vendorId = "huawei",
            devices = listOf(device("shared", "huawei", modelName = "Watch")),
        )

        val result = HealthDriverRegistry(listOf(jring, huawei)).discover()

        assertEquals(1, result.devices.size)
        assertEquals("JRing", result.devices.first().modelName)
        assertEquals("jring", result.devices.first().vendorId)
    }

    @Test
    fun `全部失败时取优先级最高的失败原因`() = runTest {
        val unknown = StubDriver(vendorId = "a", failure = DeviceReason.UNKNOWN)
        val permission = StubDriver(vendorId = "b", failure = DeviceReason.PERMISSION_MISSING)

        val result = HealthDriverRegistry(listOf(unknown, permission)).discover()

        assertEquals(DeviceReason.PERMISSION_MISSING, result.failure)
        assertTrue(result.devices.isEmpty())
    }

    @Test
    fun `权限缺失优先于蓝牙关闭且与驱动顺序无关`() = runTest {
        val permission = StubDriver(vendorId = "a", failure = DeviceReason.PERMISSION_MISSING)
        val adapterOff = StubDriver(vendorId = "b", failure = DeviceReason.ADAPTER_OFF)

        val forward = HealthDriverRegistry(listOf(permission, adapterOff)).discover()
        val backward = HealthDriverRegistry(listOf(adapterOff, permission)).discover()

        assertEquals(DeviceReason.PERMISSION_MISSING, forward.failure)
        assertEquals(DeviceReason.PERMISSION_MISSING, backward.failure)
    }

    @Test
    fun `蓝牙关闭优先于未配对与未知原因`() = runTest {
        val adapterOff = StubDriver(vendorId = "a", failure = DeviceReason.ADAPTER_OFF)
        val notPaired = StubDriver(vendorId = "b", failure = DeviceReason.NOT_PAIRED)
        val unknown = StubDriver(vendorId = "c", failure = DeviceReason.UNKNOWN)

        val result = HealthDriverRegistry(listOf(notPaired, unknown, adapterOff)).discover()

        assertEquals(DeviceReason.ADAPTER_OFF, result.failure)
    }

    @Test
    fun `任一驱动扫到设备则整体成功`() = runTest {
        val failing = StubDriver(vendorId = "a", failure = DeviceReason.PERMISSION_MISSING)
        val found = StubDriver(vendorId = "b", devices = listOf(device("d1", "b")))

        val result = HealthDriverRegistry(listOf(failing, found)).discover()

        assertEquals(1, result.devices.size)
        assertNull(result.failure)
    }

    @Test
    fun `某个驱动抛异常不影响其它驱动的设备且异常不外泄`() = runTest {
        val boom = StubDriver(vendorId = "boom", error = IllegalStateException("boom"))
        val ok = StubDriver(vendorId = "ok", devices = listOf(device("d1", "ok")))

        val result = HealthDriverRegistry(listOf(boom, ok)).discover()

        assertEquals(1, result.devices.size)
        assertEquals("d1", result.devices.first().deviceId)
        assertNull(result.failure)
    }

    @Test
    fun `抛异常的驱动视作未知原因`() = runTest {
        val boom = StubDriver(vendorId = "boom", error = IllegalStateException("boom"))

        val result = HealthDriverRegistry(listOf(boom)).discover()

        assertTrue(result.devices.isEmpty())
        assertEquals(DeviceReason.UNKNOWN, result.failure)
    }

    @Test
    fun `所有驱动都成功但没设备时失败原因为扫不到`() = runTest {
        val a = StubDriver(vendorId = "a")
        val b = StubDriver(vendorId = "b")

        val result = HealthDriverRegistry(listOf(a, b)).discover()

        assertTrue(result.devices.isEmpty())
        assertEquals(DeviceReason.NOT_DISCOVERABLE, result.failure)
    }

    @Test
    fun `driverFor 命中返回对应驱动`() {
        val jring = StubDriver(vendorId = "jring")
        val huawei = StubDriver(vendorId = "huawei")
        val registry = HealthDriverRegistry(listOf(jring, huawei))

        val found = registry.driverFor("huawei")

        assertNotNull(found)
        assertEquals(huawei, found)
    }

    @Test
    fun `driverFor 未命中返回 null`() {
        val registry = HealthDriverRegistry(listOf(StubDriver(vendorId = "jring")))

        assertNull(registry.driverFor("huawei"))
    }

    @Test
    fun `vendorIds 列出全部已注册厂商`() {
        val registry = HealthDriverRegistry(
            listOf(StubDriver(vendorId = "jring"), StubDriver(vendorId = "huawei")),
        )

        assertEquals(setOf("jring", "huawei"), registry.vendorIds)
    }

    @Test
    fun `按注册顺序依次调用每个驱动的发现`() = runTest {
        val first = StubDriver(vendorId = "a")
        val second = StubDriver(vendorId = "b")

        HealthDriverRegistry(listOf(first, second)).discover()

        assertEquals(1, first.discoverCount)
        assertEquals(1, second.discoverCount)
    }

    /** 造一台指定 id / 厂商的设备。 */
    private fun device(
        deviceId: String,
        vendorId: String,
        modelName: String = "Model-$deviceId",
    ): HealthDevice = HealthDevice(
        deviceId = deviceId,
        vendorId = vendorId,
        modelName = modelName,
        identity = null,
        firmwareVersion = 1,
        capabilities = setOf(HealthCapability.HEART_RATE),
        connection = DeviceConnectionState.IDLE,
    )

    /**
     * 可编排的假驱动：能返回设备 / 失败原因，也能**抛异常**（[FakeHealthDriver] 编不出异常）。
     */
    private class StubDriver(
        override val vendorId: String,
        private val devices: List<HealthDevice> = emptyList(),
        private val failure: DeviceReason? = null,
        private val error: Throwable? = null,
    ) : HealthDriver {

        /** discover() 的调用次数（断言用）。 */
        var discoverCount: Int = 0
            private set

        override suspend fun discover(): DeviceDiscoveryResult {
            discoverCount++
            error?.let { throw it }
            return DeviceDiscoveryResult(devices = devices, failure = failure)
        }

        override suspend fun connect(device: HealthDevice): DeviceSession =
            FakeHealthSession(device = device)
    }
}
