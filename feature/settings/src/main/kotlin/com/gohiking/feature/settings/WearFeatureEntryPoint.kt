package com.gohiking.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.WearDeviceDetailRepository
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.driver.HealthDriverRegistry
import com.gohiking.core.wearable.driver.bt.BluetoothLinkTracker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 设置页取健康设备契约的入口（DEV §2.1：**feature 只依赖 Repository 接口**）。
 *
 * `app/` 是别人的写域 ⇒ 健康设备契约由本模块自己用 `@EntryPoint` 取**接口**，
 * 取不到时返回 null（调用方优雅降级：隐藏「健康设备」入口，其余设置照常）。
 *
 * ⚠ 审查修复：STD-7-03 —— 此前这里还暴露了**华为专有**的 `HuaweiDeviceInfoHub`
 *   ⇒ feature 层直接依赖了**厂商私有实现**（违反 DEV §2.1）⇒ 现在只暴露**厂商中立**的
 *   [WearDeviceDetailRepository]（实现留在 `:core:data`）。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WearFeatureEntryPoint {
    fun healthRepository(): HealthRepository
    fun settingsRepository(): SettingsRepository

    /**
     * **系统蓝牙链路状态跟踪器**（设备列表分「已连接 / 离线」用）。
     *
     * ⚠ 它是**系统事实层**（`:core:wearable` 的 `driver/bt/`，**厂商中立**），不是业务契约 ——
     * 但放在同一入口里取，界面侧就只有一个取契约的地方。
     */
    fun bluetoothLinkTracker(): BluetoothLinkTracker

    /**
     * **设备详情**（型号 / 固件版本 / 设备标识 / 已验证与声称的能力）—— **厂商中立**。
     *
     * ⚠ **为什么不再是华为专有的实现类**（审查修复：STD-7-03 / SPC-7-12）：
     *   - 厂商私有实现**不得**被 feature 直接依赖（DEV §2.1）；
     *   - 且设备详情页必须**型号无关**（PRD §6.11「接入层厂商中立…App 侧只认能力，不认品牌」）
     *     ⇒ 换厂商 / 戒指驱动时该页不能恒为空。
     *
     * ⚠ **拿不到就显示「未读取到」**（**不编造**型号 / 固件 / 标识）。
     */
    fun wearDeviceDetailRepository(): WearDeviceDetailRepository

    /**
     * **厂商驱动注册表**（`core:wearable` 的编排层，**厂商中立**）。
     *
     * ⚠ 界面用它做两件事（PRD `F-WEAR-66` / DEV-DESIGN `D-142`）：
     * 1. **扫描发现**（`discoverScanned`）—— 第二条发现来源（用户主动发起）；
     * 2. **作废连接失败负缓存**（`invalidateFailure`）—— 用户主动重试时必须先作废。
     *
     * ⚠ **不是**厂商私有实现（与 [bluetoothLinkTracker] 同一层）⇒ 不违反 DEV §2.1。
     */
    fun healthDriverRegistry(): HealthDriverRegistry
}

/** 设置页要用的契约。 */
internal data class WearFeature(
    val health: HealthRepository,
    val settings: SettingsRepository,
    val linkTracker: BluetoothLinkTracker,
    /** 设备详情（**可空** = 拿不到 ⇒ 界面按「未读取到」显示）。 */
    val deviceDetail: WearDeviceDetailRepository?,
    /** 驱动注册表（**可空** = 拿不到 ⇒ 「扫描附近设备」这条入口降级）。 */
    val driverRegistry: HealthDriverRegistry?,
)

/** 取健康设备契约；Hilt 不可用时返回 null。 */
@Composable
internal fun rememberWearFeature(): WearFeature? {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val ep = EntryPointAccessors.fromApplication(
                context.applicationContext,
                WearFeatureEntryPoint::class.java,
            )
            WearFeature(
                health = ep.healthRepository(),
                settings = ep.settingsRepository(),
                linkTracker = ep.bluetoothLinkTracker(),
                deviceDetail = runCatching { ep.wearDeviceDetailRepository() }.getOrNull(),
                driverRegistry = runCatching { ep.healthDriverRegistry() }.getOrNull(),
            )
        }.getOrNull()
    }
}
