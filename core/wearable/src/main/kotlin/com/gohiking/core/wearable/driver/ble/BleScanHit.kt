package com.gohiking.core.wearable.driver.ble

import com.gohiking.core.wearable.domain.DeviceReason

/**
 * 一次 BLE 扫描命中的设备（**厂商无关**的纯数据）。
 *
 * 只描述「广播里看到了什么」，**不含任何协议字节语义** —— 帧的编解码是驱动私有类
 * （`core/wearable/driver/HealthDriver.kt` 的纪律：本层只做传输，不做编解码）。
 *
 * @property address BLE 地址（Android 10+ 可能是随机地址 ⇒ 只用于本地生成稳定 UUID）。
 * @property name 广播名（可能为空 —— 有些设备不广播名字）。
 * @property rssi 信号强度（dBm）。
 * @property serviceUuids 广播里声明的服务 UUID（**规范化后的 128 位小写串**）。
 * @property manufacturerData 厂商私有数据：companyId → 原始字节。
 */
data class BleScanHit(
    val address: String,
    val name: String?,
    val rssi: Int,
    val serviceUuids: List<String> = emptyList(),
    val manufacturerData: Map<Int, ByteArray> = emptyMap(),
) {

    /** 广播里是否声明了 [uuid] 这个服务（UUID 比较走**规范化**，大小写 / 短格式都算相等）。 */
    fun hasServiceUuid(uuid: String): Boolean {
        val wanted = normalizeBleUuid(uuid)
        return serviceUuids.any { normalizeBleUuid(it) == wanted }
    }

    /** 广播里是否带 [companyId] 的厂商私有数据。 */
    fun hasManufacturerData(companyId: Int): Boolean = manufacturerData.containsKey(companyId)

    /** 取 [companyId] 的厂商私有数据字节（没有则 null）。 */
    fun manufacturerPayload(companyId: Int): ByteArray? = manufacturerData[companyId]

    /**
     * 内容相等（**厂商数据按字节内容比，不按数组引用**）。
     *
     * ⚠ `data class` 自动生成的 `equals` 对 `ByteArray` 是**引用相等** ⇒ 厂商数据必须
     * 手动按内容比，否则两个「内容相同、数组不同」的命中会被判为不等（单测里最容易踩）。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BleScanHit) return false
        if (address != other.address) return false
        if (name != other.name) return false
        if (rssi != other.rssi) return false
        if (serviceUuids != other.serviceUuids) return false
        if (manufacturerData.keys != other.manufacturerData.keys) return false
        return manufacturerData.all { (companyId, bytes) ->
            val otherBytes = other.manufacturerData[companyId]
            otherBytes != null && otherBytes.contentEquals(bytes)
        }
    }

    /** 与 [equals] 配套（厂商数据按 companyId 集合算，不按数组内容）。 */
    override fun hashCode(): Int {
        var result = address.hashCode()
        result = 31 * result + (name?.hashCode() ?: 0)
        result = 31 * result + rssi
        result = 31 * result + serviceUuids.hashCode()
        result = 31 * result + manufacturerData.keys.hashCode()
        return result
    }
}

/**
 * 一次扫描的结果（**纯数据** ⇒ 可 JVM 单测，不碰 Android）。
 *
 * @property hits 命中 [BleDeviceMatcher] 指纹的设备（按地址去重，先到先得）。
 * @property failure 失败原因（null = 扫到了）。
 */
data class BleScanResult(
    val hits: List<BleScanHit>,
    val failure: DeviceReason?,
)
