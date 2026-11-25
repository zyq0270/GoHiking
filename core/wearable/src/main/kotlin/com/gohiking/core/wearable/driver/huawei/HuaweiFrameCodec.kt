package com.gohiking.core.wearable.driver.huawei

/**
 * **华为 5A 帧**（经典蓝牙 RFCOMM 之上的应用层帧）。
 *
 * ```
 * [0]   0x5A                魔数
 * [1..2] length（2B 大端）  = **payload 长度 + 1**   ← ⚠ 不是 payload 长度！
 * [3]   control             0=单包 1=首片 2=中片 3=末片
 * [4..] payload             长度 = length - 1
 * 末 2 字节 CRC16（高字节在前）
 * ```
 *
 * ⚠ **payload 的前 2 字节是命令字**（`serviceId << 8 | commandId`，如 `0x0101`），
 * 之后才是 TLV 载荷（实测：0x0101 响应的 43 字节 payload = `01 01` + 41 字节 TLV）。
 *
 * ⚠ **CRC16 = CRC-16/XMODEM**（poly `0x1021`, init `0`），**覆盖范围是整个帧
 * （从 `0x5A` 到 payload 结束）——含魔数本身、不含 CRC 自身**。
 *
 * ⚠ **length = payload + 1** —— 按 payload 长度解析会**整体错位 1 字节**
 * （实测踩过；见 DEV-DESIGN D-84「协议事实必须用真实帧复核」）。
 */
data class HuaweiFrame(
    /** 命令字（payload 前 2 字节）：`serviceId << 8 | commandId`，如 `0x0101`。 */
    val command: Int,
    /** **完整** payload（含前 2 字节命令字；长度 = 帧 length 字段 − 1）。 */
    val payload: ByteArray,
    /** 分片控制位。 */
    val control: HuaweiFrameControl,
) {
    /** TLV 载荷（去掉前 2 字节命令字）。 */
    val tlvBytes: ByteArray
        get() = if (payload.size <= COMMAND_SIZE) {
            ByteArray(0)
        } else {
            payload.copyOfRange(COMMAND_SIZE, payload.size)
        }

    /** 服务号（命令字高字节）。 */
    val serviceId: Int get() = (command shr 8) and 0xFF

    /** 命令号（命令字低字节）。 */
    val commandId: Int get() = command and 0xFF

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiFrame) return false
        return command == other.command &&
            control == other.control &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + control.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        /** 命令字长度（payload 前 2 字节）。 */
        const val COMMAND_SIZE: Int = 2
    }
}

/** 5A 帧的分片控制位。 */
enum class HuaweiFrameControl(val value: Int) {
    /** 单包（不分片）。 */
    SINGLE(0),

    /** 首片。 */
    FIRST(1),

    /** 中片。 */
    MIDDLE(2),

    /** 末片。 */
    LAST(3),
    ;

    companion object {
        /** 控制位 → 枚举（未知值返回 null）。 */
        fun of(value: Int): HuaweiFrameControl? = entries.firstOrNull { it.value == value }
    }
}

/**
 * **5A 帧编解码**（纯 Kotlin ⇒ 可 JVM 单测）。
 *
 * 提供三件套：
 * ① [HuaweiFrameCodec] —— 组帧 / 拆帧 / CRC16；
 * ② [HuaweiFrameReader] —— **字节流 → 帧**（帧可能跨多次读；带重同步）；
 * ③ [HuaweiFrameReassembler] —— **分片重组**（control 1/2/3 → 一个逻辑帧）。
 */
object HuaweiFrameCodec {

    /** 帧魔数。 */
    const val MAGIC: Int = 0x5A

    /** 帧头长度（魔数 1 + length 2 + control 1）。 */
    const val HEADER_SIZE: Int = 4

    /** CRC 长度（2 字节，大端）。 */
    const val CRC_SIZE: Int = 2

    /** 分片重组的字节上限（真机协议规格：102400 字节）。 */
    const val MAX_REASSEMBLED_BYTES: Int = 102_400

    /** 单帧 payload 上限：length = payload + 1，而 length 只有 16 位。 */
    const val MAX_PAYLOAD_BYTES: Int = 0xFFFF - 1

    /**
     * **CRC-16/XMODEM**（poly `0x1021`, init `0`，**不含反射、不异或输出**）。
     *
     * @param offset 起始偏移。
     * @param length 参与计算的字节数。
     * @return 16 位 CRC（**高字节在前**放进帧里）。
     */
    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0
        for (index in offset until offset + length) {
            crc = (crc xor ((data[index].toInt() and 0xFF) shl 8)) and 0xFFFF
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }

    /**
     * 组一帧（**单包**）。
     *
     * @param command 命令字（`serviceId << 8 | commandId`）。
     * @param tlvPayload TLV 载荷（**不含**命令字）。
     * @return 完整帧字节（含魔数 / length / control / payload / CRC）。
     */
    fun encode(command: Int, tlvPayload: ByteArray): ByteArray {
        require(tlvPayload.size <= MAX_PAYLOAD_BYTES - HuaweiFrame.COMMAND_SIZE) {
            "TLV payload too large: ${tlvPayload.size}"
        }
        val payload = ByteArray(HuaweiFrame.COMMAND_SIZE + tlvPayload.size)
        payload[0] = ((command shr 8) and 0xFF).toByte()
        payload[1] = (command and 0xFF).toByte()
        tlvPayload.copyInto(payload, HuaweiFrame.COMMAND_SIZE)
        return encodeRaw(payload, HuaweiFrameControl.SINGLE)
    }

    /**
     * 组一帧（**原始 payload**，供分片用：分片时 payload 首字节是片序号）。
     */
    fun encodeRaw(payload: ByteArray, control: HuaweiFrameControl): ByteArray {
        require(payload.size <= MAX_PAYLOAD_BYTES) {
            "Frame payload too large: ${payload.size}"
        }
        val length = payload.size + 1 // ⚠ length = payload 长度 + 1
        val frame = ByteArray(HEADER_SIZE + payload.size + CRC_SIZE)
        frame[0] = MAGIC.toByte()
        frame[1] = ((length shr 8) and 0xFF).toByte()
        frame[2] = (length and 0xFF).toByte()
        frame[3] = control.value.toByte()
        payload.copyInto(frame, HEADER_SIZE)
        val crc = crc16(frame, 0, frame.size - CRC_SIZE)
        frame[frame.size - 2] = ((crc shr 8) and 0xFF).toByte()
        frame[frame.size - 1] = (crc and 0xFF).toByte()
        return frame
    }

    /**
     * 拆一帧（**单包**）。
     *
     * @return 拆出的帧；**长度不对 / CRC 不过 / 魔数不对 ⇒ null**（调用方重同步）。
     */
    fun decode(frame: ByteArray): HuaweiFrame? {
        if (frame.size < HEADER_SIZE + CRC_SIZE) return null
        if ((frame[0].toInt() and 0xFF) != MAGIC) return null
        val length = ((frame[1].toInt() and 0xFF) shl 8) or (frame[2].toInt() and 0xFF)
        if (length < 1) return null
        val expectedSize = length + HEADER_SIZE + CRC_SIZE - 1
        if (frame.size != expectedSize) return null
        val expectedCrc = ((frame[frame.size - 2].toInt() and 0xFF) shl 8) or
            (frame[frame.size - 1].toInt() and 0xFF)
        if (expectedCrc != crc16(frame, 0, frame.size - CRC_SIZE)) return null
        val control = HuaweiFrameControl.of(frame[3].toInt() and 0xFF) ?: return null
        val payload = frame.copyOfRange(HEADER_SIZE, frame.size - CRC_SIZE)
        if (payload.size < HuaweiFrame.COMMAND_SIZE) return null
        val command = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        return HuaweiFrame(command = command, payload = payload, control = control)
    }
}

/**
 * **字节流 → 帧**（帧可能**跨多次读**到达）。
 *
 * - 攒够一帧才吐出；
 * - 魔数不对 ⇒ **重同步**（跳过 1 字节继续找 `0x5A`），不因一个坏字节丢掉整条流；
 * - CRC 校验失败 ⇒ 丢掉这一帧并重同步（**不**把坏帧交给上层）。
 */
class HuaweiFrameReader {

    private var buffer = ByteArray(0)

    /**
     * 灌入一段字节。
     *
     * @return 拆出的**完整原始帧**（每帧含魔数 / length / control / payload / CRC）。
     */
    fun push(chunk: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        buffer = buffer + chunk
        val frames = mutableListOf<ByteArray>()
        var offset = 0
        while (true) {
            val magicIndex = indexOfMagic(buffer, offset)
            if (magicIndex < 0) {
                // 没有魔数 ⇒ 只保留末尾可能是半个魔数的一个字节
                offset = buffer.size - 1
                break
            }
            offset = magicIndex
            if (buffer.size - offset < HuaweiFrameCodec.HEADER_SIZE) break
            val length = ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
                (buffer[offset + 2].toInt() and 0xFF)
            if (length < 1) {
                // length 非法 ⇒ 重同步（跳过这个魔数）
                offset += 1
                continue
            }
            val total = length + HuaweiFrameCodec.HEADER_SIZE + HuaweiFrameCodec.CRC_SIZE - 1
            if (buffer.size - offset < total) break // 还没攒够 ⇒ 等下一段
            val frame = buffer.copyOfRange(offset, offset + total)
            offset += total
            if (HuaweiFrameCodec.decode(frame) != null) {
                frames += frame
            }
        }
        buffer = if (offset >= buffer.size) {
            ByteArray(0)
        } else {
            buffer.copyOfRange(offset, buffer.size)
        }
        return frames
    }

    /** 缓冲里还剩多少字节（未成帧）。 */
    val pendingBytes: Int get() = buffer.size

    private fun indexOfMagic(data: ByteArray, from: Int): Int {
        for (index in from until data.size) {
            if ((data[index].toInt() and 0xFF) == HuaweiFrameCodec.MAGIC) return index
        }
        return -1
    }
}

/**
 * **分片重组**（control 1=首片 / 2=中片 / 3=末片 → 一个逻辑帧）。
 *
 * ⚠ 分片时**每片的 payload 首字节是片序号** ⇒ 重组时要去掉它；
 * 逻辑 payload = 各片数据依次拼接（其前 2 字节仍是命令字）。
 */
class HuaweiFrameReassembler(
    private val maxBytes: Int = HuaweiFrameCodec.MAX_REASSEMBLED_BYTES,
) {

    private val fragments = mutableListOf<ByteArray>()
    private var fragmentBytes = 0
    private var collecting = false

    /**
     * 收一帧。
     *
     * @return 重组完成的**逻辑帧**；单包帧直接返回；分片未完成或非法 ⇒ null。
     */
    fun accept(frame: HuaweiFrame): HuaweiFrame? {
        return when (frame.control) {
            HuaweiFrameControl.SINGLE -> {
                reset()
                frame
            }
            HuaweiFrameControl.FIRST -> {
                reset()
                collecting = true
                appendFragment(fragmentData(frame))
                null
            }
            HuaweiFrameControl.MIDDLE -> {
                if (!collecting || !appendFragment(fragmentData(frame))) return null
                null
            }
            HuaweiFrameControl.LAST -> {
                if (!collecting || !appendFragment(fragmentData(frame))) return null
                val payload = ByteArray(fragmentBytes)
                var offset = 0
                for (part in fragments) {
                    part.copyInto(payload, offset)
                    offset += part.size
                }
                reset()
                if (payload.size < HuaweiFrame.COMMAND_SIZE) return null
                val command = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                HuaweiFrame(
                    command = command,
                    payload = payload,
                    control = HuaweiFrameControl.SINGLE,
                )
            }
        }
    }

    /** 当前是否正在攒分片（用于诊断）。 */
    val pendingFragments: Int get() = fragments.size

    /** 分片数据（去掉首字节的片序号）。 */
    private fun fragmentData(frame: HuaweiFrame): ByteArray =
        if (frame.payload.size <= 1) {
            ByteArray(0)
        } else {
            frame.payload.copyOfRange(1, frame.payload.size)
        }

    /** 超限时立即丢弃整组，避免末片到达前无界积累。 */
    private fun appendFragment(data: ByteArray): Boolean {
        if (fragmentBytes > maxBytes || data.size > maxBytes - fragmentBytes) {
            reset()
            return false
        }
        fragments += data
        fragmentBytes += data.size
        return true
    }

    private fun reset() {
        fragments.clear()
        fragmentBytes = 0
        collecting = false
    }
}
