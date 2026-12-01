package com.gohiking.core.wearable.driver.huawei

/**
 * **华为 TLV**（`tag(1B) | length(VarInt) | value(length)`）。
 *
 * ⚠ **VarInt 是大端 7 位组**（每字节低 7 位有效、高位为续位标志）：
 * `492 → 83 6c`、`17 → 11`、`128 → 81 00`。
 *
 * ⚠ **「大端」指的是组的次序**（第一组是最高 7 位）；写成小端组会解出 13827 而不是 492
 * （实测踩过的坑）。
 *
 * ⚠ **字符串值带 NUL 结尾**（0x0128 的 JSON = 491 个字符 + 1 个 `0x00` = 492，
 * 与它的 VarInt 长度一致）⇒ 取字符串时要去掉结尾的 `0x00`。
 */
data class HuaweiTlv(
    /** 标签（1 字节）。 */
    val tag: Int,
    /** 值（**原样**：字符串值的结尾 NUL 也保留在此）。 */
    val value: ByteArray,
) {
    /** 值的长度（字节）。 */
    val size: Int get() = value.size

    /** 值按**无符号大端整数**解读（多字节字段用；1 字节也适用）。 */
    fun asUInt(): Long {
        var result = 0L
        for (byte in value) {
            result = (result shl 8) or (byte.toLong() and 0xFF)
        }
        return result
    }

    /** 值按**字符串**解读（**去掉结尾的 NUL**；没有 NUL 就原样返回）。 */
    fun asString(): String {
        val end = if (value.isNotEmpty() && value[value.size - 1] == 0.toByte()) {
            value.size - 1
        } else {
            value.size
        }
        return String(value, 0, end, Charsets.UTF_8)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiTlv) return false
        return tag == other.tag && value.contentEquals(other.value)
    }

    override fun hashCode(): Int = 31 * tag + value.contentHashCode()
}

/**
 * **TLV 解析与构造**（纯 Kotlin ⇒ 可 JVM 单测）。
 */
object HuaweiTlvCodec {

    /**
     * 读一个 **VarInt**（大端 7 位组）。
     *
     * @return 值 + 下一个字节的偏移；**数据不够 ⇒ null**。
     */
    fun readVarInt(bytes: ByteArray, offset: Int): VarInt? {
        var result = 0
        var index = offset
        var groups = 0
        while (index < bytes.size) {
            val current = bytes[index].toInt() and 0xFF
            index += 1
            result += (current and 0x7F)
            if ((current and 0x80) == 0) return VarInt(result, index)
            // ⚠ 第三轮审阅修复（N-WEAR-02）：**续位无上限** + `shl 7` 会 Int 溢出回绕
            //   ⇒ 对端发 5+ 个续位字节即得负值/错值，无异常无日志，下游按错值入库。
            //   ⇒ 限最多 5 组（32 位最多装下 5×7=35 位），且移位前查溢出，超限返回 null。
            groups += 1
            if (groups >= 5) return null
            if (result > 0x07FFFFF) return null // 下一组 shl 7 后必溢出
            result = result shl 7
        }
        return null
    }

    /**
     * 写一个 **VarInt**（大端 7 位组）。
     *
     * ⚠ 值 **0 也可编码**（1 字节 `00`）；规格里的 `writeVarInt` 注释说「value 需 >= 1」，
     * 但 0 编码成 `00` 是自洽的（读回来也是 0）⇒ 这里支持 0。
     */
    fun writeVarInt(value: Int): ByteArray {
        require(value >= 0) { "VarInt 不能为负：$value" }
        var size = 1
        var rest = value ushr 7
        while (rest != 0) {
            size += 1
            rest = rest ushr 7
        }
        val out = ByteArray(size)
        var remaining = value
        out[size - 1] = (remaining and 0x7F).toByte()
        for (index in size - 2 downTo 0) {
            remaining = remaining ushr 7
            out[index] = ((remaining and 0x7F) or 0x80).toByte()
        }
        return out
    }

    /**
     * 解析一串 TLV。
     *
     * @return 解析出的 TLV 列表；**数据不足以解析出完整 TLV ⇒ null**（不返回半截）。
     */
    fun parse(bytes: ByteArray): List<HuaweiTlv>? {
        val result = mutableListOf<HuaweiTlv>()
        var offset = 0
        while (offset < bytes.size) {
            val tag = bytes[offset].toInt() and 0xFF
            offset += 1
            val length = readVarInt(bytes, offset) ?: return null
            offset = length.nextOffset
            if (bytes.size - offset < length.value) return null
            result += HuaweiTlv(tag = tag, value = bytes.copyOfRange(offset, offset + length.value))
            offset += length.value
        }
        return result
    }

    /**
     * 构造一串 TLV。
     */
    fun build(tlvs: List<HuaweiTlv>): ByteArray {
        var size = 0
        for (tlv in tlvs) {
            size += 1 + writeVarInt(tlv.value.size).size + tlv.value.size
        }
        val out = ByteArray(size)
        var offset = 0
        for (tlv in tlvs) {
            out[offset] = (tlv.tag and 0xFF).toByte()
            offset += 1
            val lengthBytes = writeVarInt(tlv.value.size)
            lengthBytes.copyInto(out, offset)
            offset += lengthBytes.size
            tlv.value.copyInto(out, offset)
            offset += tlv.value.size
        }
        return out
    }

    /** 按标签取值（**第一个**匹配的；没有 ⇒ null）。 */
    fun find(tlvs: List<HuaweiTlv>, tag: Int): HuaweiTlv? = tlvs.firstOrNull { it.tag == tag }

    /** 按标签取值并按**无符号大端整数**解读。 */
    fun findUInt(tlvs: List<HuaweiTlv>, tag: Int): Long? = find(tlvs, tag)?.asUInt()

    /** 按标签取值并按**字符串**解读（去掉结尾 NUL）。 */
    fun findString(tlvs: List<HuaweiTlv>, tag: Int): String? = find(tlvs, tag)?.asString()

    /**
     * **容器**用法：tag `0x81` 包一层子 TLV（子 TLV 自身也是 tag + VarInt + value）。
     */
    fun parseContainer(bytes: ByteArray): List<HuaweiTlv>? = parse(bytes)

    /** 一个 VarInt 的解析结果。 */
    data class VarInt(val value: Int, val nextOffset: Int)
}

/**
 * 组「**命令字 + TLV**」的 payload。
 *
 * ⚠ **payload 的前 2 字节是命令字**（`serviceId << 8 | commandId`，如 `0x0101`），
 * 之后才是 TLV —— 真机抓包证实（0x0101 响应的 43 字节 payload = 命令字 2 + TLV 41）。
 */
internal fun huaweiPayload(command: Int, tlvs: List<HuaweiTlv>): ByteArray {
    val body = HuaweiTlvCodec.build(tlvs)
    val payload = ByteArray(HuaweiFrame.COMMAND_SIZE + body.size)
    payload[0] = ((command shr 8) and 0xFF).toByte()
    payload[1] = (command and 0xFF).toByte()
    body.copyInto(payload, HuaweiFrame.COMMAND_SIZE)
    return payload
}
