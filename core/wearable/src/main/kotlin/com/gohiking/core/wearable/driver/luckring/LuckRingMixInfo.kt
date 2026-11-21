package com.gohiking.core.wearable.driver.luckring

/**
 * **MIX_INFO 的一条 property**（TLV 容器里的一项）。
 *
 * @property id property id（见 [LuckRingMixPropertyId]）。
 * @property data property 数据（长度 = `propLen - 3`）。
 */
data class LuckRingMixProperty(
    val id: Int,
    val data: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LuckRingMixProperty) return false
        return id == other.id && data.contentEquals(other.data)
    }

    override fun hashCode(): Int = 31 * id + data.contentHashCode()
}

/**
 * **MIX_INFO / DEV_SYNC 容器**（TLV）。
 *
 * ⚠ **同一个 dataType 的 MIX_INFO 在两个方向同构**：设备→App 的 `9 DEV_SYNC` 回包也是这个容器
 * ⇒ ⇒ **解析器共用**（`payload-evidence.md` §3.13）。
 *
 * @property properties 全部 property（按出现顺序）。
 * @property regionLength 载荷头里的外层 u16 长度（⚠ 原厂解析端**忽略**它 ⇒ 这里只**记录**不**校验**）。
 */
data class LuckRingMixInfo(
    val properties: List<LuckRingMixProperty>,
    val regionLength: Int = -1,
) {
    /** 按 id 取 property（找不到返回 `null`）。 */
    fun property(id: Int): LuckRingMixProperty? = properties.firstOrNull { it.id == id }
}

/**
 * **MIX_INFO 的 property id**（原厂 App 实际会塞的那几个）。
 *
 * 依据 `payload-evidence.md` §2.2（原厂 `K6SendDataManager.sendAynInfoDetail()` `:307-355`）。
 */
object LuckRingMixPropertyId {

    /** `102` 用户信息（9 字节：`userId u32LE, sex u8, age u8, height u8, weight u8, 保留 u8`）。 */
    const val USER: Int = 102

    /** `104` 时间同步（9 字节 = epoch 秒 + 时区偏移秒 + 格式位）。 */
    const val TIME: Int = 104

    /** `124` 表盘 / 通知设置（5 字节 `{01, FF, FF, 00, 00}`）。 */
    const val DISPLAY: Int = 124

    /** `103` 系统语言码（1 字节）。 */
    const val LANGUAGE: Int = 103

    /** `109` 实时测量总开关（1 字节 `{0 关 / 1 开}`）。 */
    const val DATA_SWITCH: Int = 109

    /** `111` 目标（16 字节：`step u32, distance u32, calories u32, sleep u16, duration u16`）。 */
    const val TARGET: Int = 111

    /** `120` 配对完成（2 字节 `{b2, 00}`；`b2 = 1` ⇒ 首次配对）。 */
    const val PAIR_FINISH: Int = 120
}

/**
 * **解析 MIX_INFO / DEV_SYNC 容器**。
 *
 * 布局（依据 `payload-evidence.md` §2.1，原厂 `entity/k6/K6_MixInfoStruct.java:35-43,65-108`）：
 *
 * ```
 * off 0..1 : u16LE regionLen = 1(条数字节) + Σ(每个 property 总长)
 * off 2   : u8    count    = property 条数
 * off 3+  : property × count
 *     +0  : u16LE propTotalLen = 3 + dataLen（含自身 2 字节长度 + 1 字节 id）
 *     +2  : u8    propId
 *     +3  : data  （propTotalLen - 3 字节）
 * ```
 *
 * ⚠ **原厂解析端忽略外层 u16**（`K6_MixInfoStruct.parse()` `:65-82`）⇒ 本实现**记录但不校验**它。
 *
 * @return 解析结果；**长度不足 / propLen < 3 / 字节没对齐 ⇒ `null`**（⚠ 不抛异常、不猜）。
 */
fun parseMixInfo(payload: ByteArray): LuckRingMixInfo? {
    if (payload.size < 3) return null
    val regionLength = LuckRingBytes.u16Le(payload, 0)
    val count = LuckRingBytes.u8(payload, 2)
    val properties = ArrayList<LuckRingMixProperty>(count)
    var offset = 3
    repeat(count) {
        if (offset + 3 > payload.size) return null
        val propertyLength = LuckRingBytes.u16Le(payload, offset)
        // ⚠ propLen = 3 + dataLen ⇒ 至少 3（否则 dataLen 为负 ⇒ 布局非法）。
        if (propertyLength < 3) return null
        if (offset + propertyLength > payload.size) return null
        properties.add(
            LuckRingMixProperty(
                id = LuckRingBytes.u8(payload, offset + 2),
                data = LuckRingBytes.slice(payload, offset + 3, propertyLength - 3),
            ),
        )
        offset += propertyLength
    }
    // ⚠ 字节必须**刚好用完** ⇒ 否则布局对不上 ⇒ 解析失败。
    if (offset != payload.size) return null
    return LuckRingMixInfo(properties = properties, regionLength = regionLength)
}

/**
 * **编码 MIX_INFO / DEV_SYNC 容器**（与 [parseMixInfo] **往返一致**）。
 *
 * @param properties property 列表（按写出顺序）。
 * @throws IllegalArgumentException 条数 > 255、或总长超出 u16。
 */
fun encodeMixInfo(properties: List<LuckRingMixProperty>): ByteArray {
    require(properties.size <= 0xFF) { "property 条数超 u8：${properties.size} > 255" }
    val total = properties.sumOf { 3 + it.data.size }
    val regionLength = 1 + total
    require(regionLength <= 0xFFFF) { "MIX_INFO 总长超 u16：$regionLength > 65535" }
    val out = ByteArray(3 + total)
    val regionBytes = LuckRingBytes.u16LeToBytes(regionLength)
    regionBytes.copyInto(destination = out, destinationOffset = 0)
    out[2] = properties.size.toByte()
    var offset = 3
    for (property in properties) {
        val propertyLength = 3 + property.data.size
        LuckRingBytes.u16LeToBytes(propertyLength).copyInto(destination = out, destinationOffset = offset)
        out[offset + 2] = property.id.toByte()
        property.data.copyInto(destination = out, destinationOffset = offset + 3)
        offset += propertyLength
    }
    return out
}
