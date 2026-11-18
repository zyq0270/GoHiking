package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException

/**
 * **0x0116 QueryAvailable**（service `0x01` / command `0x16`）。
 *
 * ## 为什么加这一步（2026-11-18 反编译实证）
 *
 * 华为运动健康反编译出来的握手链是：
 *
 * ```
 * 0x0101 LinkParams → 0x0116 QueryAvailable → 0x0133 安全协商 → [0x012C 取 pin code] → 0x0128 deviceAuth
 * ```
 *
 * ⇒ 我们此前**漏发了 0x0116**，而且把 0x012C 放在 0x0133 **之前**（官方是之后）。
 * ⇒ 表可能因为缺这一步而**静默丢弃**后面的首配请求（实测：op=0x01 时表一个字节都不回）。
 *
 * ## 报文形态（真机抓包逐字节）
 *
 * ```
 * TX：5a 00 05 00 0116 0100    ad5f     ← payload = 命令字 + TLV(tag=0x01, len=0)
 * RX：5a 00 06 00 0116 010101  c0d5     ← payload = 命令字 + TLV(tag=0x01, len=1, value=0x01)
 * ```
 *
 * 响应 TLV `0x01` = `check_available_status`：`0` = 不可用、`1` = 可用、`-1` = 未知
 * （反编译得到：官方 App 在 `0` 时会终止握手）。
 */
object HuaweiQueryAvailable {

    /** 命令字：service `0x01` + command `0x16`。 */
    const val COMMAND: Int = 0x0116

    /** 响应 TLV `0x01` = 可用。 */
    const val STATUS_AVAILABLE: Int = 1

    /** 响应 TLV `0x01` = 不可用。 */
    const val STATUS_UNAVAILABLE: Int = 0

    /** 响应 TLV `0x01` = 未知。 */
    const val STATUS_UNKNOWN: Int = -1

    /** 请求帧（**真机 TX 逐字节**：TLV 0x01 空值）。 */
    fun requestFrame(): HuaweiFrame {
        val tlvs = listOf(HuaweiTlv(0x01, ByteArray(0)))
        return HuaweiFrame(
            command = COMMAND,
            payload = huaweiPayload(COMMAND, tlvs),
            control = HuaweiFrameControl.SINGLE,
        )
    }

    /**
     * 解析响应（取 TLV `0x01` 的整数值）。
     *
     * @throws DeviceConnectionException TLV 解析失败或缺少状态值。
     */
    fun parseResponse(frame: HuaweiFrame): Int {
        val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0116 响应 TLV 解析失败")
        val value = HuaweiTlvCodec.find(tlvs, 0x01)?.value
            ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0116 响应缺少状态")
        return value.firstOrNull()?.toInt() ?: STATUS_UNKNOWN
    }
}
