package com.gohiking.core.wearable.driver.bt

import com.gohiking.core.wearable.domain.ScannedEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [ScanEndpointCache] —— 「**最近一次扫描到的端点元数据**」缓存（**纯 JVM，不碰 Android**）。
 *
 * 锁住的是四件会直接决定「**扫到了能不能连上**」的事：
 * ① 存入后能查到（**兜底元数据来源**的前提）；
 * ② **TTL 过期即失效**（扫描结果只服务「刚扫完就点某一台」这个窗口）；
 * ③ 地址**大小写不敏感**（MAC 十六进制大小写可能不同）；
 * ④ [ScanEndpointCache.clear] 后查不到（每轮扫描**整体替换**上一次的结果）。
 */
class ScanEndpointCacheTest {

    @Test
    fun `存入后能按地址查到端点`() {
        val cache = ScanEndpointCache()
        cache.put(endpoint(address = "42:57:4C:01:06:3A", name = "XMCTD_06FF"), nowMs = 1_000L)

        val found = cache.find("42:57:4C:01:06:3A", nowMs = 1_000L)

        assertEquals("42:57:4C:01:06:3A", found?.address)
        assertEquals("XMCTD_06FF", found?.name)
        assertEquals(-52, found?.rssi)
        assertEquals("luckring", found?.vendorId)
    }

    @Test
    fun `没存过的地址查不到`() {
        val cache = ScanEndpointCache()

        assertNull(cache.find("42:57:4C:01:06:3A", nowMs = 1_000L))
    }

    @Test
    fun `有效期未满时仍然查得到`() {
        val cache = ScanEndpointCache(ttlMs = 5_000L)
        cache.put(endpoint(address = "42:57:4C:01:06:3A"), nowMs = 1_000L)

        val found = cache.find("42:57:4C:01:06:3A", nowMs = 1_000L + 5_000L - 1L)

        assertEquals("42:57:4C:01:06:3A", found?.address)
    }

    @Test
    fun `有效期满了就查不到`() {
        val cache = ScanEndpointCache(ttlMs = 5_000L)
        cache.put(endpoint(address = "42:57:4C:01:06:3A"), nowMs = 1_000L)

        val found = cache.find("42:57:4C:01:06:3A", nowMs = 1_000L + 5_000L)

        assertNull("⚠ TTL 过期即失效", found)
    }

    @Test
    fun `默认有效期是五分钟`() {
        val cache = ScanEndpointCache()
        cache.put(endpoint(address = "42:57:4C:01:06:3A"), nowMs = 0L)

        // ⚠ 4 分 59 秒还在、5 分钟整失效
        assertEquals("42:57:4C:01:06:3A", cache.find("42:57:4C:01:06:3A", nowMs = 299_999L)?.address)
        assertNull(cache.find("42:57:4C:01:06:3A", nowMs = 300_000L))
    }

    @Test
    fun `地址比较大小写不敏感`() {
        val cache = ScanEndpointCache()
        cache.put(endpoint(address = "42:57:4C:01:06:3A"), nowMs = 1_000L)

        val found = cache.find("42:57:4c:01:06:3a", nowMs = 1_000L)

        assertEquals("42:57:4C:01:06:3A", found?.address)
    }

    @Test
    fun `清空后查不到`() {
        val cache = ScanEndpointCache()
        cache.put(endpoint(address = "42:57:4C:01:06:3A"), nowMs = 1_000L)

        cache.clear()

        assertNull(cache.find("42:57:4C:01:06:3A", nowMs = 1_000L))
    }

    @Test
    fun `同地址再存一次以最新那条为准`() {
        val cache = ScanEndpointCache()
        cache.put(endpoint(address = "42:57:4C:01:06:3A", name = "XMCTD_06FF", rssi = -70), nowMs = 1_000L)
        cache.put(endpoint(address = "42:57:4C:01:06:3A", name = "U-AC3E30", rssi = -40), nowMs = 2_000L)

        val found = cache.find("42:57:4C:01:06:3A", nowMs = 2_000L)

        assertEquals("U-AC3E30", found?.name)
        assertEquals(-40, found?.rssi)
    }

    @Test
    fun `设备级令牌原样带出`() {
        val cache = ScanEndpointCache()
        cache.put(
            endpoint(address = "42:57:4C:01:06:3A").copy(deviceToken = "token-1"),
            nowMs = 1_000L,
        )

        assertEquals("token-1", cache.find("42:57:4C:01:06:3A", nowMs = 1_000L)?.deviceToken)
    }

    /** 造一条扫描端点。 */
    private fun endpoint(
        address: String,
        name: String? = "XMCTD_06FF",
        rssi: Int = -52,
    ) = ScannedEndpoint(
        vendorId = "luckring",
        address = address,
        name = name,
        rssi = rssi,
    )
}
