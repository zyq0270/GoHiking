package com.gohiking.core.wearable.sleep.ppg

/**
 * **一段 u16 序列的解码结果**（= 载荷里的一段）。
 *
 * @property values 解出的 u16 序列（**长度 = 该段的 `count`**；⚠ 值域 0..65535）。
 * @property consumedBytes **相对消耗的字节数**（⚠ **不含** tag 那 1 个字节）。
 * @property initialValueIncluded **初值（基准）是否已经算进 [values]**。
 *   - 【实证】**幅度段（Codec-A）的初值是输出的** ⇒ `values[0]` = 初值本身；
 *   - 【实证】**峰时刻段（Codec-B）的初值只是基准、不输出** ⇒ `values[0]` = 初值 + 第一个增量；
 *   - 原始段（`0xAA`）没有「初值」概念 ⇒ 一律 `true`（所有字节都是值）。
 */
data class PpgSegmentDecode(
    /** 解出的 u16 序列。 */
    val values: List<Int>,

    /** 相对消耗的字节数（不含 tag 字节）。 */
    val consumedBytes: Int,

    /** 初值是否已计入 [values][0]。 */
    val initialValueIncluded: Boolean,
)

/**
 * **两段 u16 增量 codec** —— 华为 `PpgProtocol::UnpressPeak / UnpressAmp` 的 Kotlin 重写。
 *
 * ## ⭐ 两个 codec 的**唯一**差别：转义分支
 *
 * | | 【实证】**Codec-A（幅度）** | 【实证】**Codec-B（峰时刻）** |
 * |---|---|---|
 * | 初值（2 字节 LE） | **原样输出**（`values[0]` = 初值） | **只当基准、不输出**（`values[0]` = 初值 + 第一个增量） |
 * | 普通步（`b != 0xFF`） | `acc = (acc + b) & 0xFFFF` | `acc = (acc + b) & 0xFFFF`（**一样**） |
 * | 转义步（`b == 0xFF`） | `acc = v`（**绝对赋值 ⇒ 可以变小**） | `acc = (acc + v) & 0xFFFF`（**相对累加 ⇒ 只增**） |
 * | 步进 | 普通步 +1 字节 / 转义步 +3 字节 | 同左 |
 * | 产出个数 | `count` 个 | `count` 个 |
 *
 * ## ⚠⚠⚠ **华为的函数名是反的**（本文件是**按行为**命名的）
 *
 * - 【实证】官方 `UnpressPeak` 解的是**幅度**、`UnpressAmp` 解的是**峰时刻**
 *   ⇒ ⇒ **本文件用 [decodeAmplitudeSegment] / [decodePeakTimeSegment]**，
 *   ⚠ **绝不沿用官方的反名字**（否则下一个人一定会理解反）；
 * - 依据：`libCPC.so` 的 `CPCCore::addPTAndAMP` **要求峰时刻严格递增**（否则丢弃该峰）
 *   ⇒ ⇒ 只有**相对转义**的 Codec-B 能保证单调 ⇒ **段二 = 峰时刻**；
 *   ⇒ ⇒ 而**幅度必须能下降** ⇒ 只有**绝对转义**的 Codec-A 能表达 ⇒ **段一 = 幅度**。
 *
 * ## ⭐ 逐字节实现（以 Codec-A 为例，`offset` = 本段首字节的绝对位置）
 *
 * ```
 * acc = LE16(bytes[offset .. offset+2])       // 基准（2 字节）
 * values[0] = acc                             // ★ Codec-A：初值原样输出
 * consumed = 2
 * 重复 count-1 次：
 *     b = bytes[offset + consumed]            // 1 字节
 *     if b == 0xFF:
 *         v = LE16(bytes[offset+consumed+1 .. +2])
 *         acc = v                             // ★ Codec-A：绝对赋值
 *         consumed += 3
 *     else:
 *         acc = (acc + b) & 0xFFFF            // 增量
 *         consumed += 1
 *     values[i] = acc
 * ```
 *
 * ⚠ **Codec-B 只是把「初值不输出」和「转义改成相对累加」两处改掉**，
 * ⚠ **消耗的字节数完全一样**（普通步 1 字节、转义步 3 字节）⇒ ⇒
 * ⇒ ⇒ 段边界的位置与 codec 无关 ⇒ ⇒ 「段角色对调」的兜底解码是可行的。
 *
 * ## ⚠ 边界与失败
 *
 * - `count <= 0` ⇒ **失败**（`null`）；
 * - 字节不够 ⇒ **失败**（`null`）⇒ ⇒ **绝不越界读、绝不抛异常**。
 */
object PpgPeakCodec {

    /** **增量编码的 tag**（【实证】`0xBB`）。 */
    const val TAG_INCREMENTAL: Int = 0xBB

    /** **原始（未压缩）的 tag**（【实证】`0xAA`）。 */
    const val TAG_RAW: Int = 0xAA

    /** **转义字节**（【实证】`0xFF` ⇒ 后面跟 2 字节）。 */
    const val ESCAPE_BYTE: Int = 0xFF

    /** **一个 u16 的字节数**（小端）。 */
    const val VALUE_BYTES: Int = 2

    /** **基准（初值）的字节数**（小端 u16）。 */
    const val BASE_BYTES: Int = 2

    /**
     * **解「幅度段」**（= Codec-A：转义时**绝对赋值** ⇒ 幅度**可以变小**）。
     *
     * ⚠ **不要按官方名字理解**（官方叫它 `UnpressPeak`，解的却是幅度）。
     *
     * @param bytes 整个载荷。
     * @param offset 本段首字节的**绝对**位置。
     * @param count 本段要产出的 u16 个数。
     * @return 解码结果；⚠ **失败 ⇒ `null`**（字节不够 / `count <= 0`）。
     */
    fun decodeAmplitudeSegment(bytes: ByteArray, offset: Int, count: Int): PpgSegmentDecode? =
        decodeIncremental(bytes, offset, count, escapeIsAbsolute = true)

    /**
     * **解「峰时刻段」**（= Codec-B：转义时**相对累加** ⇒ 时刻**只增**）。
     *
     * ⚠ **不要按官方名字理解**（官方叫它 `UnpressAmp`，解的却是峰时刻）。
     *
     * @param bytes 整个载荷。
     * @param offset 本段首字节的**绝对**位置。
     * @param count 本段要产出的 u16 个数。
     * @return 解码结果；⚠ **失败 ⇒ `null`**（字节不够 / `count <= 0`）。
     */
    fun decodePeakTimeSegment(bytes: ByteArray, offset: Int, count: Int): PpgSegmentDecode? =
        decodeIncremental(bytes, offset, count, escapeIsAbsolute = false)

    /**
     * **解「原始段」**（tag = `0xAA` ⇒ `count` 个 u16 直接躺在字节里）。
     *
     * ⚠ 没有转义、没有基准 ⇒ ⇒ 消耗字节数**恒等于** `count × 2`。
     *
     * @param bytes 整个载荷。
     * @param offset 本段首字节的**绝对**位置。
     * @param count 本段要产出的 u16 个数。
     * @return 解码结果；⚠ **失败 ⇒ `null`**（字节不够 / `count <= 0`）。
     */
    fun decodeRawSegment(bytes: ByteArray, offset: Int, count: Int): PpgSegmentDecode? {
        if (count <= 0) return null
        if (offset < 0) return null
        val need = count * VALUE_BYTES
        if (offset + need > bytes.size) return null
        val values = ArrayList<Int>(count)
        for (index in 0 until count) {
            values.add(readU16LittleEndian(bytes, offset + index * VALUE_BYTES))
        }
        return PpgSegmentDecode(
            values = values,
            consumedBytes = need,
            // ⚠ 原始段没有「基准」概念 ⇒ 所有字节都是值 ⇒ 等价于「初值已包含」
            initialValueIncluded = true,
        )
    }

    /**
     * **增量解码的本体**（两个 codec 共用，差别只在两个「开关」）。
     *
     * @param escapeIsAbsolute `true` ⇒ Codec-A（**绝对赋值**，幅度用）；
     *   `false` ⇒ Codec-B（**相对累加**，时刻用）。
     */
    private fun decodeIncremental(
        bytes: ByteArray,
        offset: Int,
        count: Int,
        escapeIsAbsolute: Boolean,
    ): PpgSegmentDecode? {
        if (count <= 0) return null
        if (offset < 0 || offset + BASE_BYTES > bytes.size) return null

        var acc = readU16LittleEndian(bytes, offset)
        var consumed = BASE_BYTES
        val values = ArrayList<Int>(count)

        if (escapeIsAbsolute) {
            // ⚠ Codec-A：初值**原样输出**
            values.add(acc)
            var produced = 1
            while (produced < count) {
                if (offset + consumed >= bytes.size) return null
                val step = bytes[offset + consumed].toInt() and 0xFF
                if (step == ESCAPE_BYTE) {
                    if (offset + consumed + 3 > bytes.size) return null
                    // ★ 绝对赋值 ⇒ **可以变小**
                    acc = readU16LittleEndian(bytes, offset + consumed + 1)
                    consumed += 3
                } else {
                    acc = (acc + step) and 0xFFFF
                    consumed += 1
                }
                values.add(acc)
                produced++
            }
            return PpgSegmentDecode(
                values = values,
                consumedBytes = consumed,
                initialValueIncluded = true,
            )
        }

        // ⚠ Codec-B：初值**只当基准、不输出** ⇒ 第一个值 = 初值 + 第一个增量
        var produced = 0
        while (produced < count) {
            if (offset + consumed >= bytes.size) return null
            val step = bytes[offset + consumed].toInt() and 0xFF
            if (step == ESCAPE_BYTE) {
                if (offset + consumed + 3 > bytes.size) return null
                // ★ 相对累加 ⇒ **只增**（这是「峰时刻必须单调」的根据）
                acc = (acc + readU16LittleEndian(bytes, offset + consumed + 1)) and 0xFFFF
                consumed += 3
            } else {
                acc = (acc + step) and 0xFFFF
                consumed += 1
            }
            values.add(acc)
            produced++
        }
        return PpgSegmentDecode(
            values = values,
            consumedBytes = consumed,
            initialValueIncluded = false,
        )
    }
}

/**
 * **读一个小端 u16**（⚠ 越界 ⇒ 返回 `0`；调用方必须先自己校验长度）。
 *
 * @param bytes 字节数组。
 * @param offset 起始位置。
 */
internal fun readU16LittleEndian(bytes: ByteArray, offset: Int): Int {
    if (offset < 0 || offset + 2 > bytes.size) return 0
    val low = bytes[offset].toInt() and 0xFF
    val high = bytes[offset + 1].toInt() and 0xFF
    return (high shl 8) or low
}

/**
 * **读一个小端 u32**（⚠ 越界 ⇒ 返回 `0`；调用方必须先自己校验长度）。
 *
 * @param bytes 字节数组。
 * @param offset 起始位置。
 */
internal fun readU32LittleEndian(bytes: ByteArray, offset: Int): Long {
    if (offset < 0 || offset + 4 > bytes.size) return 0L
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    val b2 = bytes[offset + 2].toInt() and 0xFF
    val b3 = bytes[offset + 3].toInt() and 0xFF
    return (b3.toLong() shl 24) or (b2.toLong() shl 16) or (b1.toLong() shl 8) or b0.toLong()
}
