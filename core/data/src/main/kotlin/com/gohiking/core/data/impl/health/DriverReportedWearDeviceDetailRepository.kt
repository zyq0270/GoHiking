package com.gohiking.core.data.impl.health

import com.gohiking.core.data.repository.BoundHealthDevice
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.WearDeviceDetail
import com.gohiking.core.data.repository.WearDeviceDetailRepository
import com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfoHub
import com.gohiking.core.wearable.driver.huawei.HuaweiDeviceInfoState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * **设备详情**的实现（编排层）—— **厂商中立契约** ← 厂商私有实现。
 *
 * ## 它做的事
 *
 * 把「驱动实际报告出来的东西」翻译成 [WearDeviceDetail]：
 * - **已验证能力** = 契约层发布的（`BoundHealthDevice.capabilities`，= 驱动复核后的结果）
 *   ∪ 驱动会话验证过的（华为 `0x0107` / `0x0108` 回过包、分钟块里真的有值）；
 * - **型号 / 固件 / 设备标识** = 驱动从设备**自述**里解析出来的值；
 * - **声称能力** = 厂商档案 / 官方位图 ⇒ **只用于「要不要提示点亮屏幕」**。
 *
 * ## ⚠ 为什么**厂商私有实现**只出现在这一层
 *
 * ⚠ 审查修复：STD-7-03 / SPC-7-12 ——
 *   `HuaweiDeviceInfoHub` 是 `:core:wearable` 里的**华为私有**桥（驱动写、界面读）。
 *   此前 **feature 层直接 import 它** ⇒ 违反 DEV §2.1（只有 `:core:data` 的 Impl 做跨模块编排）
 *   且**换厂商时该页恒为空**（违反 PRD §6.11「型号无关：接入层厂商中立」）。
 * ⇒ 现在它**只被本 Impl 引用**；对外暴露的是**厂商中立**的 [WearDeviceDetailRepository]。
 *
 * ## ⚠ 换厂商 / 没连上 ⇒ 字段就是 null（**不编造**）
 *
 * ⚠ 本实现目前只认识**华为**这一个「会自述型号 / 固件 / 序列号」的驱动
 *   ⇒ 换厂商（或还没连上）时，型号 / 固件 / 标识都是 **null**
 *   ⇒ 界面按「未读取到」显示（**绝不**显示一个猜出来的型号）。
 * ⇒ 新增厂商时：**在这里加一段映射**即可，**feature 侧一行都不用改**。
 */
class DriverReportedWearDeviceDetailRepository(
    health: HealthRepository,
    deviceInfoHub: HuaweiDeviceInfoHub,
    scope: CoroutineScope,
) : WearDeviceDetailRepository {

    override val detail: StateFlow<WearDeviceDetail> =
        combine(health.boundDevice, deviceInfoHub.state) { bound, state ->
            buildDetail(bound, state)
        }.stateIn(scope, SharingStarted.Eagerly, WearDeviceDetail())

    /**
     * 合并「登记」与「驱动自述」⇒ 一份 [WearDeviceDetail]。
     *
     * @param bound 当前登记的设备（**null** = 没有登记设备）。
     * @param state 驱动自述台上的当前内容。
     */
    private fun buildDetail(
        bound: BoundHealthDevice?,
        state: HuaweiDeviceInfoState,
    ): WearDeviceDetail {
        if (bound == null) return WearDeviceDetail()
        // ⚠ 驱动自述**只认这台设备** ⇒ 对不上就当没读到（**不显示上一台设备的型号**）。
        val sameDevice = state.deviceId == bound.deviceId
        val info = if (sameDevice) state.info else null
        return WearDeviceDetail(
            deviceId = bound.deviceId,
            modelName = info?.modelName,
            firmwareVersion = info?.softwareVersion,
            identifier = info?.identifier,
            // ⚠ 「已验证」= 契约层发布的 ∪ 驱动会话验证过的（**只放真的支持的能力**）。
            verifiedCapabilities = bound.capabilities +
                (if (sameDevice) state.verifiedCapabilities else emptySet()),
            // ⚠ 「声称支持」只用于提示点亮屏幕 ⇒ **不进「可用指标」列表**（绝不谎报能力）。
            claimedCapabilities = if (sameDevice) state.claimedCapabilities else emptySet(),
        )
    }
}
