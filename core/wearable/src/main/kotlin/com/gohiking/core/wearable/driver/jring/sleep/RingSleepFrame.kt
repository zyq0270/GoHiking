package com.gohiking.core.wearable.driver.jring.sleep

import com.gohiking.core.wearable.driver.jring.RingBytes
import java.util.Locale
import timber.log.Timber

/**
 * **JRing 睡眠回包**的解析结果（**密封类** ⇒ 三种结果穷尽 ⇒ 调用方 `when` 不会漏分支）。
 *
 * ## ⚠⚠ 为什么是「三种结果」而不是「一种」
 *
 * - 【实证】官方 SDK 把 **`0x11` 回包**当「按天取睡眠」的逐分钟流
 *   （`BluetoothLeService.java:3694-3708`）⇒ ⇒ 这是**唯一有布局证据**的回包；
 * - 【实证】但 `getDataByDay(type=2)`（= 取睡眠）**实际发出的命令码是 `0x16`**
 *   （`BluetoothLeService.java:6216`）⇒ ⇒ **请求码与回包码不对称**；
 * - 【未知】真机上这条链路到底回 `0x11` 还是 `0x16`（**没有硬件 ⇒ 没验过**）
 *   ⇒ ⇒ **两种都得认**（所有者裁定）⇒ ⇒ `0x16` 走 [UnknownDayData]。
 *
 * ## ⚠⚠ 红线：**不猜 `0x16` 的布局**
 *
 * 【实证】官方 SDK 把 **`0x16` 回包**当「逐分钟心率明细」（`BluetoothLeService.java:3741-3770`）
 * ⇒ ⇒ 它**既可能是**睡眠、**也可能是**心率 ⇒ ⇒ **布局【未知】** ⇒ ⇒
 * ⇒ ⇒ **绝不**把它解析成分钟值 ⇒ ⇒ 只**原样留字节**（将来有硬件时靠它定位布局）。
 */
sealed interface RingSleepFrame {

    /**
     * **逐分钟睡眠帧**（回包码 `0x11`）。
     *
     * ## ⭐ 帧布局（【实证】`BluetoothLeService.java:3694-3708` + 取证报告 §3.2）
     *
     * ```
     * 0x11 回包（20 字节）：
     *   [0]      0x11                 回包码
     *   [1..4]   u32 LE               本帧**首分钟**的绝对时间戳（epoch 秒）
     *   [5..19]  15 × u8              15 个「逐分钟睡眠值」，每值 = 1 分钟
     * ```
     *
     * ⚠ **一分钟一个字节、15 分钟一帧** ⇒ **一天 = 96 帧**（96 × 15 = 1440 = 一天分钟数）
     * ⇒ ⇒ 这个「自洽」是【推断】，**没有硬件验证过**（见交付说明的「仍然未知」）。
     *
     * @property startEpochSeconds 本帧**首分钟**的 epoch 秒（⚠ **设备时钟**，官方 SDK 还要减设备时钟偏差）。
     * @property minuteValues 15 个逐分钟值（**0..255**；⚠ 每个值的**物理含义【未知】**）。
     */
    data class Sleep(
        val startEpochSeconds: Long,
        val minuteValues: List<Int>,
    ) : RingSleepFrame {

        /** 本帧覆盖的分钟数（= 15）。 */
        val minuteCount: Int get() = minuteValues.size

        /**
         * 帧内第 [index] 个分钟的时刻（epoch 秒）。
         *
         * ⚠ 官方 SDK 的算法就是 `ts += 60` 逐条推进（`BluetoothLeService.java:3694-3708`）
         * ⇒ ⇒ 这里与它**逐字一致**。
         */
        fun epochSecondsAt(index: Int): Long = startEpochSeconds + index * SECONDS_PER_MINUTE

        private companion object {
            /** 一分钟 = 60 秒。 */
            const val SECONDS_PER_MINUTE: Long = 60L
        }
    }

    /**
     * **布局未知的「按天取数」回包**（回包码 `0x16`）。
     *
     * ## ⚠⚠ 它**只是**「原样留字节」，**不含任何解析结论**
     *
     * - 【未知】`0x16` 回包的布局（官方 SDK 把它当心率明细 ⇒ 可能是心率帧）；
     * - ⇒ ⇒ 本类型**不产出分钟值**、**不产出时刻**、**不产出阶段**；
     * - ⇒ ⇒ 唯一用途：**将来有硬件时，把它打出来对照**（[rawHex] / [diagnostic]）。
     *
     * @property code 回包码（= `0x16`）。
     * @property raw **原始字节**（⚠ 拷贝一份 ⇒ 外部改不动）。
     */
    class UnknownDayData(
        val code: Int,
        raw: ByteArray,
    ) : RingSleepFrame {

        /** 原始字节（⚠ **只读副本**）。 */
        val raw: ByteArray = raw.copyOf()

        /** 原始字节的 hex（空格分隔大写；与 `RingBytes.toHexParts` 同款）。 */
        val rawHex: String
            get() = raw.joinToString(separator = " ") { byte ->
                String.format(Locale.ROOT, "%02X", byte.toInt() and 0xFF)
            }

        /** 一句可读的诊断串（自证日志用；⚠ **不含任何猜测**）。 */
        val diagnostic: String
            get() = "code=" + String.format(Locale.ROOT, "0x%02X", code) +
                " len=" + raw.size + " raw=" + rawHex +
                "（0x16 布局【未知】⇒ 原样留字节，不解析成分钟值）"

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is UnknownDayData) return false
            return code == other.code && raw.contentEquals(other.raw)
        }

        override fun hashCode(): Int = 31 * code + raw.contentHashCode()

        override fun toString(): String = "UnknownDayData(" + diagnostic + ")"
    }

    /**
     * **不是睡眠帧**（回包码既不是 `0x11` 也不是 `0x16`）。
     *
     * ⚠ **不抛异常、不猜** —— 私有协议无版本协商（固件升级可能改帧格式）
     * ⇒ ⇒ 未知码降级成「不是睡眠帧」⇒ ⇒ 驱动跳过即可，不崩。
     *
     * @property code 回包码。
     */
    data class NotSleep(val code: Int) : RingSleepFrame
}

/**
 * **JRing 睡眠回包解析器**（**纯 Kotlin、无 Android 依赖** ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠ 解析规则（逐条对应取证报告）
 *
 * | 回包码 | 处理 | 证据 |
 * |---|---|---|
 * | `0x11` | 按布局解成 [RingSleepFrame.Sleep]（20 字节；`[1..4]` epoch 秒 + `[5..19]` 15 个 u8） | 【实证】`BluetoothLeService.java:3694-3708` |
 * | `0x16` | **不解析** ⇒ 只留原始字节 ⇒ [RingSleepFrame.UnknownDayData] | 【未知】布局 |
 * | 其它 | [RingSleepFrame.NotSleep] | —— |
 *
 * ## ⚠ 边界（**异常数据一律不当数据**）
 *
 * - 帧太短（< 20 字节）⇒ **返回 null**（⚠ **不补、不猜**）；
 * - epoch 秒为 0 / 明显不合理 ⇒ **返回 null**（⚠ **不编**时间）。
 */
object RingSleepFrameParser {

    /** 回包码：**逐分钟睡眠流**（【实证】官方 SDK `BluetoothLeService.java:3694-3708`）。 */
    const val CODE_SLEEP_MINUTE_STREAM: Int = 0x11

    /**
     * 回包码：**按天取数**（`getDataByDay(type=2)` 实际发出的命令码就是它）。
     *
     * ⚠ 【未知】**回包**布局 —— 只原样留字节（见 [RingSleepFrame.UnknownDayData]）。
     */
    const val CODE_DAY_DATA: Int = 0x16

    /** 一帧的**字节数**（20）。 */
    const val FRAME_SIZE: Int = 20

    /** 一帧的**分钟数**（15）。 */
    const val MINUTES_PER_FRAME: Int = 15

    /** 时间戳字段的**起始偏移**（`[1..4]` = u32 LE epoch 秒）。 */
    const val TIMESTAMP_OFFSET: Int = 1

    /** 逐分钟值的**起始偏移**（`[5..19]` = 15 个 u8）。 */
    const val MINUTE_VALUES_OFFSET: Int = 5

    /**
     * epoch 秒的**合理下界**（2020-01-01T00:00:00Z）。
     *
     * ⚠ **为什么要有下界**：epoch = 0 / 明显偏小的值 = 设备没对上时钟 ⇒
     * ⚠ **拿它算归属日会算出 1970 年的夜** ⇒ ⇒ 当**异常数据**处理（返回 null，不编）。
     *
     * ⚠ 下界取得**很宽松** —— 案卷 `20261116-ring/EVIDENCE.md` CMD-001 实测**设备时钟可偏 16.8 天**
     * ⇒ ⇒ 不能卡得太紧（会把真实数据误杀）。
     */
    const val MIN_PLAUSIBLE_EPOCH_SECONDS: Long = 1_577_836_800L

    /** epoch 秒的**合理上界**（2100-01-01T00:00:00Z）。 */
    const val MAX_PLAUSIBLE_EPOCH_SECONDS: Long = 4_102_444_800L

    /**
     * 解析一帧回包。
     *
     * @param frame 原始回包字节（`byte[0]` = 回包码）。
     * @return 解析结果；**空帧 / `0x11` 帧太短 / `0x11` 的 epoch 不合理** ⇒ `null`（⚠ **不抛异常**）。
     */
    fun parse(frame: ByteArray): RingSleepFrame? {
        if (frame.isEmpty()) {
            Timber.w("wearable.jring.sleep frame 空帧 ⇒ 忽略")
            return null
        }
        val code = frame[0].toInt() and 0xFF
        return when (code) {
            CODE_SLEEP_MINUTE_STREAM -> parseSleepMinuteStream(frame)
            CODE_DAY_DATA -> {
                val unknown = RingSleepFrame.UnknownDayData(code = code, raw = frame)
                // ⚠ **debug 级**：真机上 `0x16` 可能连续推很多帧（心率明细）⇒ 别刷屏
                Timber.d("wearable.jring.sleep frame %s", unknown.diagnostic)
                unknown
            }
            // ⚠ **不打日志**（每个非睡眠回包都走这里 ⇒ 逐帧打 = 刷屏）
            else -> RingSleepFrame.NotSleep(code)
        }
    }

    /**
     * 解析 `0x11` 逐分钟睡眠帧（**内部**）。
     *
     * @return 解析结果；帧太短 / epoch 不合理 ⇒ `null`（⚠ **异常数据不当数据**）。
     */
    private fun parseSleepMinuteStream(frame: ByteArray): RingSleepFrame.Sleep? {
        if (frame.size < FRAME_SIZE) {
            Timber.w(
                "wearable.jring.sleep frame code=%s len=%d < %d ⇒ 帧太短，丢弃（不补、不猜）",
                hexCode(CODE_SLEEP_MINUTE_STREAM),
                frame.size,
                FRAME_SIZE,
            )
            return null
        }
        val epochSeconds = RingBytes.readLe32(frame, TIMESTAMP_OFFSET)
        if (epochSeconds < MIN_PLAUSIBLE_EPOCH_SECONDS || epochSeconds > MAX_PLAUSIBLE_EPOCH_SECONDS) {
            Timber.w(
                "wearable.jring.sleep frame code=%s start=%d 不在合理区间 [%d, %d] ⇒ 当异常数据丢弃",
                hexCode(CODE_SLEEP_MINUTE_STREAM),
                epochSeconds,
                MIN_PLAUSIBLE_EPOCH_SECONDS,
                MAX_PLAUSIBLE_EPOCH_SECONDS,
            )
            return null
        }
        val values = (MINUTE_VALUES_OFFSET until FRAME_SIZE).map { offset -> RingBytes.u8(frame, offset) }
        // ⚠ **只打摘要，不打每分钟值**（一天 96 帧 ⇒ 逐值打 = 刷屏）
        Timber.i(
            "wearable.jring.sleep frame code=%s start=%d minutes=%d min=%d max=%d",
            hexCode(CODE_SLEEP_MINUTE_STREAM),
            epochSeconds,
            values.size,
            values.minOrNull() ?: 0,
            values.maxOrNull() ?: 0,
        )
        return RingSleepFrame.Sleep(startEpochSeconds = epochSeconds, minuteValues = values)
    }

    /** 回包码 → `0x11` 这样的 hex（⚠ 用 [Locale.ROOT] ⇒ 不受系统 locale 影响）。 */
    private fun hexCode(code: Int): String = String.format(Locale.ROOT, "0x%02X", code)
}
