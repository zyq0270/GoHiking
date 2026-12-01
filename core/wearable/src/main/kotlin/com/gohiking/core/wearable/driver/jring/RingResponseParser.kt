package com.gohiking.core.wearable.driver.jring

import timber.log.Timber

/**
 * 一条 JRing 回包的结构化结果（按回包码分发；SDK 分发器 `BluetoothLeService.smali`）。
 *
 * ⚠ **私有协议的字节布局不进通用层**（§5）：这些类型只在 `driver/jring` 内使用。
 */
sealed interface RingResponse {

    /**
     * `0x0C` 设备信息。
     *
     * @property version 固件版本（LE16；实测 0x0094 = 148）。
     * @property mac 设备自述 MAC（大写 hex，冒号分隔）。
     * @property vendorCode 厂商码（LE16）。
     * @property productCode 产品码（LE16）。
     * @property crcOk 厂商 CRC 自校验是否通过（CRC32(b1..b15) == LE32(b16..b19)）。
     *
     * ⚠ **实测该校验在真机上恒为 false**：案卷 `cases/20261116-ring/03-traffic` 里 59 个真实
     * `0x0C` 回包**没有一个**能通过该校验（穷举所有子区间与多种 CRC 变体也不匹配）
     * ⇒ 设备尾部那 4 字节**不是**这个 CRC（很可能是 nonce）。
     * 本字段只作诊断记录，**不得**拿它当准入条件（否则会把全部设备信息丢掉）。
     */
    data class DeviceInfo(
        val version: Int,
        val mac: String,
        val vendorCode: Int,
        val productCode: Int,
        val crcOk: Boolean,
    ) : RingResponse

    /**
     * `0x0B` 电量。
     *
     * @property percent 设备上报的电量百分比。
     * @property status 状态位。
     *   ⚠ **该固件恒为 1，不可作为「充电中」的事实**（厂商缺陷，官方 App 因此永远显示「充电中」）
     *   ⇒ 驱动**不**把它映射成任何能力（§10 J8）。
     */
    data class Battery(
        val percent: Int,
        val status: Int,
    ) : RingResponse

    /**
     * `0x03` 实时运动数据。
     *
     * ⚠ 步数 / 距离 / 卡路里**不映射成健康能力**（§11：已有权威来源，避免第二个口径）。
     */
    data class SportData(
        val timestampSeconds: Long,
        val steps: Long,
        val distance: Long,
        val calories: Long,
        val currentSleepSeconds: Long,
    ) : RingResponse

    /**
     * `0x14` 心率帧。
     *
     * @property timestampSeconds 设备时间（epoch 秒）。
     * @property bpm 心率；0 = 设备未上报（≠ 真实值是 0）。
     * @property sleepStatus 睡眠状态。
     */
    data class HeartRate(
        val timestampSeconds: Long,
        val bpm: Int,
        val sleepStatus: Int,
    ) : RingResponse

    /**
     * `0x24` 复合测量回包（`0x23` 开启测量后推送）。
     *
     * @property heartRate 心率。
     * @property systolic 收缩压。
     * @property diastolic 舒张压。
     * @property spo2 血氧。
     * @property fatigue 疲劳度。
     */
    data class CompositeMeasurement(
        val heartRate: Int,
        val systolic: Int,
        val diastolic: Int,
        val spo2: Int,
        val fatigue: Int,
    ) : RingResponse

    /** `0x3F` 实时血氧。 */
    data class BloodOxygen(val spo2: Int) : RingResponse

    /**
     * `0x2B` 在线心电帧。
     *
     * ⚠ v1 领域枚举里**没有**心电能力（§3.1 候选扩展）⇒ 解析出来但不映射成样本。
     */
    data class Ecg(
        val state: Int,
        val samples: List<Int>,
    ) : RingResponse

    /** `0x20` 功能位图。 */
    data class BandFunctions(val flags: BandFunctionFlags) : RingResponse

    /**
     * `0x40` 离线血氧（一天 15 个点，每个间隔 60 s；结束帧的时间戳 = 起始 + 840 s）。
     */
    data class OxygenOffline(
        val timestampSeconds: Long,
        val values: List<Int>,
    ) : RingResponse

    /**
     * 未知回包码。
     *
     * 私有协议**无版本协商**，固件升级可能改帧格式（§13 陷阱 11）⇒ 未知码降级为 UNKNOWN，不崩。
     */
    data class Unknown(val code: Int) : RingResponse
}

/**
 * JRing 回包解析器（§10 J3）：把 20 字节回包解析成结构化数据。
 *
 * ⚠ 纯 Kotlin、无 Android 依赖 ⇒ 可 JVM 单测（对着实机抓包向量断言）。
 */
object RingResponseParser {

    /** 回包码：实时运动数据。 */
    const val CODE_SPORT_DATA: Int = 0x03

    /** 回包码：电量。 */
    const val CODE_BATTERY: Int = 0x0B

    /** 回包码：设备信息。 */
    const val CODE_DEVICE_INFO: Int = 0x0C

    /** 回包码：心率帧（与「开心率」命令同码 ⇒ ACK 回显要靠整帧比对区分）。 */
    const val CODE_HEART_RATE: Int = 0x14

    /** 回包码：功能位图。 */
    const val CODE_BAND_FUNCTION: Int = 0x20

    /** 回包码：复合测量（心率 + 血压 + 血氧 + 疲劳度）。 */
    const val CODE_COMPOSITE_MEASUREMENT: Int = 0x24

    /** 回包码：在线心电。 */
    const val CODE_ECG: Int = 0x2B

    /** 回包码：实时血氧。 */
    const val CODE_BLOOD_OXYGEN: Int = 0x3F

    /** 回包码：离线血氧。 */
    const val CODE_OXYGEN_OFFLINE: Int = 0x40

    /**
     * 解析一帧回包。
     *
     * @param frame 20 字节回包（`byte[0]` = 回包码）。
     * @return 结构化结果；帧为空或过短 ⇒ null。
     */
    fun parse(frame: ByteArray): RingResponse? {
        // 审阅修复：第三轮 N-WEAR-01 —— 畸形短帧统一拦截：一条坏 BLE 通知不应炸掉整条样本流。
        // 正常帧恒为 20 字节（RingFrameCodec.FRAME_LENGTH）；各分支按固定偏移直读，短帧会 AIOOBE。
        if (frame.size < RingFrameCodec.FRAME_LENGTH) {
            Timber.w("JRing 回包过短，已丢弃：size=%d（期望 %d）", frame.size, RingFrameCodec.FRAME_LENGTH)
            return null
        }
        return when (val code = frame[0].toInt() and 0xFF) {
            CODE_SPORT_DATA -> parseSportData(frame)
            CODE_BATTERY -> parseBattery(frame)
            CODE_DEVICE_INFO -> parseDeviceInfo(frame)
            CODE_HEART_RATE -> parseHeartRate(frame)
            CODE_BAND_FUNCTION -> parseBandFunctions(frame)
            CODE_COMPOSITE_MEASUREMENT -> parseCompositeMeasurement(frame)
            CODE_ECG -> parseEcg(frame)
            CODE_BLOOD_OXYGEN -> parseBloodOxygen(frame)
            CODE_OXYGEN_OFFLINE -> parseOxygenOffline(frame)
            else -> RingResponse.Unknown(code)
        }
    }

    private fun parseDeviceInfo(frame: ByteArray): RingResponse.DeviceInfo = RingResponse.DeviceInfo(
        version = RingBytes.readLe16(frame, 1),
        mac = formatMac(frame, 3),
        vendorCode = RingBytes.readLe16(frame, 9),
        productCode = RingBytes.readLe16(frame, 11),
        crcOk = RingCrc32.verifyDeviceInfo(frame),
    )

    private fun parseBattery(frame: ByteArray): RingResponse.Battery = RingResponse.Battery(
        percent = RingBytes.u8(frame, 1),
        status = RingBytes.u8(frame, 2),
    )

    private fun parseSportData(frame: ByteArray): RingResponse.SportData = RingResponse.SportData(
        timestampSeconds = RingBytes.readLe32(frame, 1),
        steps = RingBytes.readLe32(frame, 5),
        distance = RingBytes.readLe32(frame, 9),
        calories = RingBytes.readLe32(frame, 13),
        currentSleepSeconds = RingBytes.readLe24(frame, 17).toLong(),
    )

    private fun parseHeartRate(frame: ByteArray): RingResponse.HeartRate = RingResponse.HeartRate(
        timestampSeconds = RingBytes.readLe32(frame, 1),
        bpm = RingBytes.u8(frame, 5),
        sleepStatus = RingBytes.u8(frame, 6),
    )

    private fun parseCompositeMeasurement(frame: ByteArray): RingResponse.CompositeMeasurement =
        RingResponse.CompositeMeasurement(
            heartRate = RingBytes.u8(frame, 1),
            systolic = RingBytes.u8(frame, 2),
            diastolic = RingBytes.u8(frame, 3),
            spo2 = RingBytes.u8(frame, 4),
            fatigue = RingBytes.u8(frame, 5),
        )

    private fun parseBloodOxygen(frame: ByteArray): RingResponse.BloodOxygen =
        RingResponse.BloodOxygen(spo2 = RingBytes.u8(frame, 1))

    private fun parseEcg(frame: ByteArray): RingResponse.Ecg = RingResponse.Ecg(
        state = RingBytes.u8(frame, 1),
        samples = RingEcg12Bit.decode(frame),
    )

    private fun parseBandFunctions(frame: ByteArray): RingResponse.BandFunctions =
        RingResponse.BandFunctions(
            flags = BandFunctionFlags.parse(frame.copyOfRange(1, frame.size)),
        )

    private fun parseOxygenOffline(frame: ByteArray): RingResponse.OxygenOffline =
        RingResponse.OxygenOffline(
            timestampSeconds = RingBytes.readLe32(frame, 1),
            values = (5 until minOf(frame.size, 20)).map { RingBytes.u8(frame, it) },
        )

    /** MAC 字节 → 「02:0B:6A:C9:72:74」形式（大写 hex，冒号分隔）。 */
    private fun formatMac(frame: ByteArray, offset: Int): String =
        (0 until MAC_LENGTH).joinToString(separator = ":") { index ->
            "%02X".format(java.util.Locale.ROOT, RingBytes.u8(frame, offset + index))
        }

    private const val MAC_LENGTH: Int = 6
}
