package com.gohiking.core.wearable.driver.luckring

/**
 * **LuckRing 帧编解码**（Protocol B：20 字节定长子帧）。
 *
 * ⚠ **纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测。
 *
 * ## 帧格式（依据 `transport-evidence.md` §3.1~§3.4）
 *
 * ```
 * 头帧（20 字节）：
 *   [0]      0            头帧标记（非 0 即续帧序号）
 *   [1]      devType      产品类型，恒为 1（PID_618）
 *   [2]      totalPages   续帧数量（见下方「⚠ 歧义」）
 *   [3]      N            序列号 / transaction id —— **本协议 App 侧恒 0**
 *   [4]      cmd          命令类型，**低 4 位有效**
 *   [5]      dataType     业务命令号
 *   [6..7]   0            保留（发送侧写 0、接收侧不读）
 *   [8..9]   payloadLen   载荷总长（u16 LE）
 *   [10..19] payload[0..9]  载荷第 1 段（10 字节）
 *
 * 续帧（20 字节）：
 *   [0]      seq          包序号 1..totalPages
 *   [1..19]  payload      后续 19 字节载荷（源偏移 10 + (seq-1)*19）
 * ```
 *
 * ## ⚠⚠ 头帧 `[2]`（totalPages）的语义歧义 —— **待真机验证**
 *
 * - 【证据 A】发送侧：原厂 `CEProtocolB.getPageNumber()`（`CEProtocolB.java:26-39`）算的是
 *   **续帧数量**（`len <= 10 → 0`；否则 `ceil((len-10)/19)`）⇒ 与本页 [encode] 一致；
 * - 【证据 B】接收侧：原厂 `Analysis` 把 byte2 叫 `totalIndex`（**总包数**），
 *   判定完成用 `currentIndex >= totalIndex`（`CEProtocolB.java:127-128`）；
 * - 【证据 C】`transport-evidence.md` §6.1 的时序图写「续帧 ×(totalIndex-1)，byte0 = 1..totalIndex-1」
 *   +「末帧 byte0 = totalIndex」⇒ **实际操作是「续帧序号 1..N，收满 N 即完成」**。
 *
 * ⇒ 本实现**统一按「[2] = 续帧数量」**：发送侧 = 续帧数量，接收侧 = 续帧序号 1..N 且 `seq >= N` 即完成。
 * ⇒ 并且**额外**用「头帧声明的载荷总长已收满」作为收口条件 ⇒ ⇒ **两种解读都能收口**，
 * ⇒ **不把任何一种解读当定论** ⇒ ⚠ **真机抓到包后必须回来核对本页的 `totalPages` 语义**。
 */
object LuckRingFrameCodec {

    /**
     * **组帧**（App → 设备）：把一条命令拆成「1 个头帧 + N 个续帧」。
     *
     * @param cmd 命令类型。
     * @param dataType 业务命令号。
     * @param payload 载荷（**空载荷合法** ⇒ 只出 1 个头帧）。
     * @return 若干个 **20 字节**子帧，顺序为「头帧、续帧 1、续帧 2 …」。
     * @throws IllegalArgumentException 载荷超过 u16 上限、或页数超过 [LuckRingProtocol.MAX_PAGES]。
     */
    fun encode(
        cmd: LuckRingCmd,
        dataType: LuckRingDataType,
        payload: ByteArray,
    ): List<ByteArray> {
        require(payload.size <= 0xFFFF) {
            "载荷长度超 u16：${payload.size} > 65535"
        }
        val totalPages = pageCountOf(payload.size)
        require(totalPages <= LuckRingProtocol.MAX_PAGES) {
            "本版不支持 > ${LuckRingProtocol.MAX_PAGES} 页的载荷：需要 $totalPages 页" +
                "（⚠ 原厂是写 0xFF 截断 ⇒ 会静默丢数据 ⇒ 本实现直接报错，不截断）"
        }

        val head = ByteArray(LuckRingProtocol.FRAME_SIZE)
        head[0] = 0 // 头帧标记
        head[1] = LuckRingProtocol.DEV_TYPE.toByte()
        head[2] = totalPages.toByte()
        head[3] = 0 // N：App 侧恒 0（transport-evidence.md §3.1）
        head[4] = cmd.code.toByte()
        head[5] = dataType.code.toByte()
        head[6] = 0
        head[7] = 0
        head[8] = (payload.size and 0xFF).toByte()
        head[9] = ((payload.size shr 8) and 0xFF).toByte()
        payload.copyInto(
            destination = head,
            destinationOffset = LuckRingProtocol.HEAD_PAYLOAD_CAPACITY,
            endIndex = minOf(payload.size, LuckRingProtocol.HEAD_PAYLOAD_CAPACITY),
        )

        val frames = ArrayList<ByteArray>(totalPages + 1)
        frames.add(head)

        var offset = LuckRingProtocol.HEAD_PAYLOAD_CAPACITY
        var seq = 1
        while (offset < payload.size) {
            val cont = ByteArray(LuckRingProtocol.FRAME_SIZE)
            cont[0] = seq.toByte()
            val end = minOf(offset + LuckRingProtocol.CONT_PAYLOAD_CAPACITY, payload.size)
            payload.copyInto(destination = cont, destinationOffset = 1, startIndex = offset, endIndex = end)
            frames.add(cont)
            offset = end
            seq++
        }
        return frames
    }

    /**
     * **组 ACK 帧**（App → 设备，确认设备推完的数据 / 确认一条命令）。
     *
     * 布局依据 `transport-evidence.md` §3.5：cmd = ACK(4)、byte2 = 0、byte8..9 = 1、byte10 = 应答码。
     *
     * @param dataType **与被确认命令相同**的 dataType（回包关联键；本协议没有 txid）。
     * @param ackCode 应答码（[LuckRingAck]）。
     */
    fun encodeAck(
        dataType: LuckRingDataType,
        ackCode: Int = LuckRingAck.SUCCESS,
    ): List<ByteArray> {
        require(ackCode in 1..0xFF) { "应答码越界：$ackCode 不在 1..255" }
        return encode(LuckRingCmd.ACK, dataType, byteArrayOf(ackCode.toByte()))
    }

    /**
     * 载荷长度 → **续帧数量**。
     *
     * 依据 `transport-evidence.md` §3.3（原厂 `CEProtocolB.getPageNumber()`）：
     * `len <= 10 → 0`；否则 `ceil((len-10)/19)`。
     */
    fun pageCountOf(payloadSize: Int): Int {
        require(payloadSize >= 0) { "载荷长度不能为负：$payloadSize" }
        if (payloadSize <= LuckRingProtocol.HEAD_PAYLOAD_CAPACITY) return 0
        val rest = payloadSize - LuckRingProtocol.HEAD_PAYLOAD_CAPACITY
        return (rest + LuckRingProtocol.CONT_PAYLOAD_CAPACITY - 1) / LuckRingProtocol.CONT_PAYLOAD_CAPACITY
    }

    /**
     * **拆一个子帧**（设备 → App 方向）。
     *
     * @param frame 收到的字节（≥ 20 字节才有效）。
     * @return 拆帧结果；**帧长 < 20 返回 `null`**（⚠ 不抛异常）；
     *   未知 cmd / 未知 dataType ⇒ 对应字段为 `null`（原值保留在 `rawCmd` / `rawDataType`）。
     */
    fun decodeSubFrame(frame: ByteArray): LuckRingSubFrame? {
        if (frame.size < LuckRingProtocol.FRAME_SIZE) return null
        val head = frame[0].toInt() and 0xFF
        val isHead = head == 0
        if (isHead) {
            val rawCmd = frame[4].toInt() and 0xFF
            val rawDataType = frame[5].toInt() and 0xFF
            return LuckRingSubFrame(
                isHead = true,
                seq = 0,
                devType = frame[1].toInt() and 0xFF,
                totalPages = frame[2].toInt() and 0xFF,
                n = frame[3].toInt() and 0xFF,
                cmd = LuckRingCmd.fromWire(rawCmd),
                dataType = LuckRingDataType.fromWire(rawDataType),
                payloadLength = LuckRingBytes.u16Le(frame, 8),
                payloadPart = LuckRingBytes.slice(frame, 10, LuckRingProtocol.HEAD_PAYLOAD_CAPACITY),
                rawCmd = rawCmd,
                rawDataType = rawDataType,
            )
        }
        // ⚠ 续帧的 byte1..19 **全是载荷** ⇒ byte4/byte5 不是 cmd/dataType ⇒ 一律不解析。
        return LuckRingSubFrame(
            isHead = false,
            seq = head,
            devType = 0,
            totalPages = 0,
            n = 0,
            cmd = null,
            dataType = null,
            payloadLength = 0,
            payloadPart = LuckRingBytes.slice(frame, 1, LuckRingProtocol.CONT_PAYLOAD_CAPACITY),
            rawCmd = 0,
            rawDataType = 0,
        )
    }
}

/**
 * **一个 20 字节子帧**的拆帧结果。
 *
 * ⚠ 头帧与续帧的**语义完全不同** ⇒ 用 [isHead] 区分：
 * - 头帧：byte1..9 是元信息，byte10..19 是载荷；
 * - 续帧：byte0 是序号，**byte1..19 全是载荷** ⇒ [cmd] / [dataType] 恒为 `null`。
 *
 * ⚠ [payloadPart] 是 [ByteArray] ⇒ 本类**手写** `equals` / `hashCode`（按内容比），
 * 否则 data class 的默认实现会按**引用**比 ⇒ 两个内容相同的帧会判「不相等」。
 */
data class LuckRingSubFrame(
    /** 是否头帧（byte0 == 0）。 */
    val isHead: Boolean,
    /** 续帧序号（头帧恒为 0）。 */
    val seq: Int,
    /** 产品类型（头帧才有意义；续帧恒 0）。 */
    val devType: Int,
    /** 头帧声明的续帧数量（续帧恒 0）。 */
    val totalPages: Int,
    /** 序列号 N（App 侧恒 0）。 */
    val n: Int,
    /** 命令类型（未知为 `null`；续帧恒 `null`）。 */
    val cmd: LuckRingCmd?,
    /** 业务命令号（未知为 `null`；续帧恒 `null`）。 */
    val dataType: LuckRingDataType?,
    /** 头帧声明的载荷总长（续帧恒 0）。 */
    val payloadLength: Int,
    /** 本帧携带的载荷片段（头帧 10 字节 / 续帧 19 字节）。 */
    val payloadPart: ByteArray,
    /** 原始 cmd 字节（未知码也保留；续帧恒 0 = 未解析）。 */
    val rawCmd: Int = 0,
    /** 原始 dataType 字节（未知码也保留；续帧恒 0 = 未解析）。 */
    val rawDataType: Int = 0,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LuckRingSubFrame) return false
        return isHead == other.isHead &&
            seq == other.seq &&
            devType == other.devType &&
            totalPages == other.totalPages &&
            n == other.n &&
            cmd == other.cmd &&
            dataType == other.dataType &&
            payloadLength == other.payloadLength &&
            payloadPart.contentEquals(other.payloadPart) &&
            rawCmd == other.rawCmd &&
            rawDataType == other.rawDataType
    }

    override fun hashCode(): Int {
        var result = isHead.hashCode()
        result = 31 * result + seq
        result = 31 * result + devType
        result = 31 * result + totalPages
        result = 31 * result + n
        result = 31 * result + (cmd?.hashCode() ?: 0)
        result = 31 * result + (dataType?.hashCode() ?: 0)
        result = 31 * result + payloadLength
        result = 31 * result + payloadPart.contentHashCode()
        result = 31 * result + rawCmd
        result = 31 * result + rawDataType
        return result
    }
}

/**
 * **重组完成的一条消息**（头帧元信息 + 完整载荷）。
 *
 * ⚠ [payload] 是 [ByteArray] ⇒ 手写 `equals` / `hashCode`（按内容比）。
 */
data class LuckRingMessage(
    /** 完整载荷（按头帧声明的总长截断）。 */
    val payload: ByteArray,
    /** 命令类型（未知为 `null`）。 */
    val cmd: LuckRingCmd?,
    /** 业务命令号（未知为 `null`）。 */
    val dataType: LuckRingDataType?,
    /** 原始 cmd 字节。 */
    val rawCmd: Int,
    /** 原始 dataType 字节。 */
    val rawDataType: Int,
    /** 产品类型。 */
    val devType: Int,
    /** 序列号 N（App 侧恒 0）。 */
    val n: Int,
    /** 头帧声明的续帧数量。 */
    val totalPages: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LuckRingMessage) return false
        return payload.contentEquals(other.payload) &&
            cmd == other.cmd &&
            dataType == other.dataType &&
            rawCmd == other.rawCmd &&
            rawDataType == other.rawDataType &&
            devType == other.devType &&
            n == other.n &&
            totalPages == other.totalPages
    }

    override fun hashCode(): Int {
        var result = payload.contentHashCode()
        result = 31 * result + (cmd?.hashCode() ?: 0)
        result = 31 * result + (dataType?.hashCode() ?: 0)
        result = 31 * result + rawCmd
        result = 31 * result + rawDataType
        result = 31 * result + devType
        result = 31 * result + n
        result = 31 * result + totalPages
        return result
    }
}

/** **重组失败的原因**（⚠ 失败**不抛异常**，一律带原因返回）。 */
enum class LuckRingReassemblyFailure {
    /** 帧长不足 20 字节。 */
    SHORT_FRAME,

    /** 收到续帧，但当前**没有**在重组的消息（没有头帧）。 */
    UNEXPECTED_CONTINUATION,

    /** 续帧**跳号**（序号不连续）⇒ 当前消息作废。 */
    SEQUENCE_GAP,
}

/**
 * **重组结果**（密封 ⇒ 调用方 `when` 不会漏分支）。
 */
sealed interface LuckRingReassembly {

    /** **还没收全**（等续帧）。 */
    data object Pending : LuckRingReassembly

    /** **收全了**。 */
    data class Complete(val message: LuckRingMessage) : LuckRingReassembly

    /** **失败**（⚠ 当前消息已作废，调用方可以等下一条头帧）。 */
    data class Failed(val reason: LuckRingReassemblyFailure) : LuckRingReassembly
}

/**
 * **有状态的消息重组器**（设备 → App 方向）。
 *
 * ⚠ 语义依据 `transport-evidence.md` §3.4（原厂 `CEProtocolB.Analysis`）：
 * - 头帧开始一条新消息；
 * - 续帧序号**必须连续**（原厂 `:113-117` 打印「收到了跳变的字节数组」并**丢弃该帧**）
 *   ⇒ 本实现**丢弃整条消息**并返回失败（不抛异常）；
 * - 载荷 = 头帧的 10 字节 + 每个续帧的 19 字节，**按头帧 `[8..9]` 声明的总长截断**；
 * - 头帧声明总长 0 ⇒ **空载荷消息**。
 *
 * ⚠ 完成条件有两道（见 [LuckRingFrameCodec] 的「⚠⚠ 头帧 `[2]` 的语义歧义」）：
 * 1. 续帧序号收满 `seq >= totalPages`；
 * 2. **已经按声明的总长收满**（⇒ 「[2] = 总包数」那种解读也能收口）。
 */
class LuckRingReassembler {

    /** 当前正在重组的头帧（无则 `null`）。 */
    private var head: LuckRingSubFrame? = null

    /** 当前已收到的载荷字节。 */
    private var buffer: ByteArray = ByteArray(0)

    /** 下一个**期望**的续帧序号（从 1 开始）。 */
    private var expectedSeq: Int = 1

    /** 喂入一个 20 字节子帧。 */
    fun accept(frame: ByteArray): LuckRingReassembly {
        val sub = LuckRingFrameCodec.decodeSubFrame(frame)
            ?: return LuckRingReassembly.Failed(LuckRingReassemblyFailure.SHORT_FRAME)
        return accept(sub)
    }

    /** 喂入一个已拆好的子帧。 */
    fun accept(sub: LuckRingSubFrame): LuckRingReassembly {
        if (sub.isHead) {
            // ⚠ 头帧开始一条**新**消息（上一条没收完就作废）。
            head = sub
            buffer = sub.payloadPart.copyOf()
            expectedSeq = 1
            return finishIfComplete(sub)
        }
        val currentHead = head
            ?: return LuckRingReassembly.Failed(LuckRingReassemblyFailure.UNEXPECTED_CONTINUATION)
        if (sub.seq != expectedSeq) {
            // ⚠⚠ 跳号 ⇒ **丢弃当前消息**（不抛异常）。
            reset()
            return LuckRingReassembly.Failed(LuckRingReassemblyFailure.SEQUENCE_GAP)
        }
        buffer = buffer + sub.payloadPart
        expectedSeq++
        return finishIfComplete(currentHead)
    }

    /** 丢弃当前消息（复位）。 */
    fun reset() {
        head = null
        buffer = ByteArray(0)
        expectedSeq = 1
    }

    /** 当前是否正在重组一条消息。 */
    fun hasPendingMessage(): Boolean = head != null

    /** 收口判定 + 产出结果。 */
    private fun finishIfComplete(currentHead: LuckRingSubFrame): LuckRingReassembly {
        val declared = currentHead.payloadLength
        val receivedPages = expectedSeq - 1
        val completeByPage = receivedPages >= currentHead.totalPages
        val completeByLength = buffer.size >= declared
        if (!completeByPage && !completeByLength) return LuckRingReassembly.Pending
        val payload = if (declared <= 0) {
            ByteArray(0)
        } else {
            buffer.copyOf(minOf(declared, buffer.size))
        }
        val message = LuckRingMessage(
            payload = payload,
            cmd = currentHead.cmd,
            dataType = currentHead.dataType,
            rawCmd = currentHead.rawCmd,
            rawDataType = currentHead.rawDataType,
            devType = currentHead.devType,
            n = currentHead.n,
            totalPages = currentHead.totalPages,
        )
        reset()
        return LuckRingReassembly.Complete(message)
    }
}
