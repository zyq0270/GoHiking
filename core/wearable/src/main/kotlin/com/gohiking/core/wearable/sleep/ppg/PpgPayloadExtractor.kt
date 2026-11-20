package com.gohiking.core.wearable.sleep.ppg

/**
 * **一条 PPG 载荷**（= `sleep_data.bin` 里 type = 2 的 TLV 的**载荷本体**）。
 *
 * @property timeEpochSeconds 载荷里的 `time`（UTC epoch 秒）。
 * @property count 载荷里的 `count`（**峰个数**，⚠ 不是字节数）。
 * @property bytes 载荷的原始字节（从 `time` 开始 ⇒ 可直接喂给 [PpgPeakDecoder.decode]）。
 */
class PpgPayload(
    /** 载荷里的 `time`（UTC epoch 秒）。 */
    val timeEpochSeconds: Long,

    /** 载荷里的 `count`（峰个数）。 */
    val count: Int,

    /** 载荷的原始字节。 */
    val bytes: ByteArray,
) {
    override fun toString(): String =
        "PpgPayload(time=$timeEpochSeconds, count=$count, bytes=${bytes.size})"
}

/**
 * **从 `sleep_data.bin` 的原始字节里抽出 PPG 载荷** —— 让解码器**端到端可用**。
 *
 * ## ⚠ 为什么需要它
 *
 * - `driver/huawei/sleep/HuaweiSleepData` 只记了「条数 / 时间 / 长度」，
 *   **没有把载荷原样留下来** ⇒ ⇒ 光有它**喂不饱** [PpgPeakDecoder]；
 * - ⇒ ⇒ 本对象**照抄**同一套 TLV 走位规则（【实证】取证报告 `SLEEP-FORMAT.md` §6.2），
 *   把 type = 2 的载荷**原样**切出来。
 *
 * ## ⚠ 与 `HuaweiSleepData` 的关系
 *
 * - ⚠ **两份走位规则必须保持一致**（它们读的是同一个文件）
 *   ⇒ ⇒ 若哪天 `HuaweiSleepData` 改了走位规则，**这里也要同步改**；
 * - ⇒ ⇒ 但本文件**只读**、不依赖驱动层 ⇒ ⇒ 驱动层被别的 lane 改动时，本文件不受影响。
 *
 * ## ⚠ 与 native 的两处**刻意差异**
 *
 * 1. **未知 type** ⇒ 跳过 1 字节继续（照官方 `DataIntoCpc::AddAccPpg` 的 `off += 1`）；
 * 2. **长度越界** ⇒ **记录失败位置并停止**（⚠ 不崩、⚠ 不产出半截数据）。
 */
object PpgPayloadExtractor {

    /** TLV `type` = **PPG**。 */
    const val TYPE_PPG: Int = 2

    /**
     * **抽出文件里所有 PPG 载荷**。
     *
     * @param bytes `sleep_data.bin` 的原始字节。
     * @return 载荷列表（⚠ **按文件里的出现顺序**；⚠ 解析失败 ⇒ 返回**已抽到的那些**）。
     */
    fun extract(bytes: ByteArray): List<PpgPayload> {
        val payloads = ArrayList<PpgPayload>()
        var offset = 0
        while (offset < bytes.size) {
            val type = bytes[offset].toInt() and 0xFF
            when (type) {
                TYPE_PPG -> {
                    if (offset + 3 > bytes.size) break
                    val length = (bytes[offset + 1].toInt() and 0xFF) or
                        ((bytes[offset + 2].toInt() and 0xFF) shl 8)
                    val valuePos = offset + 3
                    if (valuePos + length > bytes.size) break
                    if (length >= PpgPeakDecoder.HEADER_BYTES) {
                        val payloadBytes = bytes.copyOfRange(valuePos, valuePos + length)
                        payloads.add(
                            PpgPayload(
                                timeEpochSeconds = readU32LittleEndian(payloadBytes, 0),
                                count = payloadBytes[PpgPeakDecoder.TIME_BYTES].toInt() and 0xFF,
                                bytes = payloadBytes,
                            ),
                        )
                    }
                    offset = valuePos + length
                }

                1 -> {
                    // ⚠ ACC：`[len:u8]` 在 off+1，载荷从 off+2 开始
                    if (offset + 2 > bytes.size) break
                    val length = bytes[offset + 1].toInt() and 0xFF
                    val valuePos = offset + 2
                    if (valuePos + length > bytes.size) break
                    offset = valuePos + length
                }

                else -> {
                    // ⚠⚠【实证】官方对未知 type 的处理就是 `off += 1`（跳过 1 字节，继续）
                    offset += 1
                }
            }
        }
        return payloads
    }

    /**
     * **一步到位：文件 ⇒ 峰列表**（把抽载荷 + 解码串起来）。
     *
     * ⚠ **失败的载荷被跳过**（⚠ **不编数据**）⇒ ⇒ 返回值里**只有**解成功的峰。
     *
     * @param bytes `sleep_data.bin` 的原始字节。
     * @return 峰列表（⚠ 按文件顺序 ⇒ ⚠ **不保证时间全局有序** ⇒ 用之前请自己排）。
     */
    fun extractPeaks(bytes: ByteArray): List<PpgPeak> {
        val peaks = ArrayList<PpgPeak>()
        for (payload in extract(bytes)) {
            val result = PpgPeakDecoder.decode(payload.bytes)
            if (result.isSuccess) peaks.addAll(result.peaks)
        }
        return peaks
    }
}
