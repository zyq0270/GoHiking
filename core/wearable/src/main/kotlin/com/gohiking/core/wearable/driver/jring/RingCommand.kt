package com.gohiking.core.wearable.driver.jring

/**
 * JRing 命令码（实机抓包 + SDK 静态分析；docs/BLE-RING-INTEGRATION.md §1.1 / §10 J2）。
 *
 * 私有协议**无版本协商**（§13 陷阱 11）⇒ 未知命令码降级为 null（驱动跳过，不崩）。
 */
enum class RingCommandCode(val code: Int) {
    /** 时间同步：b1..b4 = epoch 秒（小端），b5 = 时区偏移小时。 */
    SET_DEVICE_TIME(0x01),

    /** 实时运动数据查询（步数 / 距离 / 卡路里 —— v1 **不映射**成健康能力）。 */
    GET_CUR_SPORT_DATA(0x03),

    /** 振动（找戒指）。 */
    SEND_VIBRATION_SIGNAL(0x04),

    /** 电量查询：回包 b1 = 电量%，b2 = 状态。 */
    GET_DEVICE_BATTERY(0x0B),

    /** 设备信息查询：回包含固件版本 / MAC / 厂商码 / 产品码 / CRC32。 */
    GET_DEVICE_INFO(0x0C),

    /** 开心率测量：b1..b4 = 测量窗口秒（小端），b5 = 模式。 */
    SET_HEART_RATE_ON(0x14),

    /** 关心率测量。 */
    SET_HEART_RATE_OFF(0x15),

    /** 心率自动间隔开关：b1..b4 = 起止时刻，b5 = 开关。 */
    SET_AUTO_HEART_MODE(0x19),

    /** 功能位图查询：回包 12 字节 = 96 个功能位。 */
    GET_BAND_FUNCTION(0x20),

    /** 血压 + 血氧 + 疲劳度测量开关：b1 = 开关。 */
    SET_BLOOD_PRESSURE_MODE(0x23),

    /** 在线心电开关：b1 = 开关，b2 = 模式。 */
    SET_ECG_MODE(0x2A),

    /** 实时血氧开关：b1 = 开关。 */
    SET_BLOOD_OXYGEN_MODE(0x3E),

    /** 离线血氧查询：b1 = day。 */
    GET_OXYGEN_OFFLINE_DATA(0x40),
    ;

    /** wire 值（协议字节）。 */
    fun wire(): Int = code

    companion object {
        /** 未知命令码 → null（私有协议无版本协商 ⇒ 不崩，跳过即可）。 */
        fun fromWire(raw: Int?): RingCommandCode? = entries.firstOrNull { it.code == raw }
    }
}

/**
 * 一条 JRing 命令（命令码 + 参数载荷）。
 *
 * 参数布局来自 SDK 静态分析（`BluetoothLeService.smali`），**每条命令的参数都写在这里**，
 * 协议细节不外泄（§5：协议字节布局是驱动私有类）。
 */
sealed interface RingCommand {

    /** 命令码。 */
    val code: RingCommandCode

    /** 参数载荷（写进帧的 b1..b19；空 = 无参数）。 */
    fun payload(): ByteArray

    /**
     * `0x01` 时间同步：b1..b4 = epoch 秒（小端），b5 = 时区偏移小时。
     *
     * ⚠ 写入 ≠ 生效 ⇒ 驱动必须**复读确认**（§6.1）。
     */
    data class SetDeviceTime(
        val epochSeconds: Long,
        val timezoneOffsetHours: Int,
    ) : RingCommand {
        override val code: RingCommandCode = RingCommandCode.SET_DEVICE_TIME

        override fun payload(): ByteArray = ByteArray(5).also { out ->
            RingBytes.writeLe32(out, 0, epochSeconds)
            out[4] = timezoneOffsetHours.toByte()
        }
    }

    /** `0x0C` 设备信息查询（无参数）。 */
    data object GetDeviceInfo : RingCommand {
        override val code: RingCommandCode = RingCommandCode.GET_DEVICE_INFO
        override fun payload(): ByteArray = ByteArray(0)
    }

    /** `0x0B` 电量查询（无参数）。 */
    data object GetDeviceBattery : RingCommand {
        override val code: RingCommandCode = RingCommandCode.GET_DEVICE_BATTERY
        override fun payload(): ByteArray = ByteArray(0)
    }

    /** `0x03` 实时运动数据查询（无参数；v1 不映射成健康能力）。 */
    data object GetCurSportData : RingCommand {
        override val code: RingCommandCode = RingCommandCode.GET_CUR_SPORT_DATA
        override fun payload(): ByteArray = ByteArray(0)
    }

    /** `0x20` 功能位图查询（无参数）。 */
    data object GetBandFunction : RingCommand {
        override val code: RingCommandCode = RingCommandCode.GET_BAND_FUNCTION
        override fun payload(): ByteArray = ByteArray(0)
    }

    /** `0x40` 离线血氧查询：b1 = day。 */
    data class GetOxygenOfflineData(val day: Int) : RingCommand {
        override val code: RingCommandCode = RingCommandCode.GET_OXYGEN_OFFLINE_DATA
        override fun payload(): ByteArray = byteArrayOf(day.toByte())
    }

    /**
     * `0x14`（开）/ `0x15`（关）心率测量。
     *
     * @param windowSeconds 测量窗口秒数（官方 App 用 180）；关闭时置 0。
     * @param mode 采集模式（官方 App 恒传 0）。
     */
    data class SetHeartRate(
        val enabled: Boolean,
        val windowSeconds: Int = HEART_RATE_WINDOW_SECONDS,
        val mode: Int = 0,
    ) : RingCommand {
        override val code: RingCommandCode =
            if (enabled) RingCommandCode.SET_HEART_RATE_ON else RingCommandCode.SET_HEART_RATE_OFF

        override fun payload(): ByteArray = ByteArray(5).also { out ->
            RingBytes.writeLe32(out, 0, if (enabled) windowSeconds.toLong() else 0L)
            out[4] = mode.toByte()
        }
    }

    /** `0x23` 血压 + 血氧 + 疲劳度测量开关：b1 = 开关。 */
    data class SetBloodPressureMode(val enabled: Boolean) : RingCommand {
        override val code: RingCommandCode = RingCommandCode.SET_BLOOD_PRESSURE_MODE
        override fun payload(): ByteArray = byteArrayOf(if (enabled) 1 else 0)
    }

    /** `0x3E` 实时血氧开关：b1 = 开关。 */
    data class SetBloodOxygenMode(val enabled: Boolean) : RingCommand {
        override val code: RingCommandCode = RingCommandCode.SET_BLOOD_OXYGEN_MODE
        override fun payload(): ByteArray = byteArrayOf(if (enabled) 1 else 0)
    }

    /** `0x2A` 在线心电开关：b1 = 开关，b2 = 模式。 */
    data class SetEcgMode(val enabled: Boolean, val mode: Int = 0) : RingCommand {
        override val code: RingCommandCode = RingCommandCode.SET_ECG_MODE
        override fun payload(): ByteArray = byteArrayOf(if (enabled) 1 else 0, mode.toByte())
    }

    /** `0x04` 振动：b1 = 次数（SDK 侧 clamp 到 0..10）。 */
    data class SendVibrationSignal(val times: Int) : RingCommand {
        override val code: RingCommandCode = RingCommandCode.SEND_VIBRATION_SIGNAL
        override fun payload(): ByteArray = byteArrayOf(times.coerceIn(0, 10).toByte())
    }

    companion object {
        /** 官方 App 使用的心率测量窗口（秒）。 */
        const val HEART_RATE_WINDOW_SECONDS: Int = 180
    }
}
