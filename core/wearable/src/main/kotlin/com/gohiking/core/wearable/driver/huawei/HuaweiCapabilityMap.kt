package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.HealthCapability

/**
 * **华为能力位图**（`0x0103` 的响应）解析 + **能力映射**。
 *
 * ## 响应结构（TLV 父节点 → 子节点列表 → 每个子节点两个字段）
 *
 * ```
 * TLV(父)
 *   ├─ TLV(子, service 1)
 *   │    ├─ TLV(0x02) = serviceId（1 字节）
 *   │    └─ TLV(0x04) = 位图串（**hex 字符串**，ASCII）
 *   └─ TLV(子, service 2) …
 * ```
 *
 * - **每 2 个 hex 字符 = 1 个 commandId 的支持位**；值 `01` = **支持**。
 * - ⚠ **第 i 位对应哪个 commandId ⇒ 由官方顺序表决定**
 *   （[HuaweiCommandOrder.OFFICIAL]，来自华为 App 的 `cot.java`）
 *   ⇒ **按下标映射**：`位图第 i 组` ↔ `ORDER[serviceId][i]`。
 *   ⚠ **不是**「bit 序号 = commandId 值」—— 实现时**必须照抄列表顺序**（列表尾部是乱序的）。
 *
 * ## ⭐ 真机回包形态（2026-11-19 实测，华为手表 GT 3 Pro，`0x0103` 明文 69 字节）
 *
 * ```
 * 81 43                        <- 容器（tag=0x81, len=0x43=67）
 *   02 01 01                   <- serviceId = 1
 *   04 1e <30 字节 0x00/0x01>  <- service 1 的位图（30 组）
 *   02 01 07                   <- serviceId = 7
 *   04 1b <27 字节 0x00/0x01>  <- service 7 的位图（27 组）
 * ```
 *
 * - ⚠ **真机的形态 = `0x81` 容器内部 `0x02`(serviceId) / `0x04`(位图) 兄弟交替**
 *   ⇒ **容器里没有「子节点壳」**（不像上面那张结构图）⇒ 解析时要把**容器值再当一层 TLV 展开**。
 * - ⚠ **位图是原始字节**（每字节 `0x00`/`0x01`），**不是** hex 字符串（ASCII）
 *   ⇒ [bitmapText] 两种都认（原始字节 ⇒ **每字节 = 1 个 commandId**）。
 * - ✅ **组数刚好对齐官方表**：service 1 = 30 组、service 7 = 27 组
 *   ⇒ [parseCapabilityReport] 的 `misaligned` 为空 ⇒ **位序可信**。
 * - ✅ 该样本映射出的能力恰好是 **设备信息 / 电量 / 心率 / 血氧**
 *   ⇒ ⚠ **官方位图里没有步数 / 距离 / 卡路里的对应位** ⇒ 那三项**不声明**（绝不谎报）。
 *   样本见 `HuaweiCapabilityMapTest` 的 `CAPABILITY_RESPONSE_HEX`（**逐字节复核过**）。
 *
 * ## 能力映射（我们的 [HealthCapability] ← 官方位图 key）
 *
 * | 我们的能力 | 官方位图 key | 官方语义（`ckz.java`） |
 * |---|---|---|
 * | [HealthCapability.HEART_RATE] | `7.23` / `7.28` / `7.19` | 心率测量开关 / 持续心率 / 心率区间 |
 * | [HealthCapability.SPO2] | `7.36` / `7.37` | 血氧周期测量 / 血氧偏低提醒 |
 * | [HealthCapability.BATTERY] | `1.8` | 取电量 |
 * | [HealthCapability.DEVICE_INFO] | `1.7` | 取固件版本 |
 *
 * ⚠ **口径：任一关键位为真 ⇒ 该能力可用；全假 ⇒ 不声明**
 * ⇒ **绝不谎报能力**（PRD 红线）。
 *
 * ## ⭐ service 10（维护 / 文件传输）= **探针**，**不是**能力
 *
 * | 官方位图 key | 官方语义（`ckz.java:1249-1271`） |
 * |---|---|
 * | `10.1` | `configureMaintenance`（支持维护 / 文件传输通道） |
 * | `10.9` | `configureMaintenanceInTime`（维护及时性） |
 * | `10.10` | ⭐ `configureMaintenanceGetData`（**可取维护数据**） |
 *
 * ⚠⚠ **只加映射与日志**：**绝不**据此声明任何 [HealthCapability]
 * （睡眠数据**一个字节都还没拿到** ⇒ 声明就是谎报 ⇒ PRD 红线）。
 */
object HuaweiCapabilityMap {

    /** 子节点里 **serviceId** 的 TLV 标签。 */
    const val TAG_SERVICE_ID: Int = 0x02

    /** 子节点里 **位图串**的 TLV 标签。 */
    const val TAG_BITMAP: Int = 0x04

    /** 心率的关键位（`serviceId.commandId`）。 */
    val HEART_RATE_KEYS: Set<String> = setOf("7.23", "7.28", "7.19")

    /** 血氧的关键位。 */
    val SPO2_KEYS: Set<String> = setOf("7.36", "7.37")

    /** 电量的关键位。 */
    val BATTERY_KEYS: Set<String> = setOf("1.8")

    /** 设备信息的关键位。 */
    val DEVICE_INFO_KEYS: Set<String> = setOf("1.7")

    /**
     * **service 10（维护 / 文件传输）的三个语义位**（`serviceId.commandId`）。
     *
     * ## ⭐ 官方出处（官方 App 反编译 `ckz.java:1249-1271`）
     *
     * | key | commandId | 官方 setter 名 | 语义 |
     * |---|---|---|---|
     * | `10.1` | 1 | `configureMaintenance` | 支持维护 / 文件传输通道 |
     * | `10.9` | 9 | `configureMaintenanceInTime` | 维护及时性 |
     * | `10.10` | 10 | `configureMaintenanceGetData` | ⭐ **可取维护数据** |
     *
     * ⚠ **下标 ↔ commandId 的对应**见 [HuaweiCommandOrder.OFFICIAL] 的 service 10
     *   （`listOf(1, 9, 10)` ⇒ **第 3 组就是 `10.10`**）。
     *
     * ## ⭐ 为什么关心 `10.10`
     *
     * 睡眠数据（`sleep_state.bin`（文件类型 14）/ `sleep_data.bin`（文件类型 15））走
     * **HiChain 的「维护 / 文件传输」service 10**（命令族 `0x0A`）⇒ **纯表侧**
     * （不碰账号、不碰云）
     * ⇒ ⇒ **表侧放不放行文件下载 = `10.10` 这一个位** ⇒ 一条 `0x0103` 就能读出来。
     *
     * ⚠⚠ **只作探针与日志**：**绝不**据此声明任何 [HealthCapability]
     *   （**还没拿到任何睡眠数据** ⇒ 声明就是谎报 ⇒ PRD 红线）。
     */
    val MAINTENANCE_KEYS: Set<String> = setOf("10.1", "10.9", "10.10")

    /**
     * ⭐ **表侧放不放行「文件下载」的判定位**（`configureMaintenanceGetData`）。
     *
     * ⚠ **它为 true 只说明「表侧愿意给我们维护数据」** ⇒ **不等于**我们真的拿到了睡眠数据
     * ⇒ ⇒ 仍然**不声明**任何 [HealthCapability]（PRD 红线）。
     */
    const val MAINTENANCE_GET_DATA_KEY: String = "10.10"

    /**
     * 解析能力位图响应 ⇒ **serviceId → 位图 hex 串**。
     *
     * ⚠ **不需要 commandId 顺序表** ⇒ 这一层永远可用。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @return serviceId → 位图 hex 串（**空串 = 解析不出**）。
     */
    fun parseCapabilityBitmaps(payload: ByteArray): Map<Int, String> {
        val top = HuaweiTlvCodec.parse(payload) ?: return emptyMap()
        val result = LinkedHashMap<Int, String>()
        // 情形 A：顶层就是 service 条目列表（没有父节点）。
        collectServices(top, result)
        // 情形 B：顶层某个 TLV 的值是「子节点列表」（父节点）⇒ 规格里的形态。
        for (tlv in top) {
            val children = HuaweiTlvCodec.parse(tlv.value) ?: continue
            collectServices(children, result)
        }
        return result
    }

    /**
     * 解析能力位图响应 ⇒ **`"serviceId.commandId"` → 是否支持**。
     *
     * @param payload 响应载荷（**命令字之后**的 TLV 字节；**已解密**）。
     * @param commandOrder 每个 service 的 **commandId 顺序表**（默认 [HuaweiCommandOrder.OFFICIAL]
     *   = 官方 App 的 `cot.java` 那张表）。
     * @return `"svc.cmd"` → `true`（位图串里该位 = `01`）/ `false`。
     *
     * ⚠ **位序对齐的前提**：请求时必须发**完整**的官方列表
     * ⇒ 只发子集会让位图错位（表侧按官方顺序回，我们按下标读）。
     * ⇒ 用 [parseCapabilityReport] 可以查出是否错位。
     */
    fun parseCapabilityMap(
        payload: ByteArray,
        commandOrder: Map<Int, List<Int>> = HuaweiCommandOrder.OFFICIAL,
    ): Map<String, Boolean> = parseCapabilityReport(payload, commandOrder).caps

    /**
     * 解析能力位图响应 ⇒ **能力表 + 位序对齐自检**。
     *
     * @property caps `"svc.cmd"` → 是否支持。
     * @property misaligned **位序对不上的 service**（位图组数 ≠ 官方列表长度）
     *   ⇒ 这些 service 的解读**不可信**（⇒ 调用方应当丢弃或只当诊断）。
     * @property groups 每个 service 的位图组数（= 支持位个数）。
     */
    data class CapabilityReport(
        val caps: Map<String, Boolean>,
        val misaligned: List<Int>,
        val groups: Map<Int, Int>,
    )

    /**
     * 解析能力位图响应 ⇒ **能力表 + 位序对齐自检**。
     *
     * ## ⚠ 为什么必须自检
     *
     * 位图的**第 i 组**对应 `commandOrder[serviceId][i]` ⇒ 只有当**位图组数 == 官方列表长度**
     * 时才对得上。组数不等 ⇒ 说明**请求的列表和回包位图不匹配**（例如只发了子集）
     * ⇒ 解读出来的能力**可能是错的** ⇒ 这里**如实标出来**（不静默出错误结论）。
     */
    fun parseCapabilityReport(
        payload: ByteArray,
        commandOrder: Map<Int, List<Int>> = HuaweiCommandOrder.OFFICIAL,
    ): CapabilityReport {
        val bitmaps = parseCapabilityBitmaps(payload)
        val caps = LinkedHashMap<String, Boolean>()
        val misaligned = mutableListOf<Int>()
        val groups = LinkedHashMap<Int, Int>()
        for ((serviceId, order) in commandOrder) {
            val bitmap = bitmaps[serviceId] ?: continue
            val groupsOfService = bitmapGroups(bitmap)
            groups[serviceId] = groupsOfService.size
            if (groupsOfService.size != order.size) {
                misaligned += serviceId
            }
            order.forEachIndexed { index, commandId ->
                val group = groupsOfService.getOrNull(index)
                caps["$serviceId.$commandId"] = group != null && group.equals("01", ignoreCase = true)
            }
        }
        return CapabilityReport(caps = caps, misaligned = misaligned, groups = groups)
    }

    /**
     * 官方位图 → 我们的 [HealthCapability]。
     *
     * ⚠ **口径：任一关键位为真 ⇒ 该能力可用；全假（或根本没有）⇒ 不声明**
     * ⇒ **绝不谎报能力**。
     *
     * @param caps `"svc.cmd"` → 是否支持（[parseCapabilityMap] 的产物）。
     */
    fun mapToHealthCapabilities(caps: Map<String, Boolean>): Set<HealthCapability> {
        val result = linkedSetOf<HealthCapability>()
        if (HEART_RATE_KEYS.any { caps[it] == true }) result += HealthCapability.HEART_RATE
        if (SPO2_KEYS.any { caps[it] == true }) result += HealthCapability.SPO2
        if (BATTERY_KEYS.any { caps[it] == true }) result += HealthCapability.BATTERY
        if (DEVICE_INFO_KEYS.any { caps[it] == true }) result += HealthCapability.DEVICE_INFO
        return result
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 从一批 TLV 里挑出「service 条目」。
     *
     * 两种形态都认（结构层容错 ⇒ 规格与真机两种形态都能吃）：
     *
     * - **嵌套**（规格里的形态）：列表里的每个 TLV **自身**含 `0x02` + `0x04`；
     * - **扁平**：列表本身就是 `0x02` / `0x04` **交替**（serviceId 在前、位图在后）。
     *
     * ⚠ **2026-11-19 真机回包用的就是「扁平」这一种**（`0x81` 容器**内部**交替）
     * ⇒ 容器值要先被当成**一层 TLV** 展开再交给这里（见 [parseCapabilityBitmaps] 的情形 B）。
     */
    private fun collectServices(tlvs: List<HuaweiTlv>, out: MutableMap<Int, String>) {
        // 形态 A（嵌套）：每个子 TLV 自身含 serviceId + 位图。
        for (tlv in tlvs) {
            val inner = HuaweiTlvCodec.parse(tlv.value) ?: continue
            val serviceId = HuaweiTlvCodec.find(inner, TAG_SERVICE_ID)?.asUInt()?.toInt() ?: continue
            if (serviceId !in 1..0xFF) continue
            val bitmapTlv = HuaweiTlvCodec.find(inner, TAG_BITMAP) ?: continue
            val bitmap = bitmapText(bitmapTlv) ?: continue
            out[serviceId] = bitmap
        }
        // 形态 B（扁平）：`0x02`（serviceId）与 `0x04`（位图）交替出现。
        var pendingServiceId: Int? = null
        for (tlv in tlvs) {
            when (tlv.tag) {
                TAG_SERVICE_ID -> pendingServiceId = tlv.asUInt().toInt()
                TAG_BITMAP -> {
                    val serviceId = pendingServiceId
                    pendingServiceId = null
                    if (serviceId == null || serviceId !in 1..0xFF) continue
                    val bitmap = bitmapText(tlv) ?: continue
                    out[serviceId] = bitmap
                }
            }
        }
    }

    /**
     * 位图字段 → hex 串。
     *
     * ⚠ 规格说它是 **hex 字符串**（ASCII）；但 **2026-11-19 真机回包给的是原始位图字节**
     * （每字节 `0x00`/`0x01`）⇒ 两种都认（**原始字节**时每个字节 = 1 个 commandId
     * ⇒ 转成 hex 后同样是「2 个 hex 字符 = 1 个 commandId」）。
     */
    private fun bitmapText(tlv: HuaweiTlv): String? {
        val value = tlv.value
        if (value.isEmpty()) return null
        val text = tlv.asString()
        if (isHexText(text)) return text
        if (value.all { (it.toInt() and 0xFF) <= 0x01 }) {
            return value.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        }
        return null
    }

    /** 是「偶数长度 + 全 hex 字符」的文本吗。 */
    private fun isHexText(text: String): Boolean =
        text.length >= 2 &&
            text.length % 2 == 0 &&
            text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    /** 位图串 → 每 2 个 hex 字符一组。 */
    private fun bitmapGroups(bitmap: String): List<String> {
        val groups = mutableListOf<String>()
        var index = 0
        while (index + 1 < bitmap.length) {
            groups += bitmap.substring(index, index + 2)
            index += 2
        }
        return groups
    }
}

/**
 * **位图**（`0x0137` 扩展位图 / `0x0131` 设置位图）的位序约定。
 *
 * ```
 * bit N = byte[N >> 3] 的 bit(N & 7)，LSB first
 * ```
 *
 * ⚠ 即 **bit 0 = 第 0 字节的最低位**（`0x01`）、**bit 7 = 第 0 字节的最高位**
 * （`0x80`）、**bit 8 = 第 1 字节的最低位**。
 */
object HuaweiBitmap {

    /** bit 序号 → 字节下标。 */
    fun byteIndex(bit: Int): Int = bit shr 3

    /** bit 序号 → 字节内的位下标（`0..7`）。 */
    fun bitInByte(bit: Int): Int = bit and 0x07

    /** 某个 bit 是否**置位**。 */
    fun isSet(bitmap: ByteArray, bit: Int): Boolean {
        if (bit < 0) return false
        val index = byteIndex(bit)
        if (index >= bitmap.size) return false
        val mask = 1 shl bitInByte(bit)
        return (bitmap[index].toInt() and mask) != 0
    }

    /** 位图里**所有置位**的 bit 序号（**升序**）。 */
    fun enabledBits(bitmap: ByteArray): Set<Int> {
        val result = LinkedHashSet<Int>()
        for (index in bitmap.indices) {
            val byte = bitmap[index].toInt() and 0xFF
            for (offset in 0..7) {
                if ((byte and (1 shl offset)) != 0) {
                    result += (index shl 3) + offset
                }
            }
        }
        return result
    }

    /**
     * 按 bit 序号集合**造**一个位图（**长度 = 覆盖最大 bit 所需的字节数**）。
     *
     * @param bits 要置位的 bit 序号。
     */
    fun build(bits: Collection<Int>): ByteArray {
        val maxBit = bits.maxOrNull() ?: return ByteArray(0)
        require(maxBit >= 0) { "bit 序号不能为负：$maxBit" }
        val out = ByteArray(byteIndex(maxBit) + 1)
        for (bit in bits) {
            require(bit >= 0) { "bit 序号不能为负：$bit" }
            val index = byteIndex(bit)
            val mask = 1 shl bitInByte(bit)
            out[index] = (out[index].toInt() or mask).toByte()
        }
        return out
    }
}
