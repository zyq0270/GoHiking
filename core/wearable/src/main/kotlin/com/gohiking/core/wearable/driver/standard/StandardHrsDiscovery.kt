package com.gohiking.core.wearable.driver.standard

import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceIdentity
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthDevice
import com.gohiking.core.wearable.driver.ble.BleBondedHit
import com.gohiking.core.wearable.driver.ble.BleScanHit
import java.util.UUID

/**
 * **标准 HRS 驱动的发现层**（纯逻辑 ⇒ 可 JVM 单测）。
 *
 * 发现有**两个来源**（`HealthDriver.kt`：扫描发现 + 已配对设备枚举），
 * 本对象只负责**合并与定因** —— 真正的「扫」与「连」是 Android 侧的事。
 */
internal object StandardHrsDiscovery {

    /**
     * 合并两个来源的命中，**按地址去重**（先到先得：扫描在前）。
     *
     * @param scanned 扫描命中的设备。
     * @param bonded 已配对设备枚举的命中。
     * @param vendorId 驱动标识（写进 [HealthDevice.vendorId] ⇒ 编排层按它路由回来）。
     */
    fun merge(
        scanned: List<BleScanHit>,
        bonded: List<BleBondedHit>,
        vendorId: String = VENDOR_ID,
    ): List<HealthDevice> {
        val byAddress = LinkedHashMap<String, HealthDevice>()
        for (hit in scanned) {
            byAddress.putIfAbsent(hit.address, toDevice(hit.address, hit.name, vendorId))
        }
        for (hit in bonded) {
            byAddress.putIfAbsent(hit.address, toDevice(hit.address, hit.name, vendorId))
        }
        return byAddress.values.toList()
    }

    /**
     * 两个来源都没扫到设备时，给出**唯一**的失败原因。
     *
     * 规则（与 `HealthDriverRegistry` 的聚合规则同源，D-88）：
     * **权限缺失 / 蓝牙关闭是全局阻塞，必须优先暴露**；其余越具体越优先。
     *
     * @param scanFailure 扫描来源的失败原因（null = 该源成功但没命中）。
     * @param bondedFailure 已配对枚举的失败原因（null = 该源成功）。
     * @return 失败原因；**两个来源都没给原因 ⇒ `NOT_DISCOVERABLE`**（扫不到）。
     */
    fun failureReason(
        scanFailure: DeviceReason?,
        bondedFailure: DeviceReason?,
    ): DeviceReason {
        val reasons = listOfNotNull(scanFailure, bondedFailure)
        if (reasons.isEmpty()) return DeviceReason.NOT_DISCOVERABLE
        return reasons.minByOrNull { priorityOf(it) } ?: DeviceReason.NOT_DISCOVERABLE
    }

    /** 命中 → 设备（能力要连上后才复核 ⇒ 这里按驱动声明给 `HEART_RATE`）。 */
    private fun toDevice(address: String, name: String?, vendorId: String): HealthDevice = HealthDevice(
        deviceId = stableDeviceId(address, vendorId),
        vendorId = vendorId,
        modelName = name?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL_NAME,
        identity = DeviceIdentity(
            address = address,
            serial = null,
            vendorCode = null,
            productCode = null,
        ),
        firmwareVersion = null,
        capabilities = setOf(HealthCapability.HEART_RATE),
        connection = DeviceConnectionState.IDLE,
    )

    /**
     * 本地稳定 UUID：按地址派生，**不把 MAC 当 deviceId**（§3.4：不用 MAC；
     * MAC 属设备标识不得导出，PRD §9.5）。
     */
    fun stableDeviceId(address: String, vendorId: String = VENDOR_ID): String =
        UUID.nameUUIDFromBytes("$vendorId:$address".toByteArray(Charsets.UTF_8)).toString()

    /** 失败原因优先级（数值越小越优先；顺序与 `HealthDriverRegistry` 一致）。 */
    private fun priorityOf(reason: DeviceReason): Int =
        FAILURE_PRIORITY[reason] ?: FAILURE_PRIORITY.size

    private val FAILURE_PRIORITY: Map<DeviceReason, Int> = listOf(
        DeviceReason.PERMISSION_MISSING,
        DeviceReason.ADAPTER_OFF,
        DeviceReason.HOST_OCCUPIED,
        DeviceReason.NOT_DISCOVERABLE,
        DeviceReason.NOT_PAIRED,
        DeviceReason.NOT_BOUND_TO_THIS_PHONE,
        DeviceReason.DEVICE_NOT_POWERED,
        DeviceReason.UNSUPPORTED,
        DeviceReason.UNKNOWN,
    ).withIndex().associate { (index, reason) -> reason to index }

    /** 驱动标识（编排层按它路由回本驱动）。 */
    const val VENDOR_ID: String = "standard-hrs"

    /**
     * 设备名缺失时的占位型号。
     *
     * ⚠ **语言中立**（DEV §1.6：core 层不放面向用户的文案）——
     * `modelName` 会被 `WearPairingScreen` **直接显示** ⇒ 用中文会在英文界面露中文。
     * 口径照 JRing（`JringHealthDriver.DEFAULT_MODEL_NAME = "JRing"`）：用**类型代号**。
     */
    const val DEFAULT_MODEL_NAME: String = "HRS"
}
