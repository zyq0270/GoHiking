package com.gohiking.core.wearable.driver.ble

/**
 * **厂商指纹** —— 判断一次扫描命中是不是「我要的那个设备」。
 *
 * ## 边界（本层的核心纪律）
 *
 * 通用 BLE 层只提供**判据的组合积木**（广播名片段 / 广播服务 / 厂商数据 companyId），
 * **厂商私有指纹（型号名字片段、私有 companyId、私有服务 UUID）由各厂商驱动在自己的
 * 私有包里组装** ⇒ 本层不出现任何厂商私有 UUID / 帧语义。
 *
 * 组装示例（**在厂商自己的私有包里**写，通用层只提供积木）：
 * ```kotlin
 * // driver/<vendor>/…：厂商私有知识留在厂商私有包
 * private val matcher = BleDeviceMatcher.fingerprint(
 *     nameFragments = listOf("<厂商型号片段>"),
 *     serviceUuids = listOf("<厂商私有广播服务 UUID>"),
 *     manufacturerIds = listOf(<厂商 companyId>),
 * )
 * ```
 *
 * @see BleDeviceMatcher.fingerprint 组合入口
 */
interface BleDeviceMatcher {

    /** 这次扫描命中是不是目标设备。 */
    fun matches(hit: BleScanHit): Boolean

    companion object {

        /** 任何设备都匹配（用于「已配对设备枚举」这类**不靠广播指纹**的场景）。 */
        fun anyDevice(): BleDeviceMatcher = AnyDeviceMatcher

        /** 组合多个判据（**任一命中即可**）。 */
        fun anyOf(vararg matchers: BleDeviceMatcher): BleDeviceMatcher =
            AnyOfBleMatcher(matchers.toList())

        /** 组合多个判据（**全部命中才算**）。 */
        fun allOf(vararg matchers: BleDeviceMatcher): BleDeviceMatcher =
            AllOfBleMatcher(matchers.toList())

        /**
         * 按「广播名片段 / 广播服务 / 厂商数据 companyId」组一个指纹。
         *
         * ## 判定语义（**行为契约**）
         *
         * 三个类别之间是**任一命中即可**（OR），类别内部也是**任一命中即可** ——
         * 与「厂商用广播名 + 广播服务 + 厂商数据三条线索里的任意一条认出自家设备」的实际做法一致。
         *
         * 三类全空 ⇒ 匹配任何设备（等价 [anyDevice]）。
         */
        fun fingerprint(
            nameFragments: List<String> = emptyList(),
            serviceUuids: List<String> = emptyList(),
            manufacturerIds: List<Int> = emptyList(),
        ): BleDeviceMatcher {
            val matchers = buildList {
                nameFragments.forEach { add(NameFragmentMatcher(it)) }
                serviceUuids.forEach { add(AdvertisedServiceMatcher(it)) }
                manufacturerIds.forEach { add(ManufacturerIdMatcher(it)) }
            }
            // 三类全空 ⇒ 没有指纹可用 ⇒ 匹配任何设备（等价 [anyDevice]，而不是「谁都不匹配」）
            return if (matchers.isEmpty()) AnyDeviceMatcher else AnyOfBleMatcher(matchers)
        }
    }
}

/** 广播名里含指定片段（**大小写不敏感**）。 */
data class NameFragmentMatcher(val fragment: String) : BleDeviceMatcher {
    override fun matches(hit: BleScanHit): Boolean {
        val lowerFragment = fragment.trim().lowercase()
        if (lowerFragment.isEmpty()) return false
        val name = hit.name?.lowercase() ?: return false
        return name.contains(lowerFragment)
    }
}

/** 广播里声明了指定服务（UUID 走**规范化**比较）。 */
data class AdvertisedServiceMatcher(val uuid: String) : BleDeviceMatcher {
    override fun matches(hit: BleScanHit): Boolean = hit.hasServiceUuid(uuid)
}

/** 广播里带了指定 companyId 的厂商私有数据。 */
data class ManufacturerIdMatcher(val companyId: Int) : BleDeviceMatcher {
    override fun matches(hit: BleScanHit): Boolean = hit.hasManufacturerData(companyId)
}

/** 任一判据命中即可（空判据集 = 不匹配任何设备）。 */
data class AnyOfBleMatcher(val matchers: List<BleDeviceMatcher>) : BleDeviceMatcher {
    override fun matches(hit: BleScanHit): Boolean = matchers.any { it.matches(hit) }
}

/** 全部判据都要命中（空判据集 = 匹配任何设备）。 */
data class AllOfBleMatcher(val matchers: List<BleDeviceMatcher>) : BleDeviceMatcher {
    override fun matches(hit: BleScanHit): Boolean = matchers.all { it.matches(hit) }
}

/** 匹配任何设备。 */
data object AnyDeviceMatcher : BleDeviceMatcher {
    override fun matches(hit: BleScanHit): Boolean = true
}
