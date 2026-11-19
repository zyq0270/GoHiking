package com.gohiking.core.wearable.driver.huawei.sleep

/**
 * **`sleep_data.bin` 里的一条加速度记录**（TLV `type = 1`）。
 *
 * ## ⭐ 布局（【实证】，取证报告 `SLEEP-FORMAT.md` §6.2）
 *
 * ```
 * [0x01][len:u8 = 6][time:u32 LE][status:u16 LE]     ← 记录总长 = len + 2 = 8 字节
 * ```
 *
 * ⚠ **长度字段是 1 字节（u8）** —— 别跟 PPG 的 u16 搞混（取证报告 §6.2 的对照表）。
 *
 * @property timeEpochSeconds 该条记录的**绝对 UTC epoch 秒**（**不是**相对偏移）。
 * @property unknownStatusBits 【未知】`status`（u16）—— **位域，位含义未确定**
 *   （取证报告 U3；官方 `OneDataIntoCpc::GetBitVal(unsigned short, unsigned int)` 表明它是位域）。
 *   ⚠⚠ **不是睡眠阶段码** ⇒ 不解读 ⇒ 日志里不打印。
 * @property payloadLength TLV 里声明的**载荷长度**（【推断】应恒为 **6**；
 *   官方 `AccProtocol::TlvParse` 固定按 6 字节取 `time` + `status`）。
 */
data class SleepAccRecord(
    val timeEpochSeconds: Long,
    val unknownStatusBits: Int,
    val payloadLength: Int,
) {
    /**
     * ⚠ **打码的 [toString]** —— 状态位**不打印数值**（语义未知 ⇒ 防止被误读成阶段码）。
     */
    override fun toString(): String =
        "SleepAccRecord(time=$timeEpochSeconds, payloadLength=$payloadLength, " +
            "unknownStatusBits=<unknown>)"
}

/**
 * **`sleep_data.bin` 里的一条 PPG 记录**（TLV `type = 2`）。
 *
 * ## ⭐ 布局（【实证】，取证报告 `SLEEP-FORMAT.md` §6.2）
 *
 * ```
 * [0x02][len:u16 LE][time:u32 LE][count:u8][压缩波形…]   ← 记录总长 = len + 3
 * ```
 *
 * ⚠ **长度字段是 2 字节（u16 LE）**（`PpgProtocol` 的 `m_lenType = 2`）。
 *
 * @property timeEpochSeconds 该条记录的**绝对 UTC epoch 秒**。
 * @property count `count` 字节 = **压缩波形的字节数**（不是采样点数！
 *   官方 `Unpress` 的四个分支说明它是**压缩**后的字节数 ⇒ 取证报告 U4）。
 * @property payloadLength TLV 里声明的**载荷长度**（= `5 + count`，若文件自洽）。
 */
data class SleepPpgRecord(
    val timeEpochSeconds: Long,
    val count: Int,
    val payloadLength: Int,
)

/**
 * **`sleep_data.bin` 的解析结果**（**纯函数** ⇒ 可 JVM 单测）。
 *
 * @property accRecords 加速度记录（**按文件里的出现顺序**）。
 * @property ppgRecords PPG 记录（**按文件里的出现顺序**）。
 * @property unknownTypeCount **未知 type** 的字节个数（官方口径：`off += 1` 跳过）。
 * @property failureOffset 解析**失败的位置**（字节偏移）；**没有失败 ⇒ null**。
 * @property failureReason 失败原因（如「长度越界」）；**没有失败 ⇒ null**。
 * @property consumedBytes 解析停下时**已消费**的字节数（**没有失败 ⇒ 整个文件长度**）。
 */
data class SleepDataParseResult(
    val accRecords: List<SleepAccRecord>,
    val ppgRecords: List<SleepPpgRecord>,
    val unknownTypeCount: Int,
    val failureOffset: Int?,
    val failureReason: String?,
    val consumedBytes: Int,
) {
    /** 有没有解析失败（**失败 = 如实记账**，不抛异常）。 */
    val hasFailure: Boolean get() = failureOffset != null
}

/**
 * **华为表 `sleep_data.bin`（文件类型 15）解析器** —— **纯 Kotlin 纯函数**。
 *
 * ## ⭐ 文件布局（【实证】，取证报告 `SLEEP-FORMAT.md` §6.2）
 *
 * **无文件头**，**TLV 流**：
 *
 * ```
 * off: [type:1B]
 *   type == 1 ⇒ ACC ：[len:u8 ][time:u32 LE][status:u16 LE]           总长 = len + 2
 *   type == 2 ⇒ PPG ：[len:u16][time:u32 LE][count:u8][压缩波形…]      总长 = len + 3
 *   其它      ⇒ **跳过 1 字节**（照官方 `DataIntoCpc::AddAccPpg` 的 `off += 1`）
 * ```
 *
 * ## ⚠⚠ **PPG 波形不解压**
 *
 * 【未知】官方 `PpgProtocol::Unpress / UnpressAmp / UnpressPeak / UnpressIsCompressionAmp`
 * 四个分支的压缩算法**没有反汇编**（取证报告 U4）⇒ ⇒ **我们不解压**
 * ⇒ ⇒ **只记条数 / 时间 / 长度**（⇒ 足够画时间轴、足够核对与 state 区间是否吻合）。
 *
 * ## ⚠⚠ **绝不抛异常**
 *
 * - **未知 type** ⇒ 跳过 1 字节继续（**官方口径**，**不许崩**）；
 * - **长度越界**（声明的 len 超出剩余字节）⇒ **记失败位置 + 原因，停止解析**（不崩）。
 *
 * ## 与官方 native 的**一处刻意差异**（尾部检查更宽松）
 *
 * 【实证】官方 `AccProtocol::TlvParse` 的检查是 `size > valuePos + 6`
 * ⇒ ⇒ 官方要求「载荷后面**还得再有 1 个字节**」⇒ **文件最后一条 ACC 记录会被官方丢掉**。
 * ⇒ ⇒ 本解析器**只要求载荷本身够** ⇒ **最后一条记录能被读出来**
 * ⇒ ⇒ 取证报告 §8.3 判据第 2 条要核的「步长必须精确落在下一个 type 字节上」
 * ⇒ ⇒ **用我们这条记录数去对**（我们更全 ⇒ 官方更少 ⇒ 差 1 条属预期）。
 *
 * ## 证据
 *
 * 取证报告：`…\cases\20261118-huawei-watch\SLEEP-FORMAT.md` §6.2（TLV / 长度宽度）、
 * §8.3（真机验证清单）、§9（U3 / U4 / U11 未明项）。
 */
object HuaweiSleepData {

    /** TLV `type` = **加速度**。 */
    const val TYPE_ACC: Int = 1

    /** TLV `type` = **PPG**。 */
    const val TYPE_PPG: Int = 2

    /**
     * **ACC 载荷的字节数**（【推断】官方固定按 6 字节取：`time` 4 + `status` 2）。
     */
    const val ACC_PAYLOAD_BYTES: Int = 6

    /**
     * **PPG 载荷里「定长头部」的字节数**（`time` 4 + `count` 1 ⇒ 波形从它后面开始）。
     */
    const val PPG_HEADER_BYTES: Int = 5

    /**
     * 解析 `sleep_data.bin`。
     *
     * ## ⚠ 字节序 = **小端**；时间 = **绝对 UTC epoch 秒**
     *
     * @param bytes 文件原始字节（**一个字节都不改**）。
     * @return 解析结果；**任何输入都不抛异常**。
     */
    fun parseSleepData(bytes: ByteArray): SleepDataParseResult {
        if (bytes.isEmpty()) {
            return SleepDataParseResult(
                accRecords = emptyList(),
                ppgRecords = emptyList(),
                unknownTypeCount = 0,
                failureOffset = null,
                failureReason = null,
                consumedBytes = 0,
            )
        }
        val accRecords = mutableListOf<SleepAccRecord>()
        val ppgRecords = mutableListOf<SleepPpgRecord>()
        var unknownTypeCount = 0
        var offset = 0
        var failureOffset: Int? = null
        var failureReason: String? = null
        while (offset < bytes.size) {
            val type = bytes[offset].toInt() and 0xFF
            when (type) {
                TYPE_ACC -> {
                    // ⚠ ACC：`[len:u8]` 在 off+1，载荷从 off+2 开始
                    if (offset + 2 > bytes.size) {
                        failureOffset = offset
                        failureReason = "ACC 长度字段越界"
                        break
                    }
                    val length = bytes[offset + 1].toInt() and 0xFF
                    val valuePos = offset + 2
                    // ⚠ 声明的长度超出剩余字节 ⇒ 越界（官方 `TlvProtocol::Parse` 的 `m_len > remaining` 检查）
                    if (valuePos + length > bytes.size) {
                        failureOffset = offset
                        failureReason = "ACC 长度越界（声明 $length 字节，剩余 ${bytes.size - valuePos}）"
                        break
                    }
                    // ⚠ 载荷本身至少要能放下 time(4) + status(2)
                    if (valuePos + ACC_PAYLOAD_BYTES > bytes.size) {
                        failureOffset = offset
                        failureReason = "ACC 载荷不完整"
                        break
                    }
                    accRecords += SleepAccRecord(
                        timeEpochSeconds = readUInt32LittleEndian(bytes, valuePos),
                        unknownStatusBits = readUInt16LittleEndian(bytes, valuePos + 4),
                        payloadLength = length,
                    )
                    offset = valuePos + length
                }

                TYPE_PPG -> {
                    // ⚠ PPG：`[len:u16 LE]` 在 off+1..off+2，载荷从 off+3 开始
                    if (offset + 3 > bytes.size) {
                        failureOffset = offset
                        failureReason = "PPG 长度字段越界"
                        break
                    }
                    val length = readUInt16LittleEndian(bytes, offset + 1)
                    val valuePos = offset + 3
                    if (valuePos + length > bytes.size) {
                        failureOffset = offset
                        failureReason = "PPG 长度越界（声明 $length 字节，剩余 ${bytes.size - valuePos}）"
                        break
                    }
                    // ⚠ 载荷至少要有 time(4) + count(1)
                    if (valuePos + PPG_HEADER_BYTES > bytes.size) {
                        failureOffset = offset
                        failureReason = "PPG 载荷不完整"
                        break
                    }
                    val count = bytes[valuePos + 4].toInt() and 0xFF
                    // ⚠【实证】官方：`if (size - (valuePos+5) < count) fail`
                    val remaining = bytes.size - (valuePos + PPG_HEADER_BYTES)
                    if (remaining < count) {
                        failureOffset = offset
                        failureReason = "PPG 波形长度不足（count=$count，剩余 $remaining）"
                        break
                    }
                    ppgRecords += SleepPpgRecord(
                        timeEpochSeconds = readUInt32LittleEndian(bytes, valuePos),
                        count = count,
                        payloadLength = length,
                    )
                    offset = valuePos + length
                }

                else -> {
                    // ⚠⚠【实证】官方对未知 type 的处理就是 `off += 1`（跳过 1 字节，继续）
                    unknownTypeCount++
                    offset += 1
                }
            }
        }
        return SleepDataParseResult(
            accRecords = accRecords,
            ppgRecords = ppgRecords,
            unknownTypeCount = unknownTypeCount,
            failureOffset = failureOffset,
            failureReason = failureReason,
            consumedBytes = failureOffset ?: bytes.size,
        )
    }
}
