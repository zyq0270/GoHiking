package com.gohiking.core.wearable.driver.jring

/**
 * 小端字节读写工具（JRing 私有协议的字段全是小端；SDK `utils/c.smali:217` 证据）。
 *
 * ⚠ **纯 Kotlin、无 Android 依赖** ⇒ 可 JVM 单测。
 * 时间戳一律是 epoch 秒 / 毫秒，由调用方明确单位（不做隐式换算）。
 */
object RingBytes {

    /** 读 1 个无符号字节。 */
    fun u8(src: ByteArray, offset: Int): Int = src[offset].toInt() and 0xFF

    /** 读小端 16 位无符号数。 */
    fun readLe16(src: ByteArray, offset: Int): Int =
        u8(src, offset) or (u8(src, offset + 1) shl 8)

    /** 读小端 24 位无符号数。 */
    fun readLe24(src: ByteArray, offset: Int): Int =
        u8(src, offset) or (u8(src, offset + 1) shl 8) or (u8(src, offset + 2) shl 16)

    /** 读小端 32 位无符号数（返回 Long，避免符号位问题）。 */
    fun readLe32(src: ByteArray, offset: Int): Long =
        u8(src, offset).toLong() or
            (u8(src, offset + 1).toLong() shl 8) or
            (u8(src, offset + 2).toLong() shl 16) or
            (u8(src, offset + 3).toLong() shl 24)

    /** 写小端 16 位无符号数。 */
    fun writeLe16(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    /** 写小端 32 位无符号数。 */
    fun writeLe32(dst: ByteArray, offset: Int, value: Long) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value shr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value shr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    /** 把字节数组转成「空格分隔大写 hex」（SDK 内部表示法，`utils/m.smali:746`）。 */
    fun toHexParts(data: ByteArray): String =
        data.joinToString(separator = " ") { byte ->
            "%02X".format(java.util.Locale.ROOT, byte.toInt() and 0xFF)
        }
}
