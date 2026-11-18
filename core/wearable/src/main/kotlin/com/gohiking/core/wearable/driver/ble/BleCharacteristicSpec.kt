package com.gohiking.core.wearable.driver.ble

/**
 * **特征定位描述** —— 通用 BLE 层只认「特征 UUID + 动作」，**不认协议字节**。
 *
 * @property uuid 特征值 UUID（比较走**规范化**，大小写 / 短格式都算相等）。
 * @property writable 是否需要**可写**的特征值（写命令时用）。
 * @property notifiable 是否需要**可通知**的特征值（订阅时用）。
 * @property requiresCccd 订阅时是否需要写 **CCCD 描述符**（`0x2902`，写 `01 00` 开通知）。
 *
 * ⚠ **本对象不描述「发什么字节」** —— 字节是协议私有的，由驱动自己组；
 * 通用层只负责「把这段字节写到哪个特征值上」。
 */
data class BleCharacteristicSpec(
    val uuid: String,
    val writable: Boolean = false,
    val notifiable: Boolean = false,
    val requiresCccd: Boolean = false,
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
