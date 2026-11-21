package com.gohiking.core.wearable.driver.luckring

/**
 * **小端字节读写工具**（LuckRing 私有协议的所有多字节整数都是**小端**）。
 *
 * ⚠ **纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测。
 *
 * ## 证据出处
 *
 * - `payload-evidence.md` §①-1：「多字节整数一律小端（LE）」
 *   （`uitl/d.java:27-37`、`uitl/ByteUtil.java:31-33,57-65,143-145,284-291`）；
 * - 时间戳一律 epoch 秒（UTC），**无时区字段**（`payload-evidence.md` §①-3）。
 *
 * ## ⚠ 越界策略
 *
 * 读取越界 ⇒ **抛 [IllegalArgumentException]**（⚠ **不返回 0 糊弄**：
 * 返回 0 会把「读错了」伪装成「真的读到 0」⇒ 违反红线「不编数据」）。
 */
object LuckRingBytes {

    /** 读 1 个无符号字节（0..255）。 */
    fun u8(bytes: ByteArray, off: Int): Int {
        requireRange(bytes, off, 1)
        return bytes[off].toInt() and 0xFF
    }

    /** 读小端 16 位**无符号**数（0..65535）。 */
    fun u16Le(bytes: ByteArray, off: Int): Int {
        requireRange(bytes, off, 2)
        return (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
    }

    /** 读小端 32 位**无符号**数（返回 Long ⇒ 不会因符号位翻负）。 */
    fun u32Le(bytes: ByteArray, off: Int): Long {
        requireRange(bytes, off, 4)
        return (bytes[off].toLong() and 0xFFL) or
            ((bytes[off + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[off + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[off + 3].toLong() and 0xFFL) shl 24)
    }

    /**
     * 读小端 32 位**有符号**数。
     *
     * ⚠ 用于**时区偏移秒**（可为负，见 `payload-evidence.md` §3.15 / `transport-evidence.md` §7.2）。
     */
    fun i32Le(bytes: ByteArray, off: Int): Int = u32Le(bytes, off).toInt()

    /** 小端 16 位无符号数 → 2 字节。 */
    fun u16LeToBytes(value: Int): ByteArray {
        require(value in 0..0xFFFF) { "u16 越界：$value 不在 0..65535" }
        return byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
    }

    /** 小端 32 位无符号数 → 4 字节。 */
    fun u32LeToBytes(value: Long): ByteArray {
        require(value in 0..0xFFFFFFFFL) { "u32 越界：$value 不在 0..4294967295" }
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte(),
        )
    }

    /** 小端 32 位有符号数 → 4 字节（时区偏移秒可为负）。 */
    fun i32LeToBytes(value: Int): ByteArray {
        val raw = value.toLong() and 0xFFFFFFFFL
        return byteArrayOf(
            (raw and 0xFF).toByte(),
            ((raw shr 8) and 0xFF).toByte(),
            ((raw shr 16) and 0xFF).toByte(),
            ((raw shr 24) and 0xFF).toByte(),
        )
    }

    /** 读一段字节（拷贝一份 ⇒ 外部改不动）。 */
    fun slice(bytes: ByteArray, off: Int, length: Int): ByteArray {
        requireRange(bytes, off, length)
        return bytes.copyOfRange(off, off + length)
    }

    /** 越界检查 ⇒ 抛 [IllegalArgumentException]（⚠ 不返回 0、不截断）。 */
    private fun requireRange(bytes: ByteArray, off: Int, length: Int) {
        require(off >= 0) { "偏移不能为负：$off" }
        require(length >= 0) { "长度不能为负：$length" }
        require(off + length <= bytes.size) {
            "越界：off=$off length=$length > 实际长度 ${bytes.size}"
        }
    }
}
