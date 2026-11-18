package com.gohiking.core.wearable.driver.huawei

import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.driver.DeviceConnectionException

/**
 * **0x0101 LinkParams**（连接后的第一轮协商：双方对齐协议参数）。
 *
 * ## 请求（真机 TX 逐字节）
 *
 * ```
 * payload = 01 01（命令字） | 01 00 | 02 00 | 03 00 | 04 00 | 10 00
 * ```
 * ⇒ **tag 1/2/3/4/10 各一个空值 TLV**（顺序即此）。
 *
 * ## 响应（真机 RX，43 B payload = 命令字 2 + TLV 41）
 *
 * | tag | len | 值 | 含义 |
 * |---|---|---|---|
 * | 0x01 | 1 | `0x01` | protocolVersion |
 * | 0x02 | 2 | `0x03FE` | sliceSize（分片上限 1022） |
 * | 0x03 | 2 | `0x03DE` | mtu（990） |
 * | 0x04 | 2 | `0x0000` | interval（包间隔 ms） |
 * | 0x05 | 18 | `00 01` + 16B | **authVersion = value[1]**；nonce = value[2..17] |
 * | 0x07 | 1 | `0x04` | **deviceSupportType = 4 ⇒ HiChain3** |
 * | 0x09 | 1 | `0x00` | bondState（0 = 不需要系统级配对） |
 * | 0x0C | 1 | （可选） | encryptMethod（1 = GCM）；**响应里可能没有** |
 *
 * ⚠ **authVersion 在 value[1]（不是 value[0]）** —— 早前按 value[0] 取会得到 0
 * （0 会误选 DIGEST_SECRET_v3）。
 * ⚠ **TLV 0x0C 可能不存在** ⇒ **缺省取 0**（0 = 未知算法 ⇒ 走 AES/CBC 分支）。
 */
data class HuaweiLinkParams(
    val protocolVersion: Int,
    val sliceSize: Int,
    val mtu: Int,
    val intervalMs: Int,
    val authVersion: Int,
    val serverNonce: ByteArray,
    val deviceSupportType: Int,
    val encryptMethod: Int,
    val bondState: Int,
) {
    /** 本机 authId 等不需要的字段之外，握手要用的都在这里。 */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HuaweiLinkParams) return false
        return protocolVersion == other.protocolVersion &&
            sliceSize == other.sliceSize &&
            mtu == other.mtu &&
            intervalMs == other.intervalMs &&
            authVersion == other.authVersion &&
            serverNonce.contentEquals(other.serverNonce) &&
            deviceSupportType == other.deviceSupportType &&
            encryptMethod == other.encryptMethod &&
            bondState == other.bondState
    }

    override fun hashCode(): Int {
        var result = protocolVersion
        result = 31 * result + sliceSize
        result = 31 * result + mtu
        result = 31 * result + intervalMs
        result = 31 * result + authVersion
        result = 31 * result + serverNonce.contentHashCode()
        result = 31 * result + deviceSupportType
        result = 31 * result + encryptMethod
        result = 31 * result + bondState
        return result
    }

    companion object {

        /** 命令字：service `0x01` + command `0x01`。 */
        const val COMMAND: Int = 0x0101

        /** deviceSupportType = 4 ⇒ **HiChain3**（其它值 ⇒ 协议不认识）。 */
        const val HICHain3_SUPPORT_TYPE: Int = 4

        /** 请求帧（**真机 TX 逐字节**）：5 个空值 TLV（tag 1/2/3/4/10）。 */
        fun requestFrame(): HuaweiFrame {
            val tlvs = listOf(
                HuaweiTlv(0x01, ByteArray(0)),
                HuaweiTlv(0x02, ByteArray(0)),
                HuaweiTlv(0x03, ByteArray(0)),
                HuaweiTlv(0x04, ByteArray(0)),
                HuaweiTlv(0x10, ByteArray(0)),
            )
            return HuaweiFrame(
                command = COMMAND,
                payload = huaweiPayload(COMMAND, tlvs),
                control = HuaweiFrameControl.SINGLE,
            )
        }

        /**
         * 解析响应。
         *
         * @throws DeviceConnectionException **deviceSupportType ≠ 4 ⇒ `UNSUPPORTED`**
         *   （设备支持的鉴权方式我们不认识）；其它缺失字段 ⇒ `DEVICE_NOT_POWERED`。
         */
        fun parse(frame: HuaweiFrame): HuaweiLinkParams {
            val tlvs = HuaweiTlvCodec.parse(frame.tlvBytes)
                ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0101 响应 TLV 解析失败")
            val supportType = HuaweiTlvCodec.findUInt(tlvs, 0x07)?.toInt()
                ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0101 响应缺少 deviceSupportType")
            if (supportType != HICHain3_SUPPORT_TYPE) {
                throw DeviceConnectionException(
                    DeviceReason.UNSUPPORTED,
                    "设备鉴权方式不是 HiChain3（deviceSupportType=$supportType）",
                )
            }
            val nonceTlv = HuaweiTlvCodec.find(tlvs, 0x05)
                ?: throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0101 响应缺少 nonce")
            if (nonceTlv.value.size < 3) {
                throw DeviceConnectionException(DeviceReason.DEVICE_NOT_POWERED, "0x0101 响应的 nonce 太短")
            }
            return HuaweiLinkParams(
                protocolVersion = HuaweiTlvCodec.findUInt(tlvs, 0x01)?.toInt() ?: 0,
                sliceSize = HuaweiTlvCodec.findUInt(tlvs, 0x02)?.toInt() ?: 0,
                mtu = HuaweiTlvCodec.findUInt(tlvs, 0x03)?.toInt() ?: 0,
                intervalMs = HuaweiTlvCodec.findUInt(tlvs, 0x04)?.toInt() ?: 0,
                // ⚠ authVersion 在 value[1]（不是 value[0]）
                authVersion = nonceTlv.value[1].toInt() and 0xFF,
                serverNonce = nonceTlv.value.copyOfRange(2, nonceTlv.value.size),
                deviceSupportType = supportType,
                // ⚠ TLV 0x0C 可能不存在 ⇒ 缺省 0
                encryptMethod = HuaweiTlvCodec.findUInt(tlvs, 0x0C)?.toInt() ?: 0,
                bondState = HuaweiTlvCodec.findUInt(tlvs, 0x09)?.toInt() ?: 0,
            )
        }
    }
}
