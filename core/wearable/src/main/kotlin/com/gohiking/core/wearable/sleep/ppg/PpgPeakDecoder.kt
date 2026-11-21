package com.gohiking.core.wearable.sleep.ppg

/**
 * **一条 PPG 记录的解码结果**（成功 / 失败都有结构，⚠ **不抛异常**）。
 *
 * @property peaks 解出来的**峰列表**（⚠ 失败 ⇒ 空列表；⚠ **绝不编数据**）。
 * @property failureReason 失败原因（⚠ `null` = 成功）。
 * @property timeSegmentIndex 哪一段是**峰时刻**（`0` = 段一、`1` = 段二；⚠ 失败 ⇒ `null`）。
 * @property amplitudeSegmentIndex 哪一段是**幅度**（同上）。
 * @property assignmentLabel 采用的**段角色方案**（如「报告段序」/「段序写反」）。
 * @property suspiciousPeakIndices **可疑峰**的下标（⚠ **不丢弃**，只是标出来）。
 * @property consumedBytes 实际消费的字节数。
 */
data class PpgPeakDecodeResult(
    /** 解出来的峰列表（⚠ 失败 ⇒ 空列表）。 */
    val peaks: List<PpgPeak>,

    /** 失败原因（`null` = 成功）。 */
    val failureReason: String?,

    /** 哪一段是峰时刻（`0` = 段一、`1` = 段二；失败 ⇒ `null`）。 */
    val timeSegmentIndex: Int?,

    /** 哪一段是幅度（失败 ⇒ `null`）。 */
    val amplitudeSegmentIndex: Int?,

    /** 采用的段角色方案。 */
    val assignmentLabel: String,

    /** 可疑峰的下标（⚠ **不丢弃**，只是标出来）。 */
    val suspiciousPeakIndices: List<Int>,

    /** 实际消费的字节数。 */
    val consumedBytes: Int,
) {
    /** 解码是否成功。 */
    val isSuccess: Boolean get() = failureReason == null

    /** 可疑峰的个数。 */
    val suspiciousPeakCount: Int get() = suspiciousPeakIndices.size
}

/**
 * **PPG 载荷的顶层解码器** —— 华为 `PpgProtocol::TlvParse` + `Unpress` 的 Kotlin 重写。
 *
 * ## ⭐ 载荷布局（【实证】，取证报告 `SLEEP-PPG.md` §3.1）
 *
 * ```
 * [time:u32 LE 秒][count:u8][tag1:u8][块1][tag2:u8][块2]
 * ```
 *
 * - `tag` = `0xBB`（增量编码）/ `0xAA`（原始 u16 数组）；⚠ **两个段的 tag 可以不同**；
 * - 两块**各产出 `count` 个 u16** ⇒ ⇒ **采样点数 = `count`**（⚠ 不是字节数！）。
 *
 * ## ⭐ 峰装配公式（【实证】§3.5）
 *
 * ```
 * 峰时刻(ms) = time(秒) × 1000 + X × 10      // X = 峰时刻段的值（10 ms 单位）
 * 幅度       = Y                               // Y = 幅度段的值（u16 无符号、无缩放）
 * ```
 *
 * ## ⚠⚠ 段语义自检（自动对调）
 *
 * - 【实证】**段二 = 峰时刻**（Codec-B，相对转义 ⇒ 只增 ⇒ 单调）、
 *   **段一 = 幅度**（Codec-A，绝对转义 ⇒ 可下降）；
 * - ⇒ ⇒ 判据 = **峰时刻严格递增**（`libCPC.so` 的 `CPCCore::addPTAndAMP` 就是这么要求的）；
 * - ⇒ ⇒ 若按报告段序解出来的时刻**不严格递增** ⇒ ⇒ **自动交换两段的角色再解一次**
 *   ⇒ ⇒ 仍不满足 ⇒ **返回失败**（⚠ **不硬解、不编数据**）。
 *
 * ## ⚠⚠ 免费判据（**标记为可疑，不丢弃**）
 *
 * | 判据 | 含义 | 处置 |
 * |---|---|---|
 * | `X ≤ 999` | 峰不得落到下一秒（`X × 10 < 1000` ms） | 超了 ⇒ 该峰**标为可疑** |
 * | `RR ∈ [300, 2000] ms` | 生理区间 | 超了 ⇒ 该 RR 两端**标为可疑** |
 *
 * ⚠ **取舍（写在这里，别再问）**：可疑峰**保留在结果里**、**只标出来**，
 * ⇒ ⇒ 「静默丢弃」会让人以为数据是干净的 ⇒ ⇒ **由下游决定要不要用**
 * （特征链的做法：RR 越界 ⇒ **该分钟整体不可用**，见 `PpgPeakMetrics`）。
 *
 * ## ⚠ 健壮性（**返回失败，绝不抛未捕获异常，绝不猜**）
 *
 * - 载荷太短 ⇒ 失败；
 * - `count == 0` ⇒ 失败；
 * - tag 未知（既不是 `0xBB` 也不是 `0xAA`）⇒ 失败
 *   （⚠ native 的做法是「跳过这一段」，那会产出**半截数据** ⇒ ⇒ 我们更严格）；
 * - `count` 与实际字节数不符（解完还有余字节）⇒ 失败。
 */
object PpgPeakDecoder {

    /** **`time` 字段的字节数**（u32 LE）。 */
    const val TIME_BYTES: Int = 4

    /** **`count` 字段的字节数**（u8）。 */
    const val COUNT_BYTES: Int = 1

    /** **载荷的定长头部字节数**（`time` 4 + `count` 1）。 */
    const val HEADER_BYTES: Int = TIME_BYTES + COUNT_BYTES

    /** **峰时刻的量化（毫秒）**（【实证】`X × 10`）。 */
    const val PEAK_TIME_QUANTUM_MS: Long = 10L

    /** **段内偏移的上限**（【实证】`X ≤ 999` ⇒ 峰才落在这 1 秒里）。 */
    const val MAX_OFFSET_IN_SECOND: Int = 999

    /** **RR 间期的生理下界（毫秒）**（= 200 bpm）。 */
    const val MIN_RR_MS: Long = 300L

    /** **RR 间期的生理上界（毫秒）**（= 30 bpm）。 */
    const val MAX_RR_MS: Long = 2000L

    /**
     * **解一条 PPG 载荷**。
     *
     * @param payload **载荷本体**（从 `time` 开始 ⇒ `[time][count][tag1][块1][tag2][块2]`）。
     * @return 解码结果（⚠ **任何输入都不抛异常**）。
     */
    fun decode(payload: ByteArray): PpgPeakDecodeResult {
        // ⚠ 最少也要有：头部 5 字节 + 两个 tag 各 1 字节
        if (payload.size < HEADER_BYTES + 2) {
            return failure("载荷太短（${payload.size} 字节，至少 ${HEADER_BYTES + 2} 字节）")
        }
        val timeSeconds = readU32LittleEndian(payload, 0)
        val count = payload[TIME_BYTES].toInt() and 0xFF
        if (count <= 0) {
            return failure("count = 0（这一条记录没有峰）")
        }

        // ---- 段角色自检（见 KDoc）：逐个候选试，谁先满足判据谁赢
        var lastReason = "两段都解不出严格递增的峰时刻 ⇒ 段语义无法确定（不硬解）"
        for (assignment in ASSIGNMENTS) {
            val first = readSegment(payload, HEADER_BYTES, count, assignment.firstCodec)
            // 审查修复：STD-3-01 禁用非空断言操作符 ⇒ 改安全解包（语义不变：解不出就换下一个候选方案）
            val firstInfo = first.info
            if (firstInfo == null) {
                lastReason = "段一解码失败：${first.failureReason}"
                continue
            }
            val secondOffset = HEADER_BYTES + 1 + firstInfo.consumedBytes
            val second = readSegment(payload, secondOffset, count, assignment.secondCodec)
            val secondInfo = second.info
            if (secondInfo == null) {
                lastReason = "段二解码失败：${second.failureReason}"
                continue
            }
            val consumed = secondOffset + 1 + secondInfo.consumedBytes
            // ---- 字节数必须**恰好**对上（`count` 与实际字节数自洽）
            if (consumed != payload.size) {
                lastReason =
                    "count 与实际字节数不符（解到 $consumed 字节，载荷共 ${payload.size} 字节）"
                continue
            }
            val times = if (assignment.timeSegmentIndex == 0) {
                firstInfo.values
            } else {
                secondInfo.values
            }
            val amplitudes = if (assignment.timeSegmentIndex == 0) {
                secondInfo.values
            } else {
                firstInfo.values
            }
            if (!isStrictlyIncreasing(times)) continue
            return assemble(
                timeSeconds = timeSeconds,
                times = times,
                amplitudes = amplitudes,
                timeSegmentIndex = assignment.timeSegmentIndex,
                amplitudeSegmentIndex = 1 - assignment.timeSegmentIndex,
                assignmentLabel = assignment.label,
                consumed = consumed,
            )
        }
        return failure(lastReason)
    }

    // ------------------------------------------------------------------ 内部

    /** **一段用哪个 codec 解**。 */
    private enum class SegmentCodec {
        /** **幅度**（Codec-A：绝对转义 ⇒ 可下降）。 */
        AMPLITUDE,

        /** **峰时刻**（Codec-B：相对转义 ⇒ 只增）。 */
        PEAK_TIME,
    }

    /**
     * **一个「段角色 + codec 绑定」的候选方案**。
     *
     * ⚠⚠ **为什么换 codec 必须重新推导段边界**：两个 codec 消耗的字节数**不一样**
     * （Codec-A = 初值 + `count − 1` 步；Codec-B = 基准 + `count` 步）
     * ⇒ ⇒ **段二的位置取决于用哪个 codec 解段一**
     * ⇒ ⇒ 每个候选都要**从头**走一遍。
     */
    private class Assignment(
        val firstCodec: SegmentCodec,
        val secondCodec: SegmentCodec,
        val timeSegmentIndex: Int,
        val label: String,
    )

    /**
     * **候选方案**（按优先级）。
     *
     * - ① **报告段序**（【实证】）：段一 = 幅度（Codec-A）、段二 = 时刻（Codec-B）；
     * - ② **段序写反**（兜底）：段一 = 时刻（Codec-B）、段二 = 幅度（Codec-A）；
     * - ③ **段序写反、codec 仍按位置**（兜底）：段一 = 时刻（Codec-A）、段二 = 幅度（Codec-B）；
     * - ④ **段序不变、codec 对调**（最后的兜底）：段一 = 时刻（Codec-B）、段二 = 幅度（Codec-A）。
     *
     * ⚠ **①② 与 ③④ 的段边界推导方式相同** ⇒ ⇒ 它们只有「哪段是时刻」不同。
     */
    private val ASSIGNMENTS: List<Assignment> = listOf(
        Assignment(
            firstCodec = SegmentCodec.AMPLITUDE,
            secondCodec = SegmentCodec.PEAK_TIME,
            timeSegmentIndex = 1,
            label = "报告段序",
        ),
        Assignment(
            firstCodec = SegmentCodec.PEAK_TIME,
            secondCodec = SegmentCodec.AMPLITUDE,
            timeSegmentIndex = 0,
            label = "段序写反",
        ),
        Assignment(
            firstCodec = SegmentCodec.AMPLITUDE,
            secondCodec = SegmentCodec.PEAK_TIME,
            timeSegmentIndex = 0,
            label = "段序写反(codec按位置)",
        ),
        Assignment(
            firstCodec = SegmentCodec.PEAK_TIME,
            secondCodec = SegmentCodec.AMPLITUDE,
            timeSegmentIndex = 1,
            label = "段序不变(codec对调)",
        ),
    )

    /** **一段的结构信息**（消耗字节数 + 解出来的值）。 */
    private class SegmentInfo(
        val consumedBytes: Int,
        val values: List<Int>,
    )

    /** **一段的读取结果**。 */
    private class SegmentRead(val info: SegmentInfo?, val failureReason: String?)

    /** **读一段**（按 tag 分派；⚠ **只算边界，不定角色**）。 */
    private fun readSegment(
        payload: ByteArray,
        offset: Int,
        count: Int,
        codec: SegmentCodec,
    ): SegmentRead {
        if (offset < 0 || offset >= payload.size) {
            return SegmentRead(null, "tag 字节越界（offset=$offset）")
        }
        val tag = payload[offset].toInt() and 0xFF
        val dataOffset = offset + 1
        val decode = when (tag) {
            PpgPeakCodec.TAG_INCREMENTAL -> when (codec) {
                SegmentCodec.AMPLITUDE ->
                    PpgPeakCodec.decodeAmplitudeSegment(payload, dataOffset, count)
                SegmentCodec.PEAK_TIME ->
                    PpgPeakCodec.decodePeakTimeSegment(payload, dataOffset, count)
            }

            PpgPeakCodec.TAG_RAW -> PpgPeakCodec.decodeRawSegment(payload, dataOffset, count)
            else -> null
        }
        if (decode == null) {
            val reason = if (tag != PpgPeakCodec.TAG_INCREMENTAL && tag != PpgPeakCodec.TAG_RAW) {
                "未知 tag 0x${tag.toString(16).uppercase().padStart(2, '0')}"
            } else {
                "字节不足（tag=0x${tag.toString(16).uppercase().padStart(2, '0')}）"
            }
            return SegmentRead(null, reason)
        }
        return SegmentRead(
            info = SegmentInfo(
                consumedBytes = decode.consumedBytes,
                values = decode.values,
            ),
            failureReason = null,
        )
    }

    /** **失败结果**。 */
    private fun failure(reason: String): PpgPeakDecodeResult = PpgPeakDecodeResult(
        peaks = emptyList(),
        failureReason = reason,
        timeSegmentIndex = null,
        amplitudeSegmentIndex = null,
        assignmentLabel = "-",
        suspiciousPeakIndices = emptyList(),
        consumedBytes = 0,
    )

    /** **严格递增？**（⚠ 相等也不行 —— CPC 要求 `>`）。 */
    private fun isStrictlyIncreasing(values: List<Int>): Boolean {
        for (index in 1 until values.size) {
            if (values[index] <= values[index - 1]) return false
        }
        return true
    }

    /** **装配峰列表 + 标可疑峰**。 */
    private fun assemble(
        timeSeconds: Long,
        times: List<Int>,
        amplitudes: List<Int>,
        timeSegmentIndex: Int,
        amplitudeSegmentIndex: Int,
        assignmentLabel: String,
        consumed: Int,
    ): PpgPeakDecodeResult {
        val baseMs = timeSeconds * 1000L
        val peaks = ArrayList<PpgPeak>(times.size)
        val suspicious = ArrayList<Int>()
        for (index in times.indices) {
            val offset = times[index]
            val timeMs = baseMs + offset * PEAK_TIME_QUANTUM_MS
            peaks.add(
                PpgPeak(
                    timeMs = timeMs,
                    amplitude = amplitudes[index],
                ),
            )
            // ⚠ 免费判据①：`X ≤ 999`（否则峰会落到下一秒）
            if (offset > MAX_OFFSET_IN_SECOND) suspicious.add(index)
        }
        // ⚠ 免费判据②：RR ∈ [300, 2000] ms
        for (index in 1 until peaks.size) {
            val rr = peaks[index].timeMs - peaks[index - 1].timeMs
            if (rr < MIN_RR_MS || rr > MAX_RR_MS) {
                if (!suspicious.contains(index)) suspicious.add(index)
                if (!suspicious.contains(index - 1)) suspicious.add(index - 1)
            }
        }
        return PpgPeakDecodeResult(
            peaks = peaks,
            failureReason = null,
            timeSegmentIndex = timeSegmentIndex,
            amplitudeSegmentIndex = amplitudeSegmentIndex,
            assignmentLabel = assignmentLabel,
            suspiciousPeakIndices = suspicious.sorted(),
            consumedBytes = consumed,
        )
    }
}
