package com.gohiking.core.wearable.driver.ble

/**
 * Bluetooth SIG 分配的标准 UUID（**厂商无关** —— 与「厂商私有协议」无关）。
 *
 * ⚠ 这里只放 **SIG 分配号**（标准服务 / 标准特征 / 标准描述符）；
 * **任何厂商私有 UUID 都不许进这里**（那是厂商驱动私有包的事）。
 */
object StandardBleUuids {

    /** Client Characteristic Configuration 描述符（开通知写 `01 00` / 开指示写 `02 00`）。 */
    const val CCC_DESCRIPTOR: String = "00002902-0000-1000-8000-00805f9b34fb"

    /** 标准心率服务（HRS，`0x180D`）。 */
    const val HEART_RATE_SERVICE: String = "0000180d-0000-1000-8000-00805f9b34fb"

    /** HRS · 心率测量特征值（`0x2A37`，notify）。 */
    const val HEART_RATE_MEASUREMENT: String = "00002a37-0000-1000-8000-00805f9b34fb"

    /** HRS · 身体传感器位置特征值（`0x2A38`，read）。 */
    const val BODY_SENSOR_LOCATION: String = "00002a38-0000-1000-8000-00805f9b34fb"

    /** 设备信息服务（`0x180A`）。 */
    const val DEVICE_INFORMATION_SERVICE: String = "0000180a-0000-1000-8000-00805f9b34fb"

    /** 电池服务（`0x180F`）。 */
    const val BATTERY_SERVICE: String = "0000180f-0000-1000-8000-00805f9b34fb"

    /** 电池服务 · 电池电量特征值（`0x2A19`，read / notify）。 */
    const val BATTERY_LEVEL: String = "00002a19-0000-1000-8000-00805f9b34fb"
}

/**
 * GATT 特征值的**属性标志位**（与 `android.bluetooth.BluetoothGattCharacteristic`
 * 的同名常量同值 —— 这里用纯常量复刻，是为了让「可写 / 可通知」的判定可 JVM 单测）。
 */
object BleGattProperties {
    /** 广播。 */
    const val BROADCAST: Int = 0x01

    /** 读。 */
    const val READ: Int = 0x02

    /** 写（无响应）。 */
    const val WRITE_NO_RESPONSE: Int = 0x04

    /** 写（有响应）。 */
    const val WRITE: Int = 0x08

    /** 通知。 */
    const val NOTIFY: Int = 0x10

    /** 指示。 */
    const val INDICATE: Int = 0x20

    /** 带签名写。 */
    const val SIGNED_WRITE: Int = 0x40

    /** 扩展属性。 */
    const val EXTENDED_PROPS: Int = 0x80
}

/**
 * 一个 GATT 特征值的**纯数据**描述。
 *
 * @property uuid 特征值 UUID（原始串；比较一律走 [normalizedUuid]）。
 * @property properties 属性标志位（见 [BleGattProperties]）。
 */
data class BleGattCharacteristic(
    val uuid: String,
    val properties: Int,
) {
    /** 规范化后的 UUID（大小写不敏感、16 / 32 位短格式补全为 128 位）。 */
    val normalizedUuid: String = normalizeBleUuid(uuid)

    /** 是否可读（`PROPERTY_READ`）。 */
    val readable: Boolean get() = properties and BleGattProperties.READ != 0

    /** 是否可写（`PROPERTY_WRITE` 或 `PROPERTY_WRITE_NO_RESPONSE`）。 */
    val writable: Boolean get() =
        properties and (BleGattProperties.WRITE or BleGattProperties.WRITE_NO_RESPONSE) != 0

    /** 是否可通知（`PROPERTY_NOTIFY` 或 `PROPERTY_INDICATE`）。 */
    val notifiable: Boolean get() =
        properties and (BleGattProperties.NOTIFY or BleGattProperties.INDICATE) != 0
}

/**
 * 一个 GATT 服务的**纯数据**描述。
 *
 * @property uuid 服务 UUID（原始串；比较走 [normalizedUuid]）。
 * @property characteristics 该服务下的全部特征值。
 */
data class BleGattService(
    val uuid: String,
    val characteristics: List<BleGattCharacteristic>,
) {
    /** 规范化后的 UUID。 */
    val normalizedUuid: String = normalizeBleUuid(uuid)
}

/**
 * GATT **服务目录** —— 连接成功后把设备暴露的**全部** service / characteristic 枚举出来。
 *
 * 纯数据 + 纯解析 ⇒ **可 JVM 单测**（Android 侧只负责把 `BluetoothGattService`
 * 映射成这里的纯数据，映射规则见 `AndroidBleGattClient`）。
 *
 * 通用层只认「**服务 / 特征 UUID + 能力位（可写 / 可通知）**」，
 * **不知道任何协议字节**（帧长、命令码、厂商 UUID 都不在这里）。
 */
data class BleGattServiceCatalog(
    val services: List<BleGattService>,
) {

    /** 目录是否为空（一个服务都没发现）。 */
    val isEmpty: Boolean get() = services.isEmpty()

    /** 全部特征值（按服务顺序 → 特征顺序展平）。 */
    val characteristics: List<BleGattCharacteristic> get() = services.flatMap { it.characteristics }

    /** 按 UUID 找服务（找不到返回 null）。 */
    fun service(uuid: String): BleGattService? {
        val wanted = normalizeBleUuid(uuid)
        return services.firstOrNull { it.normalizedUuid == wanted }
    }

    /**
     * 按 [spec] **定位特征值**（找不到返回 null）。
     *
     * ## 选择规则（**行为契约**）
     *
     * 1. **UUID 必须相等** —— 比较走**规范化**（大小写不敏感；16 位短格式 `180d` 与
     *    32 位 `0000180d` 都会补全成 128 位标准 UUID）；
     * 2. **能力位必须满足** —— spec 声明 [BleCharacteristicSpec.writable] ⇒ 候选必须**可写**；
     *    声明 [BleCharacteristicSpec.notifiable] ⇒ 候选必须**可通知**；
     * 3. **多个候选同时满足时取第一个**（服务顺序 → 特征顺序）——
     *    与 Android `getService(uuid).getCharacteristic(uuid)` 的「首个匹配」语义一致，
     *    **保证「目录里选到的」与「真机上读到的」是同一个特征值**；
     * 4. 一个都没有 ⇒ 返回 null（**不是异常**：特征不存在是正常情形，由调用方决定降级）。
     */
    fun find(spec: BleCharacteristicSpec): BleGattCharacteristic? {
        val wanted = spec.normalizedUuid
        return characteristics.firstOrNull { characteristic ->
            characteristic.normalizedUuid == wanted &&
                (!spec.writable || characteristic.writable) &&
                (!spec.notifiable || characteristic.notifiable)
        }
    }

    companion object {
        /**
         * 解析服务目录。
         *
         * 只做两件事：**规范化 UUID**（统一小写、补全短格式）+ **保持设备给出的顺序**
         * （顺序即「首个匹配」规则的依据 ⇒ 不能重排）。
         */
        fun parse(services: List<BleGattService>): BleGattServiceCatalog =
            BleGattServiceCatalog(
                services.map { service ->
                    BleGattService(
                        uuid = service.uuid,
                        characteristics = service.characteristics,
                    )
                },
            )
    }
}

/**
 * **规范化 BLE UUID**（纯函数）。
 *
 * - 去掉首尾空白与花括号，统一小写；
 * - 16 位短格式（`180d`）与 32 位格式（`0000180d`）补全成 128 位标准 UUID
 *   （基址 `0000xxxx-0000-1000-8000-00805f9b34fb`）—— Android 返回的永远是 128 位，
 *   但标准服务在文档 / 广播里常写成短格式 ⇒ **不规范化就会「同一个服务认成两个」**。
 */
fun normalizeBleUuid(raw: String): String {
    val cleaned = raw.trim().removeSurrounding("{", "}").lowercase()
    return when (cleaned.length) {
        4 -> "0000$cleaned-0000-1000-8000-00805f9b34fb"
        8 -> "$cleaned-0000-1000-8000-00805f9b34fb"
        else -> cleaned
    }
}
