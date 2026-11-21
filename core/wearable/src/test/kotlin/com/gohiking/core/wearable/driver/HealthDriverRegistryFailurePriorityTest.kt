package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.BondedDeviceKind
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.bt.BondedDeviceSource
import com.gohiking.core.wearable.driver.bt.BondedListing
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HealthDriverRegistry] —— **最终失败原因的优先级**（注册表自己登记的那张优先级表）。
 *
 * ## 锁住的是一条**行动指引**的准确性
 *
 * 真机上「设备连不上」的原因有好几种，而**它们要的行动完全不同**：
 * 「被别的 App 占着」⇒ 提示用户去关掉那个 App；「设备没开机」⇒ 提示用户开机；
 * 「暂不支持」⇒ 提示用户换设备。
 *
 * ⚠ **旧口径的缺陷**：只要**有**驱动报过 `UNSUPPORTED`（「不是我的设备」），
 * 最终原因就被定成 `NO_SUPPORTED_DRIVER` ⇒ ⇒ **盖掉了更具体的原因**
 * ⇒ ⇒ 用户看到「暂不支持」而真实原因是「被别的 App 占着」⇒ **行动指引完全错**。
 *
 * ⇒ ⇒ 现在按优先级表取**最具体**的那个（`HOST_OCCUPIED` / `DEVICE_NOT_POWERED` 等胜过
 * `NO_SUPPORTED_DRIVER`）；**只有**没有任何驱动报过更具体的原因时，才落到 `NO_SUPPORTED_DRIVER`。
 */
class HealthDriverRegistryFailurePriorityTest {

    @Test
    fun `不支持与被别的应用占用同时出现时报被占用而不是暂不支持`() = runTest {
        val a = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED)
        val b = StubDriver(vendorId = "b", failure = DeviceReason.HOST_OCCUPIED)
        val registry = registryOf(a, b)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.HOST_OCCUPIED, reason)
    }

    @Test
    fun `不支持与设备没开机同时出现时报设备没开机而不是暂不支持`() = runTest {
        val a = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED)
        val b = StubDriver(vendorId = "b", failure = DeviceReason.DEVICE_NOT_POWERED)
        val registry = registryOf(a, b)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.DEVICE_NOT_POWERED, reason)
    }

    @Test
    fun `不支持与绑定在别的手机上同时出现时报绑定在别的手机上`() = runTest {
        val a = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED)
        val b = StubDriver(vendorId = "b", failure = DeviceReason.NOT_BOUND_TO_THIS_PHONE)
        val registry = registryOf(a, b)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.NOT_BOUND_TO_THIS_PHONE, reason)
    }

    @Test
    fun `只有不支持时报没有驱动认领`() = runTest {
        val a = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED)
        val b = StubDriver(vendorId = "b", failure = DeviceReason.UNSUPPORTED)
        val registry = registryOf(a, b)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.NO_SUPPORTED_DRIVER, reason)
    }

    @Test
    fun `更具体的原因与更具体的原因之间取优先级更高的那个`() = runTest {
        // ⚠ 优先级表：HOST_OCCUPIED 比 DEVICE_NOT_POWERED 更具体
        // ⚠ 两者**必须分属不同传输层组**（同组时第一个传输层失败就中止该组 ⇒ 后一个不会被试）
        val a = StubDriver(vendorId = "a", failure = DeviceReason.DEVICE_NOT_POWERED)
        val b = StubDriver(
            vendorId = "b",
            transport = DeviceTransport.RFCOMM,
            failure = DeviceReason.HOST_OCCUPIED,
        )
        val registry = registryOf(a, b, kind = BondedDeviceKind.DUAL)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.HOST_OCCUPIED, reason)
    }

    @Test
    fun `不支持的驱动排在前面也不影响最终原因`() = runTest {
        // ⚠ 认领提示高的先试（a 先试）⇒ 断言**顺序不影响**优先级判定
        val a = StubDriver(vendorId = "a", claimHintScore = 100, failure = DeviceReason.UNSUPPORTED)
        val b = StubDriver(vendorId = "b", failure = DeviceReason.HOST_OCCUPIED)
        val registry = registryOf(a, b)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.HOST_OCCUPIED, reason)
    }

    // ------------------------------------------------------------------ 辅助

    private fun registryOf(
        vararg drivers: HealthDriver,
        kind: BondedDeviceKind = BondedDeviceKind.LE_ONLY,
    ): HealthDriverRegistry = HealthDriverRegistry(
        drivers = drivers.toList(),
        lister = FakeBondedSource(
            listOf(
                BondedDeviceMeta(
                    address = "42:57:4C:01:06:3A",
                    name = "XMCTD_06FF",
                    kind = kind,
                ),
            ),
        ),
    )

    private fun device(vendorId: String?) = HealthDevice(
        deviceId = "id-42:57:4C:01:06:3A",
        vendorId = vendorId,
        modelName = "Test Ring",
        identity = DeviceIdentity(
            address = "42:57:4C:01:06:3A",
            serial = null,
            vendorCode = null,
            productCode = null,
        ),
        firmwareVersion = null,
        capabilities = emptySet(),
        connection = DeviceConnectionState.IDLE,
    )

    /** 跑一段会抛 [DeviceConnectionException] 的代码，返回它携带的原因。 */
    private suspend fun expectFailure(block: suspend () -> Unit): DeviceReason {
        try {
            block()
        } catch (e: DeviceConnectionException) {
            return e.reason
        }
        fail("期望抛出 DeviceConnectionException")
        return DeviceReason.UNKNOWN
    }

    /** 可编排的假驱动（能抛指定原因、能给认领提示打分）。 */
    private class StubDriver(
        override val vendorId: String,
        override val transport: DeviceTransport = DeviceTransport.GATT,
        private val claimHintScore: Int = 0,
        private val failure: DeviceReason? = null,
    ) : HealthDriver {

        override fun claimHint(meta: BondedDeviceMeta): Int = claimHintScore

        override suspend fun connect(device: HealthDevice): DeviceSession {
            failure?.let { throw DeviceConnectionException(it, "stub 失败：$it") }
            return FakeHealthSession(device = device)
        }
    }

    /** 假已配对设备来源。 */
    private class FakeBondedSource(
        private val devices: List<BondedDeviceMeta>,
    ) : BondedDeviceSource {

        override suspend fun list(): BondedListing = BondedListing(devices, null)

        override suspend fun metaOf(address: String): BondedDeviceMeta? =
            devices.firstOrNull { meta -> meta.address == address }
    }
}
