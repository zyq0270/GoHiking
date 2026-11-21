package com.gohiking.core.wearable.driver.ble

/**
 * **写类型**（通用 BLE 层，厂商无关）。
 *
 * ⚠ **这里只是「调用方希望用哪种写类型」的期望**，**不是最终生效的类型** ——
 * 最终生效的类型由 [resolveWriteType] 按**特征自身的属性**向下兼容后决定：
 * 特征不支持就降级（只支持无响应写 ⇒ 有响应写自动降级成无响应写）；
 * 特征完全不可写 ⇒ 解析结果是 null（写不进去，**不抛异常**）。
 *
 * ⚠ **枚举放在本文件**（`BleCharacteristicSpec.kt`）而不是另起 `BleWriteType.kt` ——
 * 它**只服务于** [BleCharacteristicSpec.writeType] 这一个字段，与 spec 放一起读起来更顺；
 * 像 [BleGattProperties] 那种「Android 常量的纯复刻」才值得单独成文件。
 */
enum class BleWriteType {
    /** 写**有响应**（对应 `PROPERTY_WRITE`，0x08）—— 设备回 ACK，可等写回调。 */
    WITH_RESPONSE,

    /** 写**无响应**（对应 `PROPERTY_WRITE_NO_RESPONSE`，0x04）—— 设备不回 ACK。 */
    WITHOUT_RESPONSE,
}

/**
 * **特征定位描述** —— 通用 BLE 层只认「特征 UUID + 动作」，**不认协议字节**。
 *
 * @property uuid 特征值 UUID（比较走**规范化**，大小写 / 短格式都算相等）。
 * @property writable 是否需要**可写**的特征值（写命令时用）。
 * @property notifiable 是否需要**可通知**的特征值（订阅时用）。
 * @property requiresCccd 订阅时是否需要写 **CCCD 描述符**（`0x2902`，写 `01 00` 开通知）。
 * @property writeType **调用方希望用哪种写类型**（默认 [BleWriteType.WITH_RESPONSE]）。
 *   ⚠ 这只是**期望**，**不是**最终生效的类型 —— 实际生效的类型会按**特征自身的属性**
 *   向下兼容（见 [resolveWriteType]）；默认值保持既有行为不变（**零破坏**）。
 *
 * ⚠ **本对象不描述「发什么字节」** —— 字节是协议私有的，由驱动自己组；
 * 通用层只负责「把这段字节写到哪个特征值上」。
 */
data class BleCharacteristicSpec(
    val uuid: String,
    val writable: Boolean = false,
    val notifiable: Boolean = false,
    val requiresCccd: Boolean = false,
    val writeType: BleWriteType = BleWriteType.WITH_RESPONSE,
) {
    /** 规范化后的 UUID（大小写不敏感、16 / 32 位短格式补全为 128 位）。 */
    val normalizedUuid: String = normalizeBleUuid(uuid)

    /**
     * 这个 spec 是否**匹配**某个已发现特征值。
     *
     * 判定 = UUID 相等（规范化后） **且** 能力位满足（spec 要求的必须具备）。
     */
    fun matches(characteristic: BleGattCharacteristic): Boolean {
        if (characteristic.normalizedUuid != normalizedUuid) return false
        if (writable && !characteristic.writable) return false
        if (notifiable && !characteristic.notifiable) return false
        return true
    }
}
