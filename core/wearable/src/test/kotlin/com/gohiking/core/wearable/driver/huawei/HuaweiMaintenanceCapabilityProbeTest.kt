package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * **service 10（维护 / 文件传输）能力探针** —— 「**表侧放不放行文件下载**」的读法。
 *
 * ## ⭐ 这条探针要回答什么
 *
 * 睡眠数据走 **HiChain 的「维护 / 文件传输」service 10**（命令族 `0x0A`）：
 * 从表里下载 `sleep_state.bin`（文件类型 14）+ `sleep_data.bin`（文件类型 15）
 * ⇒ **纯表侧**（不碰账号、不碰云）
 * ⇒ ⇒ **表侧放不放行 = 官方位图的 `10.10`（`configureMaintenanceGetData`）那一位**
 * ⇒ ⇒ 一条 `0x0103` 就能读出来。
 *
 * ## ⚠⚠ 本测试钉死的红线
 *
 * 1. **只加探针与日志** ⇒ **绝不**声明 [HealthCapability.SLEEP]
 *    （**一个字节的睡眠数据都还没拿到** ⇒ 声明就是谎报 ⇒ PRD 红线）。
 * 2. **service 1 与 7 不变** ⇒ 位序与既有解析**不许**被破坏。
 * 3. **反向验证**：把 service 10 从请求里去掉 ⇒ 正向断言**必须**失效
 *    （否则这条测试就是「怎么都绿」的假测试）。
 */
class HuaweiMaintenanceCapabilityProbeTest {

    // ------------------------------------------------------------------ ① 请求体

    @Test
    fun `能力查询请求体里含 service 10 的三个 commandId`() {
        val payload = HuaweiBusinessCommand.capabilityQueryPayload(
            HuaweiCommandOrder.capabilityEntries(HuaweiCommandOrder.PRIMARY_SERVICES),
        )

        // ⚠ service 10 的条目（**官方顺序表的完整三条**）：
        //   `02 01 0a | 03 03 | 01 09 0a`
        //   （`0x0a` = service 10；`0x01` / `0x09` / `0x0a` = 三个 commandId）
        assertArrayEquals(SERVICE_10_ENTRY_HEX, payload.copyOfRange(payload.size - 8, payload.size))
        // ⚠ 三个 commandId **逐字节**在位（容器 2 字节 + service 1 条目 35 + service 7 条目 32 = 69）
        assertEquals(74, payload.size - 3)
        assertEquals(0x01, payload[74].toInt() and 0xFF) // commandId 1  = configureMaintenance
        assertEquals(0x09, payload[75].toInt() and 0xFF) // commandId 9  = configureMaintenanceInTime
        assertEquals(0x0A, payload[76].toInt() and 0xFF) // commandId 10 = configureMaintenanceGetData
        // ⚠ 容器头：tag = 0x81、条目区字节数 = 75（35 + 32 + 8）
        assertEquals(0x81, payload[0].toInt() and 0xFF)
        assertEquals(75, payload[1].toInt() and 0xFF)
        assertEquals(2 + 75, payload.size)
    }

    @Test
    fun `service 1 与 7 的条目没有被动过`() {
        val payload = HuaweiBusinessCommand.capabilityQueryPayload(
            HuaweiCommandOrder.capabilityEntries(HuaweiCommandOrder.PRIMARY_SERVICES),
        )

        // ⚠ **service 1 = 30 组**（`03 1e`）、**service 7 = 27 组**（`03 1b`）—— 一字未改
        assertArrayEquals(hex("020101031e"), payload.copyOfRange(2, 7))
        assertArrayEquals(hex("020107031b"), payload.copyOfRange(37, 42))
    }

    // ------------------------------------------------------------------ ② 回包解析

    @Test
    fun `回包里 service 10 的位图能解出三个位`() {
        val report = HuaweiCapabilityMap.parseCapabilityReport(maintenanceCapabilityResponse())

        // ⚠ service 10 的位图 = **3 组** ⇒ 与官方列表长度一致 ⇒ **不错位**
        assertEquals(3, report.groups[10])
        assertTrue(report.misaligned.isEmpty())
        // ⚠ 官方表 service 10 = `listOf(1, 9, 10)` ⇒ 第 1/2/3 组 ↔ `10.1` / `10.9` / `10.10`
        assertEquals(true, report.caps["10.1"])
        assertEquals(true, report.caps["10.9"])
        assertEquals(true, report.caps["10.10"])
    }

    @Test
    fun `service 10 的位图全假时那三个位都是 false`() {
        val report = HuaweiCapabilityMap.parseCapabilityReport(
            maintenanceCapabilityResponse(maintenanceBitmap = byteArrayOf(0x00, 0x00, 0x00)),
        )

        assertEquals(3, report.groups[10])
        assertEquals(false, report.caps["10.1"])
        assertEquals(false, report.caps["10.9"])
        assertEquals(false, report.caps["10.10"])
    }

    @Test
    fun `service 10 的官方语义与位序一致`() {
        // ⚠ 官方表（`cot.java` 的 `b(z)`）里 service 10 就这三条 ⇒ 第 3 组 = `10.10`
        assertEquals(listOf(1, 9, 10), HuaweiCommandOrder.OFFICIAL.getValue(10))
        // ⚠ 语义 key（`ckz.java:1249-1271`）
        assertEquals(
            setOf("10.1", "10.9", "10.10"),
            HuaweiCapabilityMap.MAINTENANCE_KEYS,
        )
        assertEquals("10.10", HuaweiCapabilityMap.MAINTENANCE_GET_DATA_KEY)
        assertEquals("可取维护数据", HuaweiCommandOrder.SEMANTICS["10.10"])
    }

    // ------------------------------------------------------------------ ③ 日志

    @Test
    fun `日志里出现 10=3 与 10_10=`() {
        val session = huaweiTestSession(ProbeChannel(maintenanceCapabilityResponse()))
        val report = HuaweiCapabilityMap.parseCapabilityReport(maintenanceCapabilityResponse())

        val text = session.describeOfficialCapabilities(report)

        // ⚠ **位组数**里必须有 service 10 的组数
        assertTrue("日志里没有 10=3：$text", text.contains("10=3"))
        assertTrue("日志里的位组数不对：$text", text.contains("位组数={1=30, 7=27, 10=3}"))
        // ⚠ **关键位**里必须有 service 10 的三个位
        assertTrue("日志里没有 10.1=：$text", text.contains("10.1=true"))
        assertTrue("日志里没有 10.9=：$text", text.contains("10.9=true"))
        assertTrue("日志里没有 10.10=：$text", text.contains("10.10=true"))
        // ⚠ **既有格式不许被破坏**（service 1 / 7 的关键位照旧）
        assertTrue("日志格式变了：$text", text.contains("关键位：1.7=true 1.8=true 7.19=true"))
        assertTrue("日志格式变了：$text", text.contains("7.36=true 7.37=true"))
        assertTrue("日志格式变了：$text", text.contains("错位=[]"))
    }

    // ------------------------------------------------------------------ ④ 真机链路（端到端）

    @Test
    fun `会话探针真的发出 service 10 并解出 10_10`() = runTest {
        val channel = ProbeChannel(maintenanceCapabilityResponse())
        val session = huaweiTestSession(channel)

        val report = session.queryOfficialCapabilities()

        assertNotNull("探针没有拿到回包", report)
        // ⚠ 发出去的请求里**确实**有 service 10 的三个 commandId
        val request = channel.requests.first()
        assertArrayEquals(
            SERVICE_10_ENTRY_HEX,
            request.copyOfRange(request.size - 8, request.size),
        )
        // ⚠ 回包解出了 service 10 的位图
        assertEquals(3, requireNotNull(report).groups[10])
        assertEquals(true, report.caps["10.10"])
        // ⚠ **只问了一轮**（没走「无响应 ⇒ 改问官方那 26 个」的兜底）
        assertEquals(1, channel.requests.size)
    }

    // ------------------------------------------------------------------ ⑤ 安全网

    @Test
    fun `表侧因 service 10 整包拒收时仍能拿到 1 与 7 的位图`() = runTest {
        // ⚠ 假通道：**只回不含 service 10 的请求**（模拟表侧把整包拒了）
        val channel = ProbeChannel(
            responsePlain = responseWithoutService10(),
            replyOnlyWithoutService10 = true,
        )
        val session = huaweiTestSession(channel, deadline = VirtualHuaweiDeadline())

        val report = session.queryOfficialCapabilities()

        assertNotNull("连旧口径都拿不到了", report)
        // ⚠ **既有的 1 / 7 探针没被 service 10 弄坏**
        assertEquals(30, requireNotNull(report).groups[1])
        assertEquals(27, report.groups[7])
        // ⚠ 而 service 10 的位图**压根没回来**（⇒ 不是「false」，是「没有」）
        assertFalse(report.groups.containsKey(10))
        // ⚠ 第一轮问的是含 service 10 的请求、第二轮才是旧口径
        assertEquals(2, channel.requests.size)
        assertTrue(contains(channel.requests[0], SERVICE_10_ENTRY_HEX))
        assertFalse(contains(channel.requests[1], SERVICE_10_ENTRY_HEX))
    }

    // ------------------------------------------------------------------ ⑥ 不谎报

    @Test
    fun `10_10 为真也绝不声明睡眠能力`() {
        val caps = HuaweiCapabilityMap.parseCapabilityReport(maintenanceCapabilityResponse()).caps

        val mapped = HuaweiCapabilityMap.mapToHealthCapabilities(caps)

        // ⚠⚠ **还没拿到任何睡眠数据** ⇒ 声明 [HealthCapability.SLEEP] 就是谎报（PRD 红线）
        assertFalse(mapped.contains(HealthCapability.SLEEP))
        // ⚠ 探针位**只**进日志，不进能力表
        assertEquals(
            setOf(
                HealthCapability.DEVICE_INFO,
                HealthCapability.BATTERY,
                HealthCapability.HEART_RATE,
                HealthCapability.SPO2,
            ),
            mapped,
        )
    }

    // ------------------------------------------------------------------ ⑥ 反向验证

    @Test
    fun `反向验证 把 service 10 从请求里去掉则那三个 commandId 消失`() {
        val without10 = HuaweiBusinessCommand.capabilityQueryPayload(
            HuaweiCommandOrder.capabilityEntries(
                HuaweiCommandOrder.PRIMARY_SERVICES - 10,
            ),
        )

        // ⚠ **去掉 service 10 ⇒ 请求体里没有那三个 commandId** ⇒ ① 的正向断言会红
        assertFalse(
            "去掉 service 10 后请求里仍有 service 10 的条目",
            contains(without10, SERVICE_10_ENTRY_HEX),
        )
        // ⚠ 容器也跟着变短（75 − 8 = 67）
        assertEquals(67, without10[1].toInt() and 0xFF)
        assertEquals(2 + 67, without10.size)
    }

    @Test
    fun `反向验证 回包里没有 service 10 则解不出 10_10`() {
        val report = HuaweiCapabilityMap.parseCapabilityReport(responseWithoutService10())

        // ⚠ 没有 service 10 的位图 ⇒ **没有** `10.10` 这个键 ⇒ ③ 的正向断言会红
        assertFalse(report.caps.containsKey("10.10"))
        assertFalse(report.groups.containsKey(10))
    }

    // ------------------------------------------------------------------ 夹具

    /**
     * **真机形态的 `0x0103` 回包**（含 service 10）。
     *
     * ```
     * 81 4b                       <- 容器（tag=0x81, len=0x4b=75）
     *   02 01 01                   <- serviceId = 1
     *   04 1e <30 字节 0x00/0x01>  <- service 1 的位图（30 组）
     *   02 01 07                   <- serviceId = 7
     *   04 1b <27 字节 0x00/0x01>  <- service 7 的位图（27 组）
     *   02 01 0a                   <- serviceId = 10
     *   04 03 <3 字节 0x00/0x01>   <- service 10 的位图（3 组）
     * ```
     *
     * ⚠ **位图是原始字节**（每字节 `0x00` / `0x01`）⇒ 与真机回包**同形**
     *   （真机样本见 `HuaweiCapabilityMapTest` 的 `CAPABILITY_RESPONSE_HEX`）。
     */
    private fun maintenanceCapabilityResponse(
        maintenanceBitmap: ByteArray = byteArrayOf(0x01, 0x01, 0x01),
    ): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x01)),
                HuaweiTlv(0x04, service1Bitmap()),
                HuaweiTlv(0x02, byteArrayOf(0x07)),
                HuaweiTlv(0x04, service7Bitmap()),
                HuaweiTlv(0x02, byteArrayOf(0x0A)),
                HuaweiTlv(0x04, maintenanceBitmap),
            ),
        )
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
    }

    /** **真机形态的回包，但**没有 service 10（反向验证用）。 */
    private fun responseWithoutService10(): ByteArray {
        val inner = HuaweiTlvCodec.build(
            listOf(
                HuaweiTlv(0x02, byteArrayOf(0x01)),
                HuaweiTlv(0x04, service1Bitmap()),
                HuaweiTlv(0x02, byteArrayOf(0x07)),
                HuaweiTlv(0x04, service7Bitmap()),
            ),
        )
        return HuaweiTlvCodec.build(listOf(HuaweiTlv(0x81, inner)))
    }

    /**
     * **service 1 的位图**（30 组）—— 摆出与真机一致的关键位
     * （下标 1 = commandId 7「取固件版本」、下标 2 = commandId 8「取电量」）。
     */
    private fun service1Bitmap(): ByteArray = ByteArray(30) { index ->
        if (index == 1 || index == 2) 0x01 else 0x00
    }

    /**
     * **service 7 的位图**（27 组）—— 摆出与真机一致的关键位
     * （19 / 23 / 28 / 36 / 37 ⇒ 心率区间 / 心率测量 / 持续心率 / 血氧周期 / 血氧提醒）。
     */
    private fun service7Bitmap(): ByteArray = ByteArray(27) { index ->
        if (index == 9 || index == 12 || index == 15 || index == 21 || index == 22) {
            0x01
        } else {
            0x00
        }
    }

    /**
     * **假通道**：把 `0x0103` 的请求**解出来**（⇒ 断言用）⇒ 再回一份带位图的回答。
     *
     * ⚠ **与生产实现同一条路**：[HuaweiCryptoChannel.encrypt] / [decrypt]
     *   ⇒ 测的是「真发出去的那一帧」，不是「自己拼的字节」。
     *
     * @param replyOnlyWithoutService10 **只回不含 service 10 的请求**
     *   （⇒ 模拟表侧因为多问了一个 service 而**整包拒收**）。
     */
    private class ProbeChannel(
        private val responsePlain: ByteArray,
        private val replyOnlyWithoutService10: Boolean = false,
    ) : HuaweiChannel {

        /** 客户端发来的**明文请求**（`0x0103` 的载荷）。 */
        val requests: MutableList<ByteArray> = mutableListOf()

        private val pending = ArrayDeque<HuaweiFrame>()

        override suspend fun writeFrame(frame: HuaweiFrame) {
            check(frame.command == 0x0103) {
                "意外的命令字：%04x".format(frame.command)
            }
            val plain = HuaweiCryptoChannel.decrypt(HuaweiFakeMinuteChannel.DATA_KEY, frame)
            requests += checkNotNull(plain) { "请求帧解不开" }
            // ⚠ 表侧拒收 ⇒ **这一条不回包**（会话读帧会拿到「通道已关闭」⇒ 视同无响应）
            if (replyOnlyWithoutService10 && contains(plain, SERVICE_10_ENTRY_HEX)) return
            pending += HuaweiCryptoChannel.encrypt(
                dataKey = HuaweiFakeMinuteChannel.DATA_KEY,
                command = 0x0103,
                plainTlvPayload = responsePlain,
                iv = ByteArray(HuaweiCryptoChannel.IV_BYTES) { it.toByte() },
            )
        }

        override suspend fun readFrame(): HuaweiFrame =
            pending.removeFirstOrNull() ?: throw IOException("通道已关闭")

        override fun close() = Unit
    }
}

/**
 * **service 10 的请求条目**（逐字节）：`02 01 0a | 03 03 | 01 09 0a`。
 *
 * ⚠ 这 8 个字节就是「我们到底问了表侧什么」的**证据** ⇒ 逐字节钉死。
 */
private val SERVICE_10_ENTRY_HEX: ByteArray =
    byteArrayOf(0x02, 0x01, 0x0A, 0x03, 0x03, 0x01, 0x09, 0x0A)

/** hex 串 → 字节。 */
private fun hex(text: String): ByteArray {
    val clean = text.filter { !it.isWhitespace() }
    val out = ByteArray(clean.length / 2)
    for (index in out.indices) {
        out[index] = clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
    return out
}

/** 字节数组里**是否包含**另一段字节。 */
private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > haystack.size) return false
    for (start in 0..(haystack.size - needle.size)) {
        var matched = true
        for (offset in needle.indices) {
            if (haystack[start + offset] != needle[offset]) {
                matched = false
                break
            }
        }
        if (matched) return true
    }
    return false
}
