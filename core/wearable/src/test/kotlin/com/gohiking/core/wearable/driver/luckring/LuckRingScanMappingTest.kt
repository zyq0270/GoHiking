package com.gohiking.core.wearable.driver.luckring

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 扫描候选 ⇒ 扫描端点**的映射与编排（[LuckRingScanMapping]）的单元测试（**纯 JVM**）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | ⚠ **地址大写归一**（`aa:bb:…` ⇒ `AA:BB:…`） | 去掉 `uppercase()` ⇒ **失败** |
 * | 2 | ⚠ **广播名原样透传**（⚠ **不是身份** ⇒ 不改写、不截断） | 改成大写 / 兜底名 ⇒ **失败** |
 * | 3 | ⚠ **RSSI 原样透传**（不裁剪、不取绝对值） | 改成取绝对值 ⇒ **失败** |
 * | 4 | ⚠ **`deviceToken` = `devId`**（那 4 位 hex） | 改成用地址 / 名字 ⇒ **失败** |
 * | 5 | ⚠ **`devId` 缺失 ⇒ `deviceToken` 为 `null`**（不编一个） | 改成兜底成空串 ⇒ **失败** |
 * | 6 | ⚠ **customerId 不进端点**（⚠ 不引入身份判定） | 塞进 `name` / `deviceToken` ⇒ **失败** |
 * | 7 | ⚠ **`vendorId` = `luckring`**（⚠ 注册表会盖上） | 填成别的 ⇒ **失败** |
 * | 8 | ⚠ **扫不到 ⇒ 空列表**（不抛异常） | 抛异常 ⇒ **失败** |
 * | 9 | ⚠ **扫描失败 ⇒ 空列表**（⚠ **不抛异常**） | 抛异常 ⇒ **失败** |
 * | 10 | ⚠ **取消 ⇒ 原样透传**（⚠ **不许**被当成「扫不到」吞掉） | 吞掉取消 ⇒ **失败** |
 * | 11 | ⚠ **时长原样传给扫描来源**（不写死 12 s / 150 s） | 写死超时 ⇒ **失败** |
 *
 * ## ⚠ 为什么这组测试重要
 *
 * ⚠ **广播是外部输入** ⇒ ⇒ 映射错了就是「**认错设备**」（把别家的戒指当成自己的）
 * ⇒ ⇒ 逐条钉死是红线级要求。
 */
class LuckRingScanMappingTest {

    // ------------------------------------------------------------------ 夹具

    /** 造一个候选（⚠ 参数默认值 = 「什么都不给」⇒ 用来测缺字段的情形）。 */
    private fun candidate(
        address: String = "aa:bb:cc:dd:ee:ff",
        name: String? = "XMCTD_06FF",
        devId: String? = "1A2B",
        customerId: String? = "ABC",
        rssi: Int = -52,
    ): LuckRingScanCandidate = LuckRingScanCandidate(
        address = address,
        name = name,
        devId = devId,
        customerId = customerId,
        companyId = 0x0157,
        batteryPercent = 87,
        charging = true,
        rssi = rssi,
        serviceUuids = listOf(LuckRingScanFilter.SERVICE_UUID),
        manufacturerDataHex = "2b1a00",
    )

    // ------------------------------------------------------------------ ① 映射

    @Test
    fun `地址大写归一`() {
        // ⚠⚠ **反向验证点**：去掉 `uppercase()` ⇒ 这里会红
        val endpoint = LuckRingScanMapping.toEndpoint(candidate(address = "aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", endpoint.address)
    }

    @Test
    fun `广播名原样透传`() {
        // ⚠⚠ **反向验证点**：广播名**原样**（⚠ 大小写不许动、⚠ 不许拿 customerId 顶）
        val endpoint = LuckRingScanMapping.toEndpoint(candidate(name = "XMCTD_06FF"))
        assertEquals("XMCTD_06FF", endpoint.name)
    }

    @Test
    fun `没有广播名时名字为空`() {
        val endpoint = LuckRingScanMapping.toEndpoint(candidate(name = null))
        // ⚠⚠ **反向验证点**：⚠ **不许**拿 customerId 顶（那不是名字）
        assertNull(endpoint.name)
    }

    @Test
    fun `信号强度原样透传`() {
        assertEquals(-52, LuckRingScanMapping.toEndpoint(candidate(rssi = -52)).rssi)
        assertEquals(-7, LuckRingScanMapping.toEndpoint(candidate(rssi = -7)).rssi)
    }

    @Test
    fun `设备令牌取devId`() {
        // ⚠⚠ **反向验证点**：**deviceToken = devId**（那 4 位 hex）
        assertEquals("1A2B", LuckRingScanMapping.toEndpoint(candidate(devId = "1A2B")).deviceToken)
    }

    @Test
    fun `没有devId时设备令牌为空`() {
        // ⚠⚠ **反向验证点**：**不许编一个**（不兜底成空串、不拿地址顶）
        val endpoint = LuckRingScanMapping.toEndpoint(candidate(devId = null))
        assertNull(endpoint.deviceToken)
    }

    @Test
    fun `customerId不进端点`() {
        // ⚠⚠ **反向验证点**：⚠ **不引入任何身份判定** ⇒ customerId 既不进 name 也不进 deviceToken
        val endpoint = LuckRingScanMapping.toEndpoint(candidate(customerId = "ABC"))
        assertEquals("XMCTD_06FF", endpoint.name)
        assertEquals("1A2B", endpoint.deviceToken)
        assertTrue(!endpoint.name.orEmpty().contains("ABC"))
        assertTrue(!endpoint.deviceToken.orEmpty().contains("ABC"))    }

    @Test
    fun `厂商标识填luckring`() {
        // ⚠ 注册表**会盖上**这个值（⇒ 驱动填对即可）
        assertEquals("luckring", LuckRingScanMapping.toEndpoint(candidate()).vendorId)
    }

    // ------------------------------------------------------------------ ② 编排（兜底）

    @Test
    fun `扫不到时返回空列表`() = runTest {
        val endpoints = LuckRingScanMapping.scanToEndpoints(12_000L) { emptyList() }
        assertTrue(endpoints.isEmpty())
    }

    @Test
    fun `扫描失败时返回空列表而不抛异常`() = runTest {
        // ⚠⚠ **反向验证点**：⚠ **不抛异常**（缺权限 / 系统拒绝 ⇒ 一律当「这轮没扫到」）
        val endpoints = LuckRingScanMapping.scanToEndpoints(12_000L) {
            throw IllegalStateException("没有 BLUETOOTH_SCAN 权限")
        }
        assertTrue(endpoints.isEmpty())
    }

    @Test
    fun `取消时原样透传`() = runTest {
        // ⚠⚠ **反向验证点**：⚠ **取消不许被吞掉**（吞掉 ⇒ 上层以为「扫不到」⇒ 状态错乱）
        var thrown: Throwable? = null
        try {
            LuckRingScanMapping.scanToEndpoints(12_000L) {
                throw CancellationException("上游取消")
            }
        } catch (e: CancellationException) {
            thrown = e
        }
        assertEquals("上游取消", thrown?.message)
    }

    @Test
    fun `时长原样传给扫描来源`() = runTest {
        // ⚠⚠ **反向验证点**：⚠ **不许写死超时**（旧坑：150 s / 30 s）
        var received: Long? = null
        LuckRingScanMapping.scanToEndpoints(12_345L) { timeoutMs ->
            received = timeoutMs
            emptyList()
        }
        assertEquals(12_345L, received)
    }

    @Test
    fun `扫到的候选逐条映射成端点`() = runTest {
        val endpoints = LuckRingScanMapping.scanToEndpoints(12_000L) {
            listOf(candidate(address = "aa:bb:cc:dd:ee:ff"), candidate(address = "11:22:33:44:55:66"))
        }
        assertEquals(2, endpoints.size)
        assertEquals("AA:BB:CC:DD:EE:FF", endpoints[0].address)
        assertEquals("11:22:33:44:55:66", endpoints[1].address)
        assertEquals("1A2B", endpoints[0].deviceToken)
    }
}
