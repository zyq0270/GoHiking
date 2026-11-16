package com.gohiking.core.wearable.driver.jring

import com.gohiking.core.wearable.domain.HealthCapability

/**
 * JRing 功能位（`0x20` 回包的 96 位位图）。
 *
 * 位号 → 功能名的对照表来自官方 App `DupMainActivity$43.smali:363-2020`（静态证据）。
 * ⚠ **只有列在表里的位号有名字**；未列出的位号是未知功能（不猜、不映射）。
 */
enum class RingBandFunction(val index: Int) {
    /** 微信。 */
    WECHAT(0),

    /** 天气。 */
    WEATHER(2),

    /** 时间。 */
    TIME(3),

    /** 防丢。 */
    LOST(4),

    /** 血压 / 血氧测量（复合测量）。 */
    BLOOD(5),

    /** 心率测量。 */
    HEART(6),

    /** 在线心电（⚠ 这枚实测机型为 0 = 不支持）。 */
    ECG(9),

    /** 体温。 */
    TEMPERATURE(10),

    /** 心率自动间隔。 */
    HEART_AUTO_INTERVAL(18),

    /** 消息通知。 */
    NOTIFY(19),

    /** 提醒。 */
    REMINDER(20),

    /** 心电（另一套）。 */
    ECG_XT(21),

    /** 血压校准。 */
    BLOOD_ADJUST(22),

    /** 运动。 */
    SPORT(24),

    /** 表盘。 */
    DIAL(25),

    /** 壁纸。 */
    WALLPAPER(26),

    /** 仅血氧。 */
    BLOOD_ONLY(28),

    /** 血压 + 血氧。 */
    BLOOD_BOTH(30),

    /** 自定义表盘。 */
    DIAL_CUSTOM(31),

    /** 经期提醒。 */
    FEMALE_REMINDER(32),

    /** 经典蓝牙透传。 */
    CLASSIC_BT(34),

    /** 振动。 */
    VIBRATE(35),

    /** 新版距离。 */
    NEW_DISTANCE(41),

    /** 自定义通知。 */
    CUSTOM_NOTIFY(42),

    /** 新版距离（另一套）。 */
    NEW_DISTANCE3(43),

    /** 短信自动回复。 */
    SMS_AUTO_RSP(44),

    /** 公交卡 / 门禁卡。 */
    ECARD(45),

    /** 新版通知。 */
    NEW_NOTIFY(47),

    /** 显示 ChatGPT 入口。 */
    SHOW_CHATGPT(48),

    /** 隐藏来电。 */
    HIDE_CALL(49),

    /** 隐藏短信。 */
    HIDE_SMS(50),

    /** 隐藏通知。 */
    HIDE_NOTIFICATION(51),

    /** 隐藏闹钟。 */
    HIDE_ALARM(52),

    /** 隐藏久坐提醒。 */
    HIDE_SEDENTARY(53),

    /** 隐藏查找设备。 */
    HIDE_FINDDEVICE(54),

    /** 隐藏静音模式。 */
    HIDE_QUIETMODE(55),

    /** 运动数据来自 App。 */
    SPORT_FROM_APP(56),

    /** 隐藏「更多设置」。 */
    HIDE_SETTINGMORE(57),

    /** 显示低电量。 */
    SHOW_BATTERY_LOW_FULL(59),

    /** 显示电量数据。 */
    SHOW_BATTERY_DATA(60),

    /** 显示运动步数。 */
    SHOW_SPORT_STEP(61),

    /** 显示测量入口。 */
    SHOW_MEASUREMENT(62),

    /** 显示短视频。 */
    SHOW_SHORTVIDEO(63),

    /** 显示 WiFi。 */
    SHOW_WIFI(68),

    /** 显示佩戴模式。 */
    SHOW_WEARMODE(69),

    /** 显示亮度调节。 */
    SHOW_LIGHTDEGREE(70),

    /** 连接手表。 */
    CONNECT_WATCH(78),

    /** 连接手环。 */
    CONNECT_BRACELET(79),

    /** 自动亮屏。 */
    SHOW_AUTO_LIGHTSCREEN(80),

    /** 离线血氧数据（⚠ 这枚实测机型为 0 = 不支持）。 */
    HAS_OXYGEN_OFFLINE(81),
    ;

    companion object {
        private val BY_INDEX: Map<Int, RingBandFunction> = entries.associateBy { it.index }

        /** 位号 → 功能；未知位号返回 null（不猜）。 */
        fun fromIndex(index: Int): RingBandFunction? = BY_INDEX[index]
    }
}

/**
 * `0x20` 功能位图（96 位，**bit0 在前**：位号 = 字节序号 × 8 + 字节内位序号）。
 *
 * 展开规则来自 SDK `utils/m.smali:55-65`（掩码 `{1,2,4,8,16,32,64,128}`，字节内 LSB 在前）。
 *
 * ⚠ 纯 Kotlin、无 Android 依赖 ⇒ 可 JVM 单测。
 */
class BandFunctionFlags private constructor(private val bytes: List<Byte>) {

    /** 位总数（字节数 × 8）。 */
    val bitCount: Int get() = bytes.size * BYTE_BITS

    /** 原始字节（只读拷贝）。 */
    fun toByteArray(): ByteArray = bytes.toByteArray()

    /** 某位号是否置 1（位号越界返回 false）。 */
    fun isEnabled(index: Int): Boolean {
        if (index < 0 || index >= bitCount) return false
        val byte = bytes[index / BYTE_BITS].toInt() and 0xFF
        val bit = index % BYTE_BITS
        return (byte and (1 shl bit)) != 0
    }

    /** 某功能是否置位。 */
    fun isEnabled(function: RingBandFunction): Boolean = isEnabled(function.index)

    /** 所有置位的位号（升序）。 */
    fun enabledIndices(): List<Int> = (0 until bitCount).filter { isEnabled(it) }

    /** 所有置位的已知功能（位号没有名字的忽略）。 */
    fun enabledFunctions(): List<RingBandFunction> =
        enabledIndices().mapNotNull { RingBandFunction.fromIndex(it) }

    override fun toString(): String =
        "BandFunctionFlags(bits=%d, enabled=%s)".format(
            java.util.Locale.ROOT,
            bitCount,
            enabledIndices(),
        )

    companion object {
        /** 每个字节的位数。 */
        const val BYTE_BITS: Int = 8

        /** 功能位字节数（`0x20` 回包 b1..b12，共 96 位）。 */
        const val FLAG_BYTE_COUNT: Int = 12

        /** 功能位总数。 */
        const val BIT_COUNT: Int = FLAG_BYTE_COUNT * BYTE_BITS

        /**
         * 从回包参数解析位图。
         *
         * ⚠ **位图字节是「命令码之后的 12 字节」**（帧的 byte[1..12]）——
         * SDK 分发器把响应的第 1..12 个 hex 段各展开成 8 个布尔位（`BluetoothLeService.smali:17342-17600`），
         * 与「b1 = result、b2..b13 = 位图」的说法**差一个字节**；实机机型画像
         * （心率/血氧/心率自动间隔/经期/振动/新版距离 = 1，ECG/离线血氧 = 0）与本口径逐位吻合。
         *
         * @param payload 回包参数（帧的 byte[1..]）；不足 12 字节时按实际长度解析。
         */
        fun parse(payload: ByteArray): BandFunctionFlags {
            val taken = payload.take(FLAG_BYTE_COUNT)
            return BandFunctionFlags(taken)
        }
    }
}

/**
 * JRing 功能位 → 领域能力的映射（§10 J4）。
 *
 * ⚠ **只映射健康能力**：心率 / 血氧来自位图；电量 / 设备信息来自「命令能回包」；
 * 表盘 / 通知 / 门禁卡 / 隐藏开关 / 体温 / 心电 等**一律不映射**
 * （§3.1、§9.4：能力明细只列已映射的健康能力）。
 */
object RingCapabilityMapper {

    /** 协议级健康能力：对应命令能回包即支持（`0x0B` / `0x0C`）。 */
    val PROTOCOL_CAPABILITIES: Set<HealthCapability> = setOf(
        HealthCapability.BATTERY,
        HealthCapability.DEVICE_INFO,
    )

    /**
     * 从功能位图映射健康能力。
     *
     * - [RingBandFunction.HEART] ⇒ [HealthCapability.HEART_RATE]
     * - [RingBandFunction.BLOOD] / [RingBandFunction.BLOOD_ONLY] / [RingBandFunction.BLOOD_BOTH]
     *   ⇒ [HealthCapability.SPO2]
     *
     * 体温 / 心电虽是生理数据，但 v1 枚举里没有对应能力（§3.1 候选扩展）⇒ **不映射**。
     */
    fun fromBandFunctions(flags: BandFunctionFlags): Set<HealthCapability> {
        val capabilities = mutableSetOf<HealthCapability>()
        if (flags.isEnabled(RingBandFunction.HEART)) {
            capabilities += HealthCapability.HEART_RATE
        }
        val hasBloodOxygen = flags.isEnabled(RingBandFunction.BLOOD) ||
            flags.isEnabled(RingBandFunction.BLOOD_ONLY) ||
            flags.isEnabled(RingBandFunction.BLOOD_BOTH)
        if (hasBloodOxygen) {
            capabilities += HealthCapability.SPO2
        }
        return capabilities
    }
}
