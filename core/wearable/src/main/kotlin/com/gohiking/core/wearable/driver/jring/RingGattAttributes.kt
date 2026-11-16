package com.gohiking.core.wearable.driver.jring

import java.util.UUID

/**
 * JRing 私有协议的 GATT 常量（实机抓包 + SDK 静态分析；docs/BLE-RING-INTEGRATION.md §1.1）。
 *
 * ⚠ **UUID 直接写死即可**：实测该型号不下发 UUID，运行时发现拿到的就是这几个。
 *
 * | 角色 | UUID |
 * | --- | --- |
 * | 厂商数据服务 | `000056ff-0000-1000-8000-00805f9b34fb` |
 * | 写特征值（手机→戒指，SDK 名 `HJT_IBRACELETPLUS_TX`） | `000033f3-0000-1000-8000-00805f9b34fb` |
 * | 通知特征值（戒指→手机，SDK 名 `HJT_IBRACELETPLUS_RX`） | `000033f4-0000-1000-8000-00805f9b34fb` |
 * | CCC 描述符 | `00002902-0000-1000-8000-00805f9b34fb` |
 */
object RingGattAttributes {

    /** 厂商数据服务（本次实测使用的那条）。 */
    const val VENDOR_DATA_SERVICE: String = "000056ff-0000-1000-8000-00805f9b34fb"

    /** 写特征值：手机 → 戒指。 */
    const val WRITE_CHARACTERISTIC: String = "000033f3-0000-1000-8000-00805f9b34fb"

    /** 通知特征值：戒指 → 手机。 */
    const val NOTIFY_CHARACTERISTIC: String = "000033f4-0000-1000-8000-00805f9b34fb"

    /** CCC 描述符（写 `01 00` 开通知）。 */
    const val CCC_DESCRIPTOR: String = "00002902-0000-1000-8000-00805f9b34fb"

    /** Generic Access 服务（`00002a00` 设备名 / `00002a01` 外观）。 */
    const val GENERIC_ACCESS_SERVICE: String = "00001800-0000-1000-8000-00805f9b34fb"

    /** Generic Access · 设备名特征值。 */
    const val DEVICE_NAME_CHARACTERISTIC: String = "00002a00-0000-1000-8000-00805f9b34fb"

    /** Generic Access · 外观特征值。 */
    const val APPEARANCE_CHARACTERISTIC: String = "00002a01-0000-1000-8000-00805f9b34fb"

    /** Generic Attribute 服务。 */
    const val GENERIC_ATTRIBUTE_SERVICE: String = "00001801-0000-1000-8000-00805f9b34fb"

    /** 厂商服务（实测 9 个 128-bit 特征值；广播里也带这个 UUID）。 */
    const val MANUFACTURER_SERVICE: String = "0000fef5-0000-1000-8000-00805f9b34fb"

    /** 厂商数据服务 UUID。 */
    val SERVICE_UUID: UUID = UUID.fromString(VENDOR_DATA_SERVICE)

    /** 写特征值 UUID。 */
    val WRITE_UUID: UUID = UUID.fromString(WRITE_CHARACTERISTIC)

    /** 通知特征值 UUID。 */
    val NOTIFY_UUID: UUID = UUID.fromString(NOTIFY_CHARACTERISTIC)

    /** CCC 描述符 UUID。 */
    val CCC_UUID: UUID = UUID.fromString(CCC_DESCRIPTOR)

    /** 广播里出现的厂商服务 UUID（用于「不连上就能识别」的指纹匹配）。 */
    val MANUFACTURER_SERVICE_UUID: UUID = UUID.fromString(MANUFACTURER_SERVICE)

    /** Generic Access · 设备名 UUID。 */
    val DEVICE_NAME_UUID: UUID = UUID.fromString(DEVICE_NAME_CHARACTERISTIC)
}
