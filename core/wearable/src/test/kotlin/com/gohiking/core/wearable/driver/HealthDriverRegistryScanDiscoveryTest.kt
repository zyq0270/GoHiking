package com.gohiking.core.wearable.driver

import com.gohiking.core.wearable.domain.BondedDeviceKind
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.domain.ScannedEndpoint
import com.gohiking.core.wearable.driver.bt.BondedDeviceMeta
import com.gohiking.core.wearable.driver.bt.BondedDeviceSource
import com.gohiking.core.wearable.driver.bt.BondedListing
import com.gohiking.core.wearable.driver.bt.ScanEndpointCache
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HealthDriverRegistry.discoverScanned] —— **BLE 扫描这条发现来源**的编排行为。
 *
 * 锁住的是四件事：
 * ① **只跑支持扫描的驱动**（不支持的驱动**一次都不调用**）；
 * ② **合并去重**（按地址，**大小写不敏感**）⇒ 保留 **RSSI 最强**的那条；
 * ③ 排序：**(驱动优先级, RSSI 降序)**；
 * ④ ⚠ **结果写进扫描缓存** ⇒ ⇒ 之后查元数据能命中 ⇒ ⇒ **扫到的设备才连得上**；
 * ⑤ **逐个驱动分别兜底**（一个驱动抛异常**不许**拖垮整轮扫描）。
 */
class HealthDriverRegistryScanDiscoveryTest {

    @Test
    fun `不支持扫描的驱动不被调用`() = runTest {
        val plain = StubDriver(vendorId = "plain")
        val scanner = StubDriver(vendorId = "scanner", supportsScanning = true)
        val registry = registryOf(plain, scanner)

        registry.discoverScanned()

        assertEquals(0, plain.scanCount)
        assertEquals(1, scanner.scanCount)
    }

    @Test
    fun `同地址只保留信号最强的那条`() = runTest {
        val scanner = StubDriver(
            vendorId = "scanner",
            supportsScanning = true,
            endpoints = listOf(
                endpoint(address = "42:57:4C:01:06:3A", name = "XMCTD_06FF", rssi = -70),
                endpoint(address = "42:57:4c:01:06:3a", name = "U-AC3E30", rssi = -40),
            ),
        )
        val registry = registryOf(scanner)

        val result = registry.discoverScanned()

        assertEquals(1, result.size)
        assertEquals(-40, result.first().rssi)
        assertEquals("U-AC3E30", result.first().name)
    }

    @Test
    fun `不同地址按信号强弱排序`() = runTest {
        val scanner = StubDriver(
            vendorId = "scanner",
            supportsScanning = true,
            endpoints = listOf(
                endpoint(address = "42:57:4C:01:06:3A", rssi = -70),
                endpoint(address = "42:57:4C:01:06:3B", rssi = -40),
                endpoint(address = "42:57:4C:01:06:3C", rssi = -55),
            ),
        )
        val registry = registryOf(scanner)

        val result = registry.discoverScanned()

        assertEquals(listOf(-40, -55, -70), result.map { it.rssi })
    }

    @Test
    fun `认领提示高的驱动排在前面`() = runTest {
        val low = StubDriver(
            vendorId = "low",
            supportsScanning = true,
            claimHintScore = 0,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3A", rssi = -30)),
        )
        val high = StubDriver(
            vendorId = "high",
            supportsScanning = true,
            claimHintScore = 100,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3B", rssi = -80)),
        )
        val registry = registryOf(low, high)

        val result = registry.discoverScanned()

        // ⚠ 认领提示优先于信号强弱
        assertEquals(listOf("high", "low"), result.map { it.vendorId })
    }

    @Test
    fun `某个驱动扫描失败不影响其它驱动`() = runTest {
        val broken = StubDriver(
            vendorId = "broken",
            supportsScanning = true,
            failure = IllegalStateException("炸了"),
        )
        val good = StubDriver(
            vendorId = "good",
            supportsScanning = true,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3A", rssi = -50)),
        )
        val registry = registryOf(broken, good)

        val result = registry.discoverScanned()

        assertEquals(1, result.size)
        assertEquals("42:57:4C:01:06:3A", result.first().address)
    }

    @Test
    fun `扫描结果写进缓存后查元数据就能命中`() = runTest {
        val scanner = StubDriver(
            vendorId = "scanner",
            supportsScanning = true,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3A", rssi = -50)),
        )
        val cache = ScanEndpointCache()
        val registry = registryOf(scanner, cache = cache)

        registry.discoverScanned()

        val found = cache.find("42:57:4c:01:06:3a", nowMs = NOW_MS)
        assertEquals("42:57:4C:01:06:3A", found?.address)
    }

    @Test
    fun `扫到的设备因为缓存里有元数据所以能连上`() = runTest {
        val scanner = StubDriver(
            vendorId = "scanner",
            supportsScanning = true,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3A", rssi = -50)),
        )
        val cache = ScanEndpointCache()
        val registry = registryOf(scanner, cache = cache)

        registry.discoverScanned()

        // ⚠ 这台设备**不在 bond 列表**里 ⇒ 元数据只能来自扫描缓存 ⇒ 不写缓存就必然连不上
        val session = registry.connect(device(address = "42:57:4C:01:06:3A", vendorId = null))
        assertEquals("scanner", session.vendorId)
    }

    @Test
    fun `没扫过的设备仍然报没配对`() = runTest {
        val scanner = StubDriver(
            vendorId = "scanner",
            supportsScanning = true,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3A", rssi = -50)),
        )
        val cache = ScanEndpointCache()
        val registry = registryOf(scanner, cache = cache)

        registry.discoverScanned()

        val reason = try {
            registry.connect(device(address = "42:57:4C:01:06:3B", vendorId = null))
            null
        } catch (e: DeviceConnectionException) {
            e.reason
        }
        assertEquals(DeviceReason.NOT_PAIRED, reason)
    }

    @Test
    fun `每轮扫描整体替换上一次的结果`() = runTest {
        val scanner = StubDriver(
            vendorId = "scanner",
            supportsScanning = true,
            endpoints = listOf(endpoint(address = "42:57:4C:01:06:3A", rssi = -50)),
        )
        val cache = ScanEndpointCache()
        val registry = registryOf(scanner, cache = cache)

        registry.discoverScanned()
        // ⚠ 第二轮扫不到东西 ⇒ 上一次的结果**不该**还留着
        scanner.endpoints = emptyList()
        val second = registry.discoverScanned()

        assertTrue(second.isEmpty())
        assertNull(cache.find("42:57:4C:01:06:3A", nowMs = NOW_MS))
    }

    // ------------------------------------------------------------------ 辅助

    private fun registryOf(
        vararg drivers: HealthDriver,
        cache: ScanEndpointCache = ScanEndpointCache(),
    ): HealthDriverRegistry = HealthDriverRegistry(
        drivers = drivers.toList(),
        lister = FakeBondedSource(bonded = emptyList(), scanCache = cache),
        clock = { NOW_MS },
        scanCache = cache,
    )

    private fun endpoint(
        address: String,
        name: String? = "XMCTD_06FF",
        rssi: Int = -50,
    ) = ScannedEndpoint(
        vendorId = "scanner",
        address = address,
        name = name,
        rssi = rssi,
    )

    private fun device(address: String, vendorId: String?) = HealthDevice(
        deviceId = "id-$address",
        vendorId = vendorId,
        modelName = "Test Ring",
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

    /** 可编排的假驱动（能开关扫描能力、能抛异常、能换端点）。 */
    private class StubDriver(
        override val vendorId: String,
        override val transport: DeviceTransport = DeviceTransport.GATT,
        override val supportsScanning: Boolean = false,
        private val claimHintScore: Int = 0,
        var endpoints: List<ScannedEndpoint> = emptyList(),
        private val failure: Exception? = null,
    ) : HealthDriver {

        /** scanNearby() 的调用次数。 */
        var scanCount: Int = 0
            private set

        override fun claimHint(meta: BondedDeviceMeta): Int = claimHintScore

        override suspend fun scanNearby(timeoutMs: Long): List<ScannedEndpoint> {
            scanCount++
            failure?.let { throw it }
            return endpoints
        }

        override suspend fun connect(device: HealthDevice): DeviceSession =
            FakeHealthSession(device = device)
    }

    /**
     * 假已配对设备来源（**bond 列表 ∪ 扫描缓存** —— 与真机实现同口径）。
     */
    private class FakeBondedSource(
        private val bonded: List<BondedDeviceMeta>,
        private val scanCache: ScanEndpointCache,
    ) : BondedDeviceSource {

        override suspend fun list(): BondedListing = BondedListing(bonded, null)

        override suspend fun metaOf(address: String): BondedDeviceMeta? {
            bonded.firstOrNull { meta -> meta.address.equals(address, ignoreCase = true) }
                ?.let { return it }
            val endpoint = scanCache.find(address, nowMs = NOW_MS) ?: return null
            return BondedDeviceMeta(
                address = endpoint.address,
                name = endpoint.name,
                kind = BondedDeviceKind.LE_ONLY,
            )
        }
    }

    private companion object {

        /** 固定的「现在」（让缓存时间戳可测）。 */
        const val NOW_MS: Long = 1_700_000_000_000L
    }
}
