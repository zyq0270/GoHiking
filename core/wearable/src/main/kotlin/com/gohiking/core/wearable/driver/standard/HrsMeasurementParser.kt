package com.gohiking.core.wearable.driver.standard

/**
 * 一次 **HRS 心率测量**（标准 BLE 心率服务 `0x180D` / 心率测量特征值 `0x2A37`）。
 *
 * @property heartRateBpm 心率（bpm）。⚠ **0 bpm 也是合法数据** —— 与「帧里没有心率字段」
 *   是**两回事**（后者由 [HrsMeasurementParser.parse] 返回 null 表示）。
 * @property contactDetected 接触检测结果；**null = 设备不支持接触检测**（flags bit2 = 0）。
 *   ⚠ bit2 = 0 时 bit1 必须**忽略**（不少设备会乱置位 bit1，当成真会输出假的心率）。
 * @property energyExpendedKj 能量消耗（**kJ**，Bluetooth Core Spec 的标称单位）；
 *   null = 帧里没有该字段。
 * @property rrIntervalsSeconds RR 间隔（秒）；空列表 = 帧里没有该字段。
 */
data class HrsMeasurement(
    val heartRateBpm: Int,
    val contactDetected: Boolean?,
    val energyExpendedKj: Int?,
    val rrIntervalsSeconds: List<Double>,
)

/**
 * **HRS 心率测量帧解析**（纯 Kotlin ⇒ 可 JVM 单测）。
 *
 * ## 帧格式（Bluetooth Core Specification · Heart Rate Measurement `0x2A37`）
 *
 * ```
 * byte 0   flags
 *   bit0   心率格式：0 = uint8，1 = uint16
 *   bit1   接触检测到（**仅当 bit2 = 1 时有意义**）
 *   bit2   支持接触检测
 *   bit3   含能量消耗字段
 *   bit4   含 RR 间隔字段
 * 后续      [uint16 心率（bit0 = 1 时）]
 *           [uint16 能量消耗（bit3 = 1）]
 *           [uint16 RR 间隔 ×N（bit4 = 1，N = 剩余字节 / 2）]
 * ```
 *
 * ## ⚠ 字节序：**HRS 的所有多字节字段一律小端**（Bluetooth Core Specification）
 *
 * 心率（uint16）、能量消耗（uint16）、RR 间隔（uint16）**全部小端**。
 * Spec 自己的示例帧里 `04 00` 就是 **4**（1/1024 秒单位 ⇒ 3.9 ms），**不是 1024**。
 * ⇒ 因此「1.0 秒的 RR」在帧里编码为 `00 04`。
 *
 * ## ⚠ 多个 RR 值是**正常情况**
 *
 * 「能量消耗 + RR 同时置位」时 RR 列表长度 ≥ 2 **不是解析错误**（RR 个数 = 剩余字节 / 2）。
 */
object HrsMeasurementParser {

    /**
     * 解析一帧心率测量。
     *
     * @return 解析结果；**帧非法时返回 null**（空帧 / 只有 flags 没有心率字段 /
     *   字段被截断）—— **非法帧直接丢弃，不产出样本**（不用 null 值样本占位）。
     */
    fun parse(bytes: ByteArray): HrsMeasurement? {
        if (bytes.isEmpty()) return null
        val flags = bytes[0].toInt() and 0xFF

        val heartRateIsUint16 = flags and FLAG_HEART_RATE_FORMAT_UINT16 != 0
        val contactSupported = flags and FLAG_CONTACT_SUPPORTED != 0
        // ⚠ bit2 = 0 ⇒ bit1 无意义 ⇒ 必须忽略（null = 设备不支持接触检测）
        val contactDetected = if (contactSupported) {
            flags and FLAG_CONTACT_DETECTED != 0
        } else {
            null
        }
        val hasEnergy = flags and FLAG_ENERGY_EXPENDED != 0
        val hasRr = flags and FLAG_RR_INTERVAL != 0

        var offset = 1
        val heartRate = if (heartRateIsUint16) {
            if (bytes.size < offset + 2) return null
            val value = readUint16Le(bytes, offset)
            offset += 2
            value
        } else {
            if (bytes.size < offset + 1) return null
            val value = bytes[offset].toInt() and 0xFF
            offset += 1
            value
        }

        val energy = if (hasEnergy) {
            if (bytes.size < offset + 2) return null
            val value = readUint16Le(bytes, offset)
            offset += 2
            value
        } else {
            null
        }

        val rrIntervals = if (hasRr) {
            val remaining = bytes.size - offset
            // ⚠ 置位了却没有 RR 字段 / 长度是奇数（截断）⇒ 非法帧
            if (remaining <= 0 || remaining % 2 != 0) return null
            (offset until bytes.size step 2).map { index ->
                readUint16Le(bytes, index) / RR_UNIT_DIVISOR
            }
        } else {
            emptyList()
        }

        return HrsMeasurement(
            heartRateBpm = heartRate,
            contactDetected = contactDetected,
            energyExpendedKj = energy,
            rrIntervalsSeconds = rrIntervals,
        )
    }

    /** 读小端 uint16。 */
    private fun readUint16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    /** flags bit0：心率值是 uint16（1）还是 uint8（0）。 */
    private const val FLAG_HEART_RATE_FORMAT_UINT16: Int = 0x01

    /** flags bit1：接触检测到。 */
    private const val FLAG_CONTACT_DETECTED: Int = 0x02

    /** flags bit2：支持接触检测。 */
    private const val FLAG_CONTACT_SUPPORTED: Int = 0x04

    /** flags bit3：含能量消耗字段。 */
    private const val FLAG_ENERGY_EXPENDED: Int = 0x08

    /** flags bit4：含 RR 间隔字段。 */
    private const val FLAG_RR_INTERVAL: Int = 0x10

    /** RR 间隔的单位：1/1024 秒（Bluetooth Core Spec）。 */
    private const val RR_UNIT_DIVISOR: Double = 1024.0
}
