package com.gohiking.core.wearable.driver.luckring

/**
 * **`dt=25` 回包载荷的解析结果**（EDR / 音频蓝牙 MAC + 固件自报的 BLE 名）。
 *
 * ## ⭐ 为什么**两个字节序都给**（真机核对的唯一依据）
 *
 * - [macDisplay] = **常规顺序**（`XX:XX:XX:XX:XX:XX`，**大写**）—— 与官方 App 显示的完全同款
 *   （原厂 `CEBlueSharedPreference.setA2dpMac(belMac.toUpperCase())`）；
 * - [macFirmwareOrder] = **固件字节序原样**（`b0 b1 b2 b3 b4 b5`，**小写**）。
 *
 * ⚠ 原厂把 MAC **按固件小端**存 ⇒ ⇒ **两者互为逆序** ⇒ ⇒ 真机上一眼就能判断哪个是对的。
 *
 * @property macDisplay 常规顺序的 EDR MAC；⚠ **载荷不足 6 字节 ⇒ `null`**（⚠ **不编数据**）。
 * @property macFirmwareOrder 固件字节序的 EDR MAC；⚠ **载荷不足 6 字节 ⇒ `null`**。
 * @property deviceName 固件自报的 BLE 名（⚠ **非可打印字符用 `?` 占位**）；⚠ **载荷里没有名字 ⇒ `null`**。
 */
data class LuckRingEdrBlePayload(
    val macDisplay: String?,
    val macFirmwareOrder: String?,
    val deviceName: String?,
)

/** EDR / 音频蓝牙 MAC 的**字节数**（经典蓝牙地址长度 = 6）。 */
const val LUCKRING_EDR_MAC_BYTE_COUNT: Int = 6

/**
 * **解析 `dt=25` 回包载荷**（**纯函数** ⇒ 可 JVM 单测 ⇒ 不碰 Android、不碰链路层）。
 *
 * 布局（依据原厂 `ProcessDATA_TYPE_BTEDR_ADDR.realProcess`；⚠ **待真机核对**）：
 *
 * ```
 * off 0..5 : 6 字节 EDR MAC（**固件小端** ⇒ 常规显示序 = 固件字节序的**逆序**）
 * off 6..  : 固件自报的 BLE 名（ASCII）
 * ```
 *
 * ⚠ **载荷不足 6 字节 ⇒ 三项一律 `null`**（⚠ **不编数据**；原厂此时会数组越界）。
 * ⚠ **名字里的非可打印字符一律用 `?` 占位**（⚠ 不把乱码打进日志）。
 *
 * @param payload 回包**载荷**（⚠ 不是整帧）。
 * @return 解析结果（⚠ **不抛异常**）。
 */
fun parseEdrBlePayload(payload: ByteArray): LuckRingEdrBlePayload {
    if (payload.size < LUCKRING_EDR_MAC_BYTE_COUNT) {
        return LuckRingEdrBlePayload(macDisplay = null, macFirmwareOrder = null, deviceName = null)
    }
    val macBytes = payload.copyOfRange(0, LUCKRING_EDR_MAC_BYTE_COUNT)
    return LuckRingEdrBlePayload(
        // ⚠ 常规显示序 = **固件字节序的逆序**（原厂 `formatBelMac` 就是这么重排的）
        macDisplay = macBytes.reversed().joinToString(":") { byte -> byte.toHexUpper() },
        // ⚠ 固件字节序**原样**（留一份 ⇒ 真机上一眼比对）
        macFirmwareOrder = macBytes.joinToString(" ") { byte -> byte.toHexLower() },
        deviceName = if (payload.size > LUCKRING_EDR_MAC_BYTE_COUNT) {
            payload.copyOfRange(LUCKRING_EDR_MAC_BYTE_COUNT, payload.size)
                .joinToString("") { byte -> byte.toPrintableChar() }
        } else {
            null
        },
    )
}

/** 一个字节 → 两位**大写** hex。 */
private fun Byte.toHexUpper(): String {
    val value = toInt() and 0xFF
    return "${HEX_UPPER[value shr 4]}${HEX_UPPER[value and 0x0F]}"
}

/** 一个字节 → 两位**小写** hex。 */
private fun Byte.toHexLower(): String {
    val value = toInt() and 0xFF
    return "${HEX_LOWER[value shr 4]}${HEX_LOWER[value and 0x0F]}"
}

/**
 * 一个字节 → **可打印字符**（ASCII `0x20`..`0x7E`）。
 *
 * ⚠ **非可打印一律用 `?` 占位**（⚠ 不把乱码打进日志）。
 */
private fun Byte.toPrintableChar(): String {
    val value = toInt() and 0xFF
    return if (value in 0x20..0x7E) value.toChar().toString() else "?"
}

/** 十六进制字符表（**大写**）。 */
private const val HEX_UPPER: String = "0123456789ABCDEF"

/** 十六进制字符表（**小写**）。 */
private const val HEX_LOWER: String = "0123456789abcdef"
