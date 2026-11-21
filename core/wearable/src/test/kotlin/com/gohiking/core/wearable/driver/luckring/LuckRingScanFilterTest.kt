package com.gohiking.core.wearable.driver.luckring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **LuckRing 的 BLE 扫描判据**（[LuckRingScanFilter]）的单元测试（**纯 JVM**、零 Android 依赖）。
 *
 * ## ⭐ 这组测试要钉死什么
 *
 * | # | 钉死的点 | 反向验证（改了就会红） |
 * |---|---|---|
 * | 1 | **service UUID 列表的第 0 项** == F618 ⇒ 接受 | 改成「列表里包含 F618」⇒ **失败** |
 * | 2 | ⚠ **第 1 项**匹配 ⇒ **拒绝**（照厂商口径：只认第 0 项） | 改成「包含即接受」⇒ **失败** |
 * | 3 | **UUID 大小写不敏感** | 改成大小写敏感 ⇒ **失败** |
 * | 4 | ⚠ **厂商数据条目数 ≠ 1 ⇒ 拒绝**（0 与 2 都拒） | 改成「≥ 0 都接受」⇒ **失败** |
 * | 5 | **service UUID 列表为空 ⇒ 拒绝** | 改成空列表当命中 ⇒ **失败** |
 * | 6 | ⚠ **devId = 载荷 `[0..1]`**（**小端**、**4 位大写 hex**） | 改偏移 / 改字节序 ⇒ **失败** |
 * | 7 | ⚠ **devId 载荷不足 2 字节 ⇒ `null`** | 改成越界抛异常 ⇒ **失败** |
 * | 8 | ⚠ **customerId = 载荷 `[11..13]`**（3 个可打印 ASCII） | 改偏移 ⇒ **失败** |
 * | 9 | ⚠ **customerId 非可打印 ASCII ⇒ `null`**（**不是名字**！不糊乱码） | 改成返回乱码 ⇒ **失败** |
 * | 10 | ⚠ **电量 = company-id 的**低**字节**（⚠ **不在载荷里**） | 改成从载荷取 ⇒ **失败** |
 * | 11 | ⚠ **充电 = company-id 的**高**字节**（⚠ **不在载荷里**） | 改成从载荷取 ⇒ **失败** |
 * | 12 | ⚠ **广播名尾部 `_XXXX` = 4 位十六进制**（`XMCTD_06FF` ⇒ `06FF`） | 改长度 / 改分隔符 ⇒ **失败** |
 * | 13 | ⚠ **MAC 尾部 = 末 4 位十六进制**（`C0:49:EF:12:06:FF` ⇒ `06FF`） | 改长度 ⇒ **失败** |
 * | 14 | ⚠ **名尾 == mac 尾 ⇒ 判定「名字由 MAC 派生」**（**只读诊断**） | 反过来比较 ⇒ **失败** |
 * | 15 | ⚠ **判定不出来 ⇒ `null`**（名字没 `_XXXX` / MAC 非法） | 糊成 `false` ⇒ **失败** |
 * | 16 | ⚠ **候选保留 devId / customerId / companyId / 电量 / 充电** | 合并或删字段 ⇒ **失败** |
 *
 * ## ⚠⚠ 偏移是「**待真机核对**」的（不是「已证实」的）
 *
 * ⚠ 本组测试钉的是 **gen-9 核实口径**（`jadx -m simple` 反编译）：
 * `[0..1]`=devId、`[2..10]`=SDK 不读、`[11..13]`=customerId、`[14]`=未知、`[15..16]`=devType；
 * ⚠ **电量 / 充电在 company-id 的 2 字节里**（低字节=电量 %，高字节=充电）⇒ **不在载荷里**。
 *
 * ⚠⚠ **这份口径取代了早先 brief 的偏移**（那份把 `[11..13]` 当设备名、把电量 / 充电
 * 当载荷字节 ⇒ **都已被 gen-9 核实推翻**）⇒ ⇒ **别再按旧口径读**。
 *
 * ⚠ **仍未证实的点**（⇒ ⇒ 全部**待真机核对**）：devId 的**字节序**（本实现按小端）、
 * customerId 的**字符集**（本实现按可打印 ASCII）、company-id 两个字节的**确切语义**
 * （本实现按「低字节=电量 %、高字节=充电，且非 0 即充电」）。
 *
 * ⚠⚠ **真机事实**：广播名 = `XMCTD_06FF`（**10 字符**）⇒ ⇒ **设备名 = 广播名**（唯一来源）
 * ⇒ ⇒ 厂商数据里**没有名字**（用例 8/9 钉的就是这条：那是 customerId）。
 */
class LuckRingScanFilterTest {

    // ------------------------------------------------------------------ 夹具

    /** LuckRing 的 service UUID（**小写规范形式**）。 */
    private val serviceUuid: String = LuckRingScanFilter.SERVICE_UUID

    /**
     * **造一份厂商数据**（**gen-9 布局**）。
     *
     * @param devIdBytes devId 的 2 字节（放在 `[0..1]`；`null` ⇒ 不放）。
     * @param customerIdBytes customerId 的 3 字节（放在 `[11..13]`；`null` ⇒ 不放）。
     * @param totalSize 总长度（⚠ **可以小于偏移** ⇒ 用来测「字节不足」）。
     */
    private fun manufacturerData(
        devIdBytes: ByteArray? = null,
        customerIdBytes: ByteArray? = null,
        totalSize: Int = 20,
    ): ByteArray {
        val bytes = ByteArray(totalSize)
        if (devIdBytes != null && totalSize > 0) {
            val room = minOf(devIdBytes.size, totalSize)
            devIdBytes.copyInto(bytes, destinationOffset = 0, endIndex = room)
        }
        if (customerIdBytes != null && totalSize > 11) {
            // ⚠ 数组可能**故意**比字段区间短 ⇒ 只塞得下多少塞多少（⇒ 越界用例也能造）
            val room = minOf(customerIdBytes.size, totalSize - 11)
            customerIdBytes.copyInto(bytes, destinationOffset = 11, endIndex = room)
        }
        return bytes
    }

    // ------------------------------------------------------------------ ① accept

    @Test
    fun `服务UUID在第零项时接受`() {
        // ⚠⚠ **反向验证点**：判据是「第 0 项」⇒ 改成「列表里包含」这里仍会红（用例 ②）
        assertTrue(LuckRingScanFilter.accept(listOf(serviceUuid), 1))
    }

    @Test
    fun `服务UUID只在第一项时拒绝`() {
        // ⚠⚠ **反向验证点**：厂商只认第 0 项 ⇒ 第 1 项匹配**必须拒绝**
        val uuids = listOf("0000180d-0000-1000-8000-00805f9b34fb", serviceUuid)
        assertFalse(LuckRingScanFilter.accept(uuids, 1))
    }

    @Test
    fun `服务UUID大小写不敏感`() {
        val upper = serviceUuid.uppercase()
        assertTrue(LuckRingScanFilter.accept(listOf(upper), 1))
        // ⚠ 反向验证点：改成大小写敏感 ⇒ 本用例必红
        assertFalse(upper == serviceUuid)
    }

    @Test
    fun `厂商数据条目数不是一则拒绝`() {
        assertFalse(LuckRingScanFilter.accept(listOf(serviceUuid), 0))
        assertFalse(LuckRingScanFilter.accept(listOf(serviceUuid), 2))
        // ⚠ 反向验证点：改成「> 0 都接受」⇒ 本用例必红
        assertTrue(LuckRingScanFilter.accept(listOf(serviceUuid), 1))
    }

    @Test
    fun `服务UUID列表为空则拒绝`() {
        assertFalse(LuckRingScanFilter.accept(emptyList(), 1))
    }

    @Test
    fun `服务UUID常量等于F618`() {
        assertEquals("0000f618-0000-1000-8000-00805f9b34fb", serviceUuid)
    }

    // ------------------------------------------------------------------ ② devId（载荷 [0..1]）

    @Test
    fun `devId取载荷前两个字节并按小端拼成四位大写hex`() {
        // ⚠⚠ **反向验证点**：小端（b0 | b1<<8）⇒ `2B 1A` ⇒ `1A2B`
        val data = manufacturerData(devIdBytes = byteArrayOf(0x2B, 0x1A))
        assertEquals("1A2B", LuckRingScanFilter.devIdFrom(data))
    }

    @Test
    fun `devId补齐四位大写hex`() {
        val data = manufacturerData(devIdBytes = byteArrayOf(0x01, 0x00))
        assertEquals("0001", LuckRingScanFilter.devIdFrom(data))
    }

    @Test
    fun `devId载荷不足两字节时返回空`() {
        assertNull(LuckRingScanFilter.devIdFrom(ByteArray(0)))
        assertNull(LuckRingScanFilter.devIdFrom(byteArrayOf(0x2B)))
    }

    // ------------------------------------------------------------------ ③ customerId（载荷 [11..13]）

    @Test
    fun `customerId取载荷第十一到第十三位`() {
        val data = manufacturerData(customerIdBytes = "ABC".toByteArray(Charsets.US_ASCII))
        assertEquals("ABC", LuckRingScanFilter.customerIdFrom(data))
    }

    @Test
    fun `customerId载荷不足时返回空`() {
        // ⚠ 长度 13 ⇒ 下标 13 越界（customerId 要 [11..13] 共 3 字节）
        val data = manufacturerData(customerIdBytes = "ABC".toByteArray(Charsets.US_ASCII), totalSize = 13)
        assertNull(LuckRingScanFilter.customerIdFrom(data))
    }

    @Test
    fun `customerId不是可打印ASCII时返回空`() {
        // ⚠⚠ **反向验证点**：⚠ **它不是名字** ⇒ ⇒ 非可打印字节必须判 `null`（**不许糊乱码**）
        val data = manufacturerData(customerIdBytes = byteArrayOf(0x00, 0x41, 0x42))
        assertNull(LuckRingScanFilter.customerIdFrom(data))
    }

    // ------------------------------------------------------------------ ④ 电量 / 充电（company-id）

    @Test
    fun `电量取companyId的低字节`() {
        // ⚠⚠ **反向验证点**：⚠ 电量**不在载荷里** ⇒ 在 company-id 的低字节（0x57 = 87）
        assertEquals(87, LuckRingScanFilter.batteryPercentFrom(0x0057))
        assertEquals(255, LuckRingScanFilter.batteryPercentFrom(0x00FF))
    }

    @Test
    fun `充电取companyId的高字节`() {
        // ⚠ 高字节非 0 ⇒ 正在充电（⚠ 取值口径待真机核对）
        assertFalse(LuckRingScanFilter.chargingFrom(0x0057))
        assertTrue(LuckRingScanFilter.chargingFrom(0x0157))
    }

    // ------------------------------------------------------------------ ⑤ 名字尾部（真机口径）

    @Test
    fun `广播名尾部取下划线后的四位十六进制`() {
        // ⚠⚠ **真机实测名**（10 字符）⇒ 尾部 = `06FF`
        assertEquals("06FF", LuckRingScanFilter.advertisedNameTail("XMCTD_06FF"))
    }

    @Test
    fun `广播名尾部大小写归一`() {
        assertEquals("06FF", LuckRingScanFilter.advertisedNameTail("xmctd_06ff"))
    }

    @Test
    fun `广播名没有下划线时尾部返回空`() {
        assertNull(LuckRingScanFilter.advertisedNameTail("XMCTD"))
        assertNull(LuckRingScanFilter.advertisedNameTail(null))
    }

    @Test
    fun `广播名尾部不是四位时返回空`() {
        // ⚠ 反向验证点：长度必须**精确等于 4** ⇒ 3 位 / 5 位都判不了
        assertNull(LuckRingScanFilter.advertisedNameTail("XMCTD_06F"))
        assertNull(LuckRingScanFilter.advertisedNameTail("XMCTD_06FFF"))
    }

    @Test
    fun `广播名尾部不是十六进制时返回空`() {
        assertNull(LuckRingScanFilter.advertisedNameTail("XMCTD_ZZZZ"))
    }

    @Test
    fun `MAC尾部取末四位十六进制`() {
        assertEquals("06FF", LuckRingScanFilter.macTailHex("C0:49:EF:12:06:FF"))
        // ⚠ 容忍横杠与大小写
        assertEquals("06FF", LuckRingScanFilter.macTailHex("c0-49-ef-12-06-ff"))
    }

    @Test
    fun `MAC尾部取不到时返回空`() {
        // ⚠ 不足 4 位十六进制 ⇒ 取不到尾部
        assertNull(LuckRingScanFilter.macTailHex("06:F"))
        // ⚠ 不是十六进制 ⇒ 取不到尾部
        assertNull(LuckRingScanFilter.macTailHex("ZZ:ZZ"))
        assertNull(LuckRingScanFilter.macTailHex(""))
    }

    // ------------------------------------------------------------------ ⑥ 名尾 vs MAC 尾（只读诊断）

    @Test
    fun `名尾与MAC尾一致时判定为MAC派生`() {
        // ⚠⚠ **反向验证点**：一致 ⇒ 「名字由 MAC 派生」⇒ 地址稳定 ⇒ deviceId 不漂
        assertEquals(true, LuckRingScanFilter.nameDerivedFromMac("XMCTD_06FF", "C0:49:EF:12:06:FF"))
    }

    @Test
    fun `名尾与MAC尾不一致时判定为非MAC派生`() {
        assertEquals(false, LuckRingScanFilter.nameDerivedFromMac("XMCTD_06FF", "C0:49:EF:12:12:34"))
    }

    @Test
    fun `判定不出来时返回空`() {
        // ⚠ 名字里没有 `_XXXX` ⇒ 无法判定（**不许糊成 false**）
        assertNull(LuckRingScanFilter.nameDerivedFromMac("XMCTD", "C0:49:EF:12:06:FF"))
        // ⚠ MAC 非法 ⇒ 无法判定
        assertNull(LuckRingScanFilter.nameDerivedFromMac("XMCTD_06FF", "ZZ"))
    }

    // ------------------------------------------------------------------ ⑦ 候选：gen-9 各字段都留着

    @Test
    fun `候选保留devId与customerId与companyId`() {
        val candidate = LuckRingScanCandidate(
            address = "C0:49:EF:12:06:FF",
            name = "XMCTD_06FF",
            devId = "1A2B",
            customerId = "ABC",
            companyId = 0x0157,
            batteryPercent = 87,
            charging = true,
            rssi = -52,
            serviceUuids = listOf(LuckRingScanFilter.SERVICE_UUID),
            manufacturerDataHex = "2b1a00",
        )
        // ⚠⚠ **反向验证点**：devId / customerId / companyId **必须分开存**
        assertEquals("1A2B", candidate.devId)
        assertEquals("ABC", candidate.customerId)
        assertEquals(0x0157, candidate.companyId)
        assertEquals(87, candidate.batteryPercent)
        assertEquals(true, candidate.charging)
        // ⚠ 设备名**只有广播名这一个来源**
        assertEquals("XMCTD_06FF", candidate.name)
    }

    @Test
    fun `候选没有广播名时名字为空`() {
        val candidate = LuckRingScanCandidate(
            address = "C0:49:EF:12:06:FF",
            name = null,
            devId = "1A2B",
            customerId = null,
            companyId = 0x0057,
            batteryPercent = 87,
            charging = false,
            rssi = -52,
            serviceUuids = emptyList(),
            manufacturerDataHex = "",
        )
        // ⚠⚠ **反向验证点**：厂商数据里**没有名字** ⇒ ⇒ 名字只能是 `null`（**不许拿 customerId 顶**）
        assertNull(candidate.name)
        assertNull(candidate.customerId)
    }
}
