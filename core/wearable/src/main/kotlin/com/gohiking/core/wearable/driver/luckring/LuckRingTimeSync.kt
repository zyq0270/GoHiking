package com.gohiking.core.wearable.driver.luckring

/**
 * **时间同步载荷**（dataType 104，**9 字节**）。
 *
 * 布局（依据 `transport-evidence.md` §7.2；`payload-evidence.md` §3.15；
 * 原厂 `entity/k6/K6_CESyncTime.java:47-56`）：
 *
 * ```
 * off 0..3 : u32LE epochSeconds  手机当前 epoch 秒
 * off 4..7 : i32LE zoneOffsetSeconds  时区偏移秒（**可为负**）
 * off 8    : u8    formatFlags   bit0 = 12/24 小时制，bit1 = 月日排序
 * ```
 *
 * ⚠ 原厂写格式位用的是 `timeFormat ^ (mdFormat << 1)`（**异或**，`K6_CESyncTime.java:54`）
 * ⇒ 当两个入参都是 0/1 时 **异或 == 按位或** ⇒ 本实现按**位域**处理。
 *
 * ⚠⚠ **时区偏移必须由调用方显式注入**：本类**不读系统默认时区**
 * （原厂 `K6_CESyncTime.getCurrentTime()` `:34-37` 用 `TimeZone.getDefault().getOffset(now)`
 * ⇒ 换时区就换归属日 ⇒ 属仓库红线「时区必填」）。
 *
 * @property epochSeconds epoch 秒。
 * @property zoneOffsetSeconds 时区偏移秒（东八区 = `+28800`；西 = 负）。
 * @property formatFlags 格式位（bit0 = 12/24 小时制，bit1 = 月日排序）。
 */
data class LuckRingTimeSyncPayload(
    val epochSeconds: Long,
    val zoneOffsetSeconds: Int,
    val formatFlags: Int,
)

/** 格式位 **bit0**：12 / 24 小时制。 */
const val LUCKRING_TIME_FORMAT_12_24_HOUR: Int = 0x01

/** 格式位 **bit1**：月日排序。 */
const val LUCKRING_TIME_FORMAT_MONTH_DAY_ORDER: Int = 0x02

/**
 * **编码时间同步载荷**（9 字节）。
 *
 * @param epochSeconds epoch 秒（0..4294967295）。
 * @param zoneOffsetSeconds 时区偏移秒（**必填** ⇒ ⚠ 本函数**不读系统默认时区**）。
 * @param formatFlags 格式位（[LUCKRING_TIME_FORMAT_12_24_HOUR] / [LUCKRING_TIME_FORMAT_MONTH_DAY_ORDER]）。
 * @throws IllegalArgumentException epoch 超出 u32。
 */
fun encodeTimeSync(
    epochSeconds: Long,
    zoneOffsetSeconds: Int,
    formatFlags: Int = 0,
): ByteArray {
    require(epochSeconds in 0..0xFFFFFFFFL) { "epoch 秒超 u32：$epochSeconds" }
    val out = ByteArray(9)
    LuckRingBytes.u32LeToBytes(epochSeconds).copyInto(destination = out, destinationOffset = 0)
    LuckRingBytes.i32LeToBytes(zoneOffsetSeconds).copyInto(destination = out, destinationOffset = 4)
    out[8] = (formatFlags and 0xFF).toByte()
    return out
}

/**
 * **解析时间同步载荷**（9 字节）。
 *
 * @return 解析结果；**载荷长度 != 9 ⇒ `null`**（⚠ 不抛异常、不猜）。
 */
fun parseTimeSync(payload: ByteArray): LuckRingTimeSyncPayload? {
    if (payload.size != 9) return null
    return LuckRingTimeSyncPayload(
        epochSeconds = LuckRingBytes.u32Le(payload, 0),
        zoneOffsetSeconds = LuckRingBytes.i32Le(payload, 4),
        formatFlags = LuckRingBytes.u8(payload, 8),
    )
}
