package com.gohiking.core.wearable.driver

/**
 * 驱动连设备走哪条传输层（注册表据此**剪枝与分组**）。
 *
 * - [GATT] —— BLE GATT（标准 BLE 服务 / BLE 私有协议）；
 * - [RFCOMM] —— 经典蓝牙 SPP（某些品牌的专有协议走这条路）。
 *
 * ⚠ **本批次只有 GATT 驱动**；[RFCOMM] 只是枚举值（RFCOMM 传输实现到对应批次才加）。
 *
 * ## 为什么注册表要知道这个
 *
 * 探测认领时，注册表要**按传输层分组**试：
 * **同一组内第一个「传输层失败」即中止该组** —— 同组下一个驱动用的是同一条射频、
 * 同一个设备，再试一次只会再吃一次同样的超时（8 s）。
 */
enum class DeviceTransport {
    /** BLE GATT。 */
    GATT,

    /** 经典蓝牙 RFCOMM / SPP。 */
    RFCOMM,
}
