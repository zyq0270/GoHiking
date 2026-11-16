package com.gohiking.core.wearable.driver.jring

/**
 * JRing 帧编解码（实机抓包；docs/BLE-RING-INTEGRATION.md §1.1 / §10 J1）。
 *
 * 帧格式：
 * ```
 * byte[0]      = 命令码（请求）/ 回包码（响应）
 * byte[1..19]  = 命令特定的参数 / 字段，未用补 0
 * 固定长度 20 字节，常规命令**无校验字节**
 * ```
 *
 * ⚠ 纯 Kotlin、无 Android 依赖 ⇒ 可 JVM 单测。
 */
object RingFrameCodec {

    /** 固定帧长（字节）。 */
    const val FRAME_LENGTH: Int = 20

    /**
     * 组帧：`byte[0]` = 命令码，参数从 `byte[1]` 起铺，未用字节补 0。
     *
     * **不加校验字节**（常规命令无校验；SDK 里的 sum8 只用于历史同步帧 `0xA3`）。
     */
    fun encode(code: RingCommandCode, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= FRAME_LENGTH - 1) {
            "参数超长：${payload.size} > ${FRAME_LENGTH - 1}"
        }
        val frame = ByteArray(FRAME_LENGTH)
        frame[0] = code.code.toByte()
        payload.copyInto(frame, destinationOffset = 1)
        return frame
    }

    /** 组帧（按命令对象）。 */
    fun encode(command: RingCommand): ByteArray = encode(command.code, command.payload())

    /**
     * 拆帧：拆出命令码与参数。
     *
     * @return 帧长不足时返回 null；未知命令码时 [RingFrame.code] 为 null（不崩）。
     */
    fun decode(frame: ByteArray): RingFrame? {
        if (frame.isEmpty()) return null
        val rawCode = frame[0].toInt() and 0xFF
        return RingFrame(
            rawCode = rawCode,
            code = RingCommandCode.fromWire(rawCode),
            payload = frame.copyOfRange(1, frame.size),
        )
    }

    /**
     * **ACK 判定**（教训 3 / §13 陷阱 12）。
     *
     * 设备对每条写命令会**原样回显同字节** ⇒ ACK 与业务数据首字节相同，
     * 判据是「整帧与刚写出去的 20 字节完全相同」。
     *
     * 内容完全相同 ⇒ 首字节（命令码）必然相同 ⇒ 同时满足「回包首字节等于当前命令码」。
     *
     * @param frame 收到的回包。
     * @param lastWrittenFrame 最近一次写出去的帧；null = 还没写过 ⇒ 不是 ACK。
     */
    fun isAckEcho(frame: ByteArray, lastWrittenFrame: ByteArray?): Boolean =
        lastWrittenFrame != null &&
            frame.size == FRAME_LENGTH &&
            lastWrittenFrame.size == FRAME_LENGTH &&
            frame.contentEquals(lastWrittenFrame)
}

/**
 * 拆帧结果（[RingFrameCodec.decode]）。
 *
 * ⚠ 不用 data class：`payload` 是 `ByteArray`，data class 的 equals 会按引用比较（陷阱）。
 */
class RingFrame(
    /** 回包首字节（命令码 / 回包码）。 */
    val rawCode: Int,
    /** 已知命令码；未知码为 null（私有协议无版本协商 ⇒ 不崩）。 */
    val code: RingCommandCode?,
    /** 参数载荷（帧的 byte[1..]）。 */
    val payload: ByteArray,
) {
    override fun toString(): String =
        "RingFrame(rawCode=0x%02X, code=%s)".format(java.util.Locale.ROOT, rawCode, code)
}
