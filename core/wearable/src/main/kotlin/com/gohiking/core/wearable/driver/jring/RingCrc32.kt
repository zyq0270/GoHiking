package com.gohiking.core.wearable.driver.jring

/**
 * 厂商 CRC-32（SDK `utils/e.smali:378-528`；实机逐字节验证）。
 *
 * 参数：poly `0xEDB88320`、init `0xB5A650AA`、反射、xorout `0xFFFFFFFF`。
 *
 * ⚠ 纯 Kotlin、无 Android 依赖 ⇒ 可 JVM 单测。
 */
object RingCrc32 {

    /** 反射多项式（poly）。 */
    private const val CRC_POLYNOMIAL: Int = 0xEDB88320.toInt()

    /** 初值（init）：SDK 传入的 `0x4A59AF55` 与 `0xFFFFFFFF` 异或的结果。 */
    private const val CRC_INIT: Int = 0xB5A650AA.toInt()

    /**
     * 厂商 CRC-32。
     *
     * ```
     * crc = 0xB5A650AA
     * for byte in data:
     *     v = (byte ^ (crc & 0xFF)) & 0xFF
     *     repeat(8) { if (v & 1 != 0) v = v xor 0xEDB88320; v = v ushr 1 }
     *     crc = (v xor (crc ushr 8)) and 0xFFFFFFFF
     * return (crc xor 0xFFFFFFFF) and 0xFFFFFFFF
     * ```
     */
    fun crc32Ring(data: ByteArray): Int {
        var crc = CRC_INIT
        for (byte in data) {
            var value = (byte.toInt() xor (crc and 0xFF)) and 0xFF
            repeat(8) {
                if (value and 1 != 0) value = value xor CRC_POLYNOMIAL
                value = value ushr 1
            }
            crc = value xor (crc ushr 8)
        }
        return crc.inv()
    }

    /**
     * `0x0C` 设备信息回包的**自校验**：CRC32(b1..b15) == LE32(b16..b19)。
     *
     * 帧长不对 / 不是 `0x0C` 回包 ⇒ false。
     */
    fun verifyDeviceInfo(frame: ByteArray): Boolean {
        if (frame.size != RingFrameCodec.FRAME_LENGTH) return false
        if ((frame[0].toInt() and 0xFF) != RingCommandCode.GET_DEVICE_INFO.code) return false
        val expected = RingBytes.readLe32(frame, 16).toInt()
        return crc32Ring(frame.copyOfRange(1, 16)) == expected
    }
}
