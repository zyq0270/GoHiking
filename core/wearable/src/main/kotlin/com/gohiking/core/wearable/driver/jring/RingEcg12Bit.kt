package com.gohiking.core.wearable.driver.jring

/**
 * ECG 12-bit 打包 / 解包（`0x2B` / `0x2E` 回包；SDK 规则）。
 *
 * 帧布局：`b2..b19` = 6 组 × 3 字节 → **12 个 12-bit 样本**。
 *
 * ```
 * even = a + ((b & 0x0F) << 8)
 * odd  = ((b & 0xF0) >> 4) + (c << 4)
 * ```
 *
 * ⚠ 纯 Kotlin、无 Android 依赖 ⇒ 可 JVM 单测（往返测试）。
 */
object RingEcg12Bit {

    /** 每帧的样本组数（每组 3 字节 → 2 个样本）。 */
    const val GROUP_COUNT: Int = 6

    /** 每帧的样本数。 */
    const val SAMPLES_PER_FRAME: Int = GROUP_COUNT * 2

    /** 每组字节数。 */
    const val GROUP_BYTES: Int = 3

    /** 12-bit 样本的取值上限（不含）。 */
    const val SAMPLE_LIMIT: Int = 1 shl 12

    /**
     * 解包：取帧的 `b2..b19`（18 字节）展开成 12 个样本。
     *
     * @param frame 完整回包帧（`byte[0]` = 回包码）。
     */
    fun decode(frame: ByteArray): List<Int> {
        if (frame.size < 2 + GROUP_COUNT * GROUP_BYTES) return emptyList()
        val samples = ArrayList<Int>(SAMPLES_PER_FRAME)
        var offset = 2
        repeat(GROUP_COUNT) {
            val a = RingBytes.u8(frame, offset)
            val b = RingBytes.u8(frame, offset + 1)
            val c = RingBytes.u8(frame, offset + 2)
            samples += a + ((b and 0x0F) shl 8)
            samples += ((b and 0xF0) shr 4) + (c shl 4)
            offset += GROUP_BYTES
        }
        return samples
    }

    /**
     * 打包：把 12 个样本编成 18 字节（帧的 `b2..b19`）。
     *
     * @param samples 样本（必须是偶数个；取值范围 0..4095）。
     */
    fun encode(samples: List<Int>): ByteArray {
        require(samples.size % 2 == 0) { "样本数必须是偶数：${samples.size}" }
        val out = ByteArray(samples.size / 2 * GROUP_BYTES)
        var offset = 0
        var index = 0
        while (index < samples.size) {
            val even = samples[index]
            val odd = samples[index + 1]
            require(even in 0 until SAMPLE_LIMIT && odd in 0 until SAMPLE_LIMIT) {
                "样本超出 12-bit 范围：even=$even odd=$odd"
            }
            out[offset] = (even and 0xFF).toByte()
            out[offset + 1] = (((even shr 8) and 0x0F) or ((odd and 0x0F) shl 4)).toByte()
            out[offset + 2] = ((odd shr 4) and 0xFF).toByte()
            offset += GROUP_BYTES
            index += 2
        }
        return out
    }
}
