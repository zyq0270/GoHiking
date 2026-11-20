package com.gohiking.core.wearable.sleep.ppg

import java.io.ByteArrayOutputStream

/**
 * **测试向量工厂** —— 按格式**逆推**出来的编码器（取证报告 `SLEEP-PPG.md` §4.3）。
 *
 * ## ⚠⚠ **它不是华为的编码器**
 *
 * - 【实证】华为表侧**没有压缩侧**（库里没有 `Press*`）⇒ ⇒ **造不出「已知答案」的向量**；
 * - ⇒ ⇒ 本文件是**按解码格式逆推**写出来的 ⇒ ⇒
 *   ⇒ ⇒ 它只能证明「**我们的编码器与解码器自洽**」，**不能证明与华为一致**；
 * - ⇒ ⇒ 真机对拍才是唯一真值（§4.2 的三条免费判据）。
 *
 * ## ⭐ 两个编码器的**步数不同**（⚠ 这是最容易写错的地方）
 *
 * - **幅度段（Codec-A）**：初值（2 字节）+ **`count − 1`** 步；
 * - **峰时刻段（Codec-B）**：基准（2 字节）+ **`count`** 步（基准不输出）。
 */
object PpgTestVectors {

    /** **增量编码的 tag**。 */
    const val TAG_INCREMENTAL: Int = 0xBB

    /** **原始段的 tag**。 */
    const val TAG_RAW: Int = 0xAA

    /**
     * **编码「幅度段」**（Codec-A 的逆过程：转义时**绝对赋值**）。
     *
     * @param values 目标值序列（⚠ `count` 个 u16）。
     */
    fun encodeAmplitudeSegment(values: List<Int>): ByteArray {
        require(values.isNotEmpty()) { "幅度段至少要一个值" }
        val out = ByteArrayOutputStream()
        var acc = values[0] and 0xFFFF
        writeU16(out, acc)
        for (index in 1 until values.size) {
            val target = values[index] and 0xFFFF
            val delta = (target - acc) and 0xFFFF
            if (delta <= 254) {
                out.write(delta)
            } else {
                // ⚠ 转义：**绝对值**（解码时 acc = v）
                out.write(0xFF)
                writeU16(out, target)
            }
            acc = target
        }
        return out.toByteArray()
    }

    /**
     * **编码「峰时刻段」**（Codec-B 的逆过程：转义时**相对累加**）。
     *
     * @param values 目标值序列（⚠ `count` 个 u16；⚠ 必须**单调递增**才表达得出来）。
     * @param base 基准值（⚠ 不输出；默认 `0`）。
     */
    fun encodePeakTimeSegment(values: List<Int>, base: Int = 0): ByteArray {
        require(values.isNotEmpty()) { "时刻段至少要一个值" }
        val out = ByteArrayOutputStream()
        var acc = base and 0xFFFF
        writeU16(out, acc)
        for (value in values) {
            val target = value and 0xFFFF
            val delta = (target - acc) and 0xFFFF
            if (delta <= 254) {
                out.write(delta)
            } else {
                // ⚠ 转义：**相对增量**（解码时 acc = acc + v）
                out.write(0xFF)
                writeU16(out, delta)
            }
            acc = (acc + delta) and 0xFFFF
        }
        return out.toByteArray()
    }

    /**
     * **编码「原始段」**（`0xAA` ⇒ 直接躺 u16）。
     *
     * @param values 目标值序列。
     */
    fun encodeRawSegment(values: List<Int>): ByteArray {
        val out = ByteArrayOutputStream()
        for (value in values) {
            writeU16(out, value and 0xFFFF)
        }
        return out.toByteArray()
    }

    /**
     * **组一条完整载荷**。
     *
     * @param timeSeconds 载荷里的 `time`（UTC epoch 秒）。
     * @param count 峰个数。
     * @param first 段一的字节（**不含** tag）。
     * @param second 段二的字节（**不含** tag）。
     * @param tag1 段一的 tag。
     * @param tag2 段二的 tag。
     */
    fun payload(
        timeSeconds: Long,
        count: Int,
        first: ByteArray,
        second: ByteArray,
        tag1: Int = TAG_INCREMENTAL,
        tag2: Int = TAG_INCREMENTAL,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val time = timeSeconds.toInt()
        out.write(time and 0xFF)
        out.write((time ushr 8) and 0xFF)
        out.write((time ushr 16) and 0xFF)
        out.write((time ushr 24) and 0xFF)
        out.write(count and 0xFF)
        out.write(tag1 and 0xFF)
        out.write(first)
        out.write(tag2 and 0xFF)
        out.write(second)
        return out.toByteArray()
    }

    /**
     * **一条「正常」载荷**（【实证】段序：段一 = 幅度、段二 = 时刻）。
     *
     * @param timeSeconds 载荷里的 `time`。
     * @param offsets 峰时刻的段内偏移（**10 ms 单位**）。
     * @param amplitudes 峰幅度。
     */
    fun normalPayload(
        timeSeconds: Long,
        offsets: List<Int>,
        amplitudes: List<Int>,
    ): ByteArray = payload(
        timeSeconds = timeSeconds,
        count = offsets.size,
        first = encodeAmplitudeSegment(amplitudes),
        second = encodePeakTimeSegment(offsets),
    )

    /**
     * **一条「段序颠倒」载荷**（段一 = 时刻、段二 = 幅度）⇒ ⇒ **触发自动交换**。
     *
     * @param timeSeconds 载荷里的 `time`。
     * @param offsets 峰时刻的段内偏移（**10 ms 单位**）。
     * @param amplitudes 峰幅度。
     */
    fun swappedPayload(
        timeSeconds: Long,
        offsets: List<Int>,
        amplitudes: List<Int>,
    ): ByteArray = payload(
        timeSeconds = timeSeconds,
        count = offsets.size,
        first = encodePeakTimeSegment(offsets),
        second = encodeAmplitudeSegment(amplitudes),
    )

    /** **写一个小端 u16**。 */
    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }
}
