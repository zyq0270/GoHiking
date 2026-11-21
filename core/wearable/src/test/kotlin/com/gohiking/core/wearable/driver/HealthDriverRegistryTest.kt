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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [HealthDriverRegistry] —— **探测认领**的行为契约（DEV-DESIGN §9.3 D-92）。
 *
 * 锁住的是「注册表负责**顺序与终止条件**、驱动负责**用自己的服务指纹认领**」这条分工：
 * ① 认领成功即返回（会话的 `vendorId` 被**强制**写成认领者）；
 * ② 驱动抛 `UNSUPPORTED`（「不是我的设备」）⇒ **继续试下一个**；
 * ③ 驱动抛「传输层失败」⇒ **中止本组**、换下一组；
 * ④ 驱动抛**全局阻塞**（权限 / 蓝牙关 / 未配对）⇒ **立刻中止整个探测**；
 * ⑤ 全部驱动都 `UNSUPPORTED` ⇒ `NO_SUPPORTED_DRIVER`；
 * ⑥ 传输层失败且无认领 ⇒ 上报**最后一个失败原因**（不是 `NO_SUPPORTED_DRIVER`）；
 * ⑦ `claimHint` 排序**确定性**（高分先试；同分按 `vendorId` 升序 —— **不依赖注入顺序**）；
 * ⑧ `kind` **剪枝**（LE_ONLY 不试 RFCOMM 组、CLASSIC_ONLY 不试 GATT 组、DUAL / UNKNOWN 两组都试）；
 * ⑨ **失败负缓存**：60 s 内同一地址重复请求直接返回上次结论。
 */
class HealthDriverRegistryTest {

    // ------------------------------------------------------------------ ① 认领成功

    @Test
    fun `认领成功即返回且会话的 vendorId 被强制写成认领者`() = runTest {
        val driver = StubDriver(vendorId = "jring")
        val registry = registryOf(driver)

        val session = registry.connect(device(vendorId = null))

        assertEquals("jring", session.vendorId)
        // ⚠ 会话里的**设备**也要被强制写上 vendorId（认领前是 null）
        assertEquals("jring", session.device.vendorId)
    }

    @Test
    fun `已认领的设备走直连快路径不做探测`() = runTest {
        val driver = StubDriver(vendorId = "jring")
        val lister = FakeBondedSource(listOf(meta()))
        val registry = HealthDriverRegistry(listOf(driver), lister)

        val session = registry.connect(device(vendorId = "jring"))

        assertEquals("jring", session.vendorId)
        // ⚠ 快路径**不查元数据**（不探测）
        assertEquals(0, lister.metaOfCount)
        assertEquals(1, driver.connectCount)
    }

    // ------------------------------------------------- ② UNSUPPORTED ⇒ 试下一个

    @Test
    fun `驱动抛不支持时继续试下一个驱动`() = runTest {
        val order = mutableListOf<String>()
        val notMine = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED, order = order)
        val mine = StubDriver(vendorId = "b", order = order)
        val registry = registryOf(notMine, mine)

        val session = registry.connect(device(vendorId = null))

        assertEquals(listOf("a", "b"), order)
        assertEquals("b", session.vendorId)
    }

    // ------------------------------------------- ③ 传输层失败 ⇒ 中止本组换下一组

    @Test
    fun `传输层失败时中止本组并换到下一组`() = runTest {
        val order = mutableListOf<String>()
        // a、b 同属 GATT 组；c 属 RFCOMM 组
        val failed = StubDriver(vendorId = "a", failure = DeviceReason.DEVICE_NOT_POWERED, order = order)
        val sameGroup = StubDriver(vendorId = "b", order = order)
        val nextGroup = StubDriver(vendorId = "c", transport = DeviceTransport.RFCOMM, order = order)
        val registry = registryOf(failed, sameGroup, nextGroup, kind = BondedDeviceKind.DUAL)

        val session = registry.connect(device(vendorId = null))

        // ⚠ 同组的 b **不被试**（再试只会再吃一次同样的超时）⇒ 直接换到 RFCOMM 组的 c
        assertEquals(listOf("a", "c"), order)
        assertEquals(0, sameGroup.connectCount)
        assertEquals("c", session.vendorId)
    }

    // ---------------------------------------------- ④ 全局阻塞 ⇒ 立刻中止整个探测

    @Test
    fun `权限缺失时立刻中止整个探测并原样上报`() = runTest {
        val order = mutableListOf<String>()
        val blocked = StubDriver(vendorId = "a", failure = DeviceReason.PERMISSION_MISSING, order = order)
        val other = StubDriver(vendorId = "b", order = order)
        val registry = registryOf(blocked, other)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.PERMISSION_MISSING, reason)
        assertEquals(listOf("a"), order)
        assertEquals(0, other.connectCount)
    }

    @Test
    fun `蓝牙关闭时立刻中止整个探测并原样上报`() = runTest {
        val order = mutableListOf<String>()
        val blocked = StubDriver(vendorId = "a", failure = DeviceReason.ADAPTER_OFF, order = order)
        val other = StubDriver(vendorId = "b", order = order)
        val registry = registryOf(blocked, other)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.ADAPTER_OFF, reason)
        assertEquals(0, other.connectCount)
    }

    @Test
    fun `未配对时立刻中止整个探测并原样上报`() = runTest {
        val order = mutableListOf<String>()
        val blocked = StubDriver(vendorId = "a", failure = DeviceReason.NOT_PAIRED, order = order)
        val other = StubDriver(vendorId = "b", order = order)
        val registry = registryOf(blocked, other)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.NOT_PAIRED, reason)
        assertEquals(0, other.connectCount)
    }

    // ----------------------------------------- ⑤ 全部不支持 ⇒ NO_SUPPORTED_DRIVER

    @Test
    fun `全部驱动都不认领时上报没有驱动认领`() = runTest {
        val order = mutableListOf<String>()
        val a = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED, order = order)
        val b = StubDriver(vendorId = "b", failure = DeviceReason.UNSUPPORTED, order = order)
        val registry = registryOf(a, b)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.NO_SUPPORTED_DRIVER, reason)
        assertEquals(listOf("a", "b"), order)
    }

    // ------------------------------- ⑥ 传输层失败且无认领 ⇒ 上报最后一个失败原因

    @Test
    fun `传输层失败且没有驱动认领时上报最后一个失败原因`() = runTest {
        val order = mutableListOf<String>()
        val a = StubDriver(vendorId = "a", failure = DeviceReason.DEVICE_NOT_POWERED, order = order)
        val c = StubDriver(
            vendorId = "c",
            transport = DeviceTransport.RFCOMM,
            failure = DeviceReason.HOST_OCCUPIED,
            order = order,
        )
        val registry = registryOf(a, c, kind = BondedDeviceKind.DUAL)

        val reason = expectFailure { registry.connect(device(vendorId = null)) }

        // ⚠ 不是 NO_SUPPORTED_DRIVER（没人认领过）⇒ 上报**更具体**的那个失败原因
        assertEquals(DeviceReason.HOST_OCCUPIED, reason)
    }

    // ------------------------------------------------------ ⑦ claimHint 排序确定性

    @Test
    fun `认领提示高的先试`() = runTest {
        val order = mutableListOf<String>()
        // ⚠ 两个驱动都「不是我的设备」⇒ 都会被试 ⇒ 才能看出**顺序**
        val low = StubDriver(vendorId = "z", claimHintScore = 0, failure = DeviceReason.UNSUPPORTED, order = order)
        val high = StubDriver(vendorId = "a", claimHintScore = 100, failure = DeviceReason.UNSUPPORTED, order = order)
        val registry = registryOf(low, high)

        expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(listOf("a", "z"), order)
    }

    @Test
    fun `认领提示相同则按厂商标识升序试`() = runTest {
        val order = mutableListOf<String>()
        val z = StubDriver(vendorId = "z", claimHintScore = 50, failure = DeviceReason.UNSUPPORTED, order = order)
        val a = StubDriver(vendorId = "a", claimHintScore = 50, failure = DeviceReason.UNSUPPORTED, order = order)
        val m = StubDriver(vendorId = "m", claimHintScore = 50, failure = DeviceReason.UNSUPPORTED, order = order)
        val registry = registryOf(z, a, m)

        expectFailure { registry.connect(device(vendorId = null)) }

        // ⚠ 与**注入顺序**无关（这里注入顺序是 z,a,m ⇒ 排序后必须是 a,m,z）
        assertEquals(listOf("a", "m", "z"), order)
    }

    // ------------------------------------------------------------ ⑧ kind 剪枝

    @Test
    fun `仅低功耗设备不试 RFCOMM 驱动`() = runTest {
        val order = mutableListOf<String>()
        val rfcomm = StubDriver(vendorId = "r", transport = DeviceTransport.RFCOMM, order = order)
        val registry = registryOf(rfcomm, kind = BondedDeviceKind.LE_ONLY)

        expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(0, rfcomm.connectCount)
    }

    @Test
    fun `仅经典蓝牙设备不试 GATT 驱动`() = runTest {
        val order = mutableListOf<String>()
        val gatt = StubDriver(vendorId = "g", transport = DeviceTransport.GATT, order = order)
        val registry = registryOf(gatt, kind = BondedDeviceKind.CLASSIC_ONLY)

        expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(0, gatt.connectCount)
    }

    @Test
    fun `双模设备两组都试`() = runTest {
        val order = mutableListOf<String>()
        val gatt = StubDriver(
            vendorId = "g",
            transport = DeviceTransport.GATT,
            failure = DeviceReason.UNSUPPORTED,
            order = order,
        )
        val rfcomm = StubDriver(
            vendorId = "r",
            transport = DeviceTransport.RFCOMM,
            failure = DeviceReason.UNSUPPORTED,
            order = order,
        )
        val registry = registryOf(gatt, rfcomm, kind = BondedDeviceKind.DUAL)

        expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(1, gatt.connectCount)
        assertEquals(1, rfcomm.connectCount)
    }

    @Test
    fun `类型未知时两组都试`() = runTest {
        val order = mutableListOf<String>()
        val gatt = StubDriver(
            vendorId = "g",
            transport = DeviceTransport.GATT,
            failure = DeviceReason.UNSUPPORTED,
            order = order,
        )
        val rfcomm = StubDriver(
            vendorId = "r",
            transport = DeviceTransport.RFCOMM,
            failure = DeviceReason.UNSUPPORTED,
            order = order,
        )
        val registry = registryOf(gatt, rfcomm, kind = BondedDeviceKind.UNKNOWN)

        expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(1, gatt.connectCount)
        assertEquals(1, rfcomm.connectCount)
    }

    // ------------------------------------------------------------ ⑨ 失败负缓存

    @Test
    fun `失败负缓存让同一地址的重复请求直接返回上次结论`() = runTest {
        var now = 1_000L
        val order = mutableListOf<String>()
        val driver = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED, order = order)
        val registry = HealthDriverRegistry(
            drivers = listOf(driver),
            lister = FakeBondedSource(listOf(meta())),
            clock = { now },
        )

        val first = expectFailure { registry.connect(device(vendorId = null)) }
        val second = expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(DeviceReason.NO_SUPPORTED_DRIVER, first)
        assertEquals(DeviceReason.NO_SUPPORTED_DRIVER, second)
        // ⚠ 第二次**没有再连**（负缓存命中 ⇒ 不吃探测耗时）
        assertEquals(1, driver.connectCount)
    }

    @Test
    fun `失败负缓存过期后重新探测`() = runTest {
        var now = 1_000L
        val driver = StubDriver(vendorId = "a", failure = DeviceReason.UNSUPPORTED)
        val registry = HealthDriverRegistry(
            drivers = listOf(driver),
            lister = FakeBondedSource(listOf(meta())),
            clock = { now },
        )

        expectFailure { registry.connect(device(vendorId = null)) }
        now += 61_000L // 超过 60 s
        expectFailure { registry.connect(device(vendorId = null)) }

        assertEquals(2, driver.connectCount)
    }

    @Test
    fun `认领成功不被负缓存`() = runTest {
        var now = 1_000L
        val driver = StubDriver(vendorId = "a")
        val registry = HealthDriverRegistry(
            drivers = listOf(driver),
            lister = FakeBondedSource(listOf(meta())),
            clock = { now },
        )

        registry.connect(device(vendorId = null))
        registry.connect(device(vendorId = null))

        // ⚠ **成功必须真连**（缓存成功会挡住「设备刚上电」这种真实恢复）
        assertEquals(2, driver.connectCount)
    }

    // ------------------------------------------------------------------ 发现

    @Test
    fun `发现只读已配对设备且 vendorId 尚未认领`() = runTest {
        val registry = registryOf(StubDriver(vendorId = "jring"))

        val result = registry.discover()

        assertEquals(1, result.devices.size)
        val device = result.devices.first()
        assertNull("尚未认领 ⇒ vendorId 必须是 null", device.vendorId)
        assertEquals("Test Device", device.modelName)
        assertEquals("AA:BB:CC:DD:EE:01", device.identity?.address)
        assertTrue(device.capabilities.isEmpty())
        assertNull(result.failure)
    }

    @Test
    fun `发现透传列举失败原因`() = runTest {
        val registry = HealthDriverRegistry(
            drivers = listOf(StubDriver(vendorId = "jring")),
            lister = FakeBondedSource(emptyList(), failure = DeviceReason.NOT_PAIRED),
        )

        val result = registry.discover()

        assertTrue(result.devices.isEmpty())
        assertEquals(DeviceReason.NOT_PAIRED, result.failure)
    }

    @Test
    fun `设备标识只按地址派生与认领前后一致`() = runTest {
        val registry = registryOf(StubDriver(vendorId = "jring"))

        val listed = registry.discover().devices.first()
        val session = registry.connect(listed)

        // ⚠ 认领前后必须是**同一个 id** ⇒ 不能把厂商标识掺进 id
        assertEquals(listed.deviceId, session.device.deviceId)
    }

    @Test
    fun `vendorIds 列出全部已注册厂商`() {
        val registry = registryOf(StubDriver(vendorId = "jring"), StubDriver(vendorId = "huawei"))

        assertEquals(setOf("jring", "huawei"), registry.vendorIds)
    }

    @Test
    fun `driverFor 命中返回对应驱动未命中返回 null`() {
        val jring = StubDriver(vendorId = "jring")
        val registry = registryOf(jring)

        assertEquals(jring, registry.driverFor("jring"))
        assertNull(registry.driverFor("huawei"))
    }

    // ------------------------------------------------------------------ 辅助

    private fun registryOf(
        vararg drivers: HealthDriver,
        kind: BondedDeviceKind = BondedDeviceKind.LE_ONLY,
    ): HealthDriverRegistry = HealthDriverRegistry(
        drivers = drivers.toList(),
        lister = FakeBondedSource(listOf(meta(kind = kind))),
    )

    private fun meta(kind: BondedDeviceKind = BondedDeviceKind.LE_ONLY) = BondedDeviceMeta(
        address = "AA:BB:CC:DD:EE:01",
        name = "Test Device",
        kind = kind,
    )

    private fun device(
        address: String = "AA:BB:CC:DD:EE:01",
        vendorId: String?,
    ) = HealthDevice(
        deviceId = "id-$address",
        vendorId = vendorId,
        modelName = "Test Device",
        identity = DeviceIdentity(
            address = address,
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

    /** 可编排的假驱动（能抛指定原因、能记调用顺序）。 */
    private class StubDriver(
        override val vendorId: String,
        override val transport: DeviceTransport = DeviceTransport.GATT,
        private val claimHintScore: Int = 0,
        private val failure: DeviceReason? = null,
        private val order: MutableList<String>? = null,
    ) : HealthDriver {

        /** connect() 的调用次数。 */
        var connectCount: Int = 0
            private set

        override fun claimHint(meta: BondedDeviceMeta): Int = claimHintScore

        override suspend fun connect(device: HealthDevice): DeviceSession {
            connectCount++
            order?.add(vendorId)
            failure?.let { throw DeviceConnectionException(it, "stub 失败：$it") }
            return FakeHealthSession(device = device)
        }
    }

    /** 假已配对设备来源（可数 `metaOf` 的调用次数）。 */
    private class FakeBondedSource(
        private val devices: List<BondedDeviceMeta>,
        private val failure: DeviceReason? = null,
    ) : BondedDeviceSource {

        /** metaOf() 的调用次数（断言「快路径不探测」用）。 */
        var metaOfCount: Int = 0
            private set

        override suspend fun list(): BondedListing = BondedListing(devices, failure)

        override suspend fun metaOf(address: String): BondedDeviceMeta? {
            metaOfCount++
            return devices.firstOrNull { it.address == address }
        }
    }
}
