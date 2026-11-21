package com.gohiking.feature.settings

import androidx.annotation.StringRes
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.DeviceReason
import com.gohiking.core.wearable.domain.ScannedEndpoint
import com.gohiking.core.wearable.driver.bt.VendorUnbindGuides
import java.util.UUID

/**
 * **「扫描附近设备」这条产品路径**的纯逻辑（PRD `F-WEAR-66` / DEV-DESIGN `D-142`）。
 *
 * ## 为什么要这条路径（背景）
 *
 * 真机实测：这款 LuckRing 戒指**无法被系统蓝牙配对** ⇒ ⇒ 而设备列表**只读**
 * `adapter.bondedDevices` ⇒ ⇒ **永远看不到它** ⇒ ⇒ 必须有**第二条发现来源**：
 * **用户主动发起的 BLE 扫描**。
 *
 * ## 这里放什么
 *
 * - **分档**（[wearSignalTierOf]）：RSSI → 强 / 中 / 弱；
 * - **映射**（[toScannedNearbyDevice]）：扫描端点 → 界面行模型（⚠ **丢掉广播名**）；
 * - **状态机**（[WearScanState]）：扫描这一侧的子态；
 * - **互斥判定**（[scanActionEnabled] / [connectionBusy]）：扫描与连接**同一时刻只做一件**。
 *
 * ⚠ 本文件**只放判断与映射**，不碰 Compose ⇒ 可 JVM 单测。
 * ⚠ 文案一律在 `core/resources`（**不改**那一份）⇒ 这里只给**资源 id**。
 */

/**
 * **信号强度档位**（⚠ 只做**相对强弱**比较 ⇒ **不显示精确 dBm、不落库、不导出**）。
 *
 * ⚠ 为什么要分档而不是直接给数字：
 * - 精确 dBm **各家手机天线增益不同** ⇒ 同一个数字在不同机器上含义不同 ⇒ 给了也是**假精确**；
 * - 档位**能指导行动**（「弱」⇒ 走近一点、「强」⇒ 就近连）⇒ 比数字有用。
 */
enum class WearSignalTier {
    /** 信号强。 */
    STRONG,

    /** 信号中。 */
    MEDIUM,

    /** 信号弱。 */
    WEAK,
}

/**
 * **RSSI → 信号强度档位**。
 *
 * ## 阈值与理由
 *
 * | 档位 | 阈值（dBm） | 为什么这么切 |
 * |---|---|---|
 * | [WearSignalTier.STRONG] | `rssi >= -60` | 约等于「一臂之内、中间没隔墙」⇒ GATT 握手几乎必成 |
 * | [WearSignalTier.MEDIUM] | `-75 <= rssi < -60` | 半个房间 / 一面薄墙 ⇒ 多数时候能连上，偶发超时 |
 * | [WearSignalTier.WEAK] | `rssi < -75` | 已经偏远 ⇒ 多半连不稳 ⇒ 告诉用户「靠近一点」比给个数字有用 |
 *
 * ⚠ 阈值取整（-60 / -75）⇒ 既好口头描述（「大概一臂之内」），也便于将来按真机数据微调。
 * ⚠ **不是**行业硬门槛（各家天线不同）⇒ 只用于给用户一个**相对感受**。
 *
 * @param rssi 扫描回报的信号强度（dBm；⚠ 越接近 0 越强）。
 * @return 信号强度档位。
 */
internal fun wearSignalTierOf(rssi: Int): WearSignalTier = when {
    rssi >= STRONG_RSSI_THRESHOLD -> WearSignalTier.STRONG
    rssi >= MEDIUM_RSSI_THRESHOLD -> WearSignalTier.MEDIUM
    else -> WearSignalTier.WEAK
}

/**
 * **扫到的一台设备**（界面行模型）。
 *
 * ⚠ **只放界面要显示的东西 + 连接要用的地址** ⇒ ⚠ **广播名不在这里**。
 *
 * @property address 蓝牙地址（⚠ **只用来发起连接** ⇒ 界面**绝不显示**它，
 *   尤其**绝不显示尾号** —— 地址属设备标识，只留本机）。
 * @property vendorId 产出这条结果的驱动标识（界面据此挑**固定型号名**）。
 * @property signal 信号强度档位（⚠ 只做相对强弱比较）。
 */
data class ScannedNearbyDevice(
    val address: String,
    val vendorId: String,
    val signal: WearSignalTier,
)

/**
 * **扫描端点 → 界面行模型**。
 *
 * ⚠⚠ **广播名在这一步被丢掉**（`ScannedEndpoint.name`）：它**每次扫描都可能变**
 * （真机两次扫描分别是 `XMCTD_06FF` 与 `U-AC3E30`）⇒ 显示它等于**骗用户**
 * （用户会以为换了一台设备）⇒ ⇒ 界面只显示**固定型号名** + **信号强度**。
 *
 * @param endpoint 扫描端点。
 * @return 界面行模型（**不含广播名、不含地址的展示**）。
 */
internal fun toScannedNearbyDevice(endpoint: ScannedEndpoint): ScannedNearbyDevice =
    ScannedNearbyDevice(
        address = endpoint.address,
        vendorId = endpoint.vendorId,
        signal = wearSignalTierOf(endpoint.rssi),
    )

/**
 * 扫到的设备显示的**固定型号名**（资源 id；界面用 `stringResource` 取文案）。
 *
 * ## ⚠ 为什么**不能**用广播名
 *
 * 广播名**每次扫描都可能变**（见 [toScannedNearbyDevice]）⇒ 显示它等于骗用户。
 *
 * ## 复用既有的一份「厂商 → 显示名」
 *
 * `core/wearable` 的 [VendorUnbindGuides] 已经把**驱动标识**映射成**厂商键**
 * ⇒ 而本 App 里**唯一一份**「厂商 → 显示名」的文案是 `wear_unbind_vendor_*`
 * ⇒ ⇒ **复用它** ⇒ **不新增文案键**（中英两份已对齐 846 键 ⇒ 不动 `core/resources`）。
 *
 * ⚠ **厂商细节留在 UI 层** ⇒ 不泄进 `:core:wearable` 的通用层。
 *
 * @param vendorId 驱动标识（扫到的端点由注册表盖上 ⇒ 恒非空）。
 * @return 型号名的文案资源 id。
 */
@StringRes
internal fun scannedModelNameRes(vendorId: String): Int =
    when (VendorUnbindGuides.vendorKeyOf(vendorId, null)) {
        VendorUnbindGuides.KEY_LUCKRING -> CoreR.string.wear_unbind_vendor_luckring
        VendorUnbindGuides.KEY_HUAWEI -> CoreR.string.wear_unbind_vendor_huawei
        else -> CoreR.string.wear_unbind_vendor_generic
    }

/**
 * 扫到的设备的**本地稳定 id**（⚠ 只在本机用；⚠ **不含明文 MAC**）。
 *
 * ⚠ **与 `HealthDriverRegistry.stableDeviceId` 同一口径**
 *   （`UUID.nameUUIDFromBytes("bt:$address")`）—— 注册表那一份是 private
 *   ⇒ 这里复刻同一行 ⇒ ⇒ **同一台设备在「已配对列表」与「附近列表」里是同一个 id**
 *   （否则绑定登记与列表对不上）。
 * ⚠ 复刻的代价：注册表改了口径，这里要跟着改 ⇒ [WearNearbyScanTest] 钉住了当前取值。
 *
 * @param address 蓝牙地址。
 * @return 本地稳定 id（UUID 串）。
 */
internal fun scannedDeviceId(address: String): String =
    UUID.nameUUIDFromBytes("bt:$address".toByteArray(Charsets.UTF_8)).toString()

/**
 * **扫描状态机**（PRD `F-WEAR-66` ① ② ③）。
 *
 * | 状态 | 含义 | 界面 |
 * |---|---|---|
 * | [Idle] | 没扫过 / 上一轮已结束 | 「扫描附近设备」按钮可点 |
 * | [Scanning] | 正在扫（12 秒） | 按钮禁用 + 「正在扫描…」 |
 * | [Results] | 扫到了 | **单独一区**列出（⚠ **不自动选**） |
 * | [Empty] | 没扫到 | 「附近没扫到设备…」 |
 * | [Failed] | 扫描失败（带**原因**） | 「扫描失败：<原因>」 |
 * | [PermissionMissing] | 权限被拒 | 按钮**置灰** + 说明为什么（⚠ **降级不阻断**） |
 *
 * ⚠ **每次扫描结果整体替换上一次**（[Results] 里只有**这一轮**的结果 ⇒ 不累积重复行）。
 * ⚠ **不自动选中任何一台**（[Results] 里每一台都由用户自己点）。
 */
sealed interface WearScanState {

    /** 还没扫（初始态）或上一轮已结束。 */
    data object Idle : WearScanState

    /** 正在扫（⚠ 12 秒；⚠ 期间不接受连接请求）。 */
    data object Scanning : WearScanState

    /**
     * 扫到了（**这一轮**的结果 ⇒ 整体替换上一次）。
     *
     * @property devices 扫到的设备（⚠ 按信号强度降序；⚠ **不自动选中任何一台**）。
     */
    data class Results(val devices: List<ScannedNearbyDevice>) : WearScanState

    /** 没扫到（⚠ 空结果**不是**失败 —— 可能是没唤醒 / 离太远）。 */
    data object Empty : WearScanState

    /**
     * 扫描失败。
     *
     * @property reason 失败原因（界面按 `wear_reason_*` 映射短句，⚠ 文案在 UI 层）。
     */
    data class Failed(val reason: DeviceReason) : WearScanState

    /** 「附近设备」权限被拒（⚠ **降级不阻断** ⇒ 已配对设备照常用）。 */
    data object PermissionMissing : WearScanState
}

/**
 * 「扫描附近设备」按钮此刻**能不能点**。
 *
 * ⚠ **三条规则**（PRD `F-WEAR-66` ① ③）：
 * 1. 正在扫描 ⇒ 不可点（同一时刻只跑一轮扫描）；
 * 2. **连接进行中 ⇒ 不可点**（扫描与连接**互斥** ⇒ 同一时刻只做一件射频动作）；
 * 3. 权限被拒 ⇒ 不可点（**降级不阻断** ⇒ 已配对设备照常用）。
 *
 * @param state 扫描状态。
 * @param connectionState 当前连接状态。
 * @return 按钮可点 = `true`。
 */
internal fun scanActionEnabled(state: WearScanState, connectionState: DeviceConnectionState): Boolean =
    when (state) {
        WearScanState.Scanning -> false
        WearScanState.PermissionMissing -> false
        else -> !connectionBusy(connectionState)
    }

/**
 * 连接进行中？（⚠ 扫描与连接**互斥** ⇒ 连接进行中**不接受扫描请求**）。
 *
 * ⚠ `RECONNECTING` 也算「进行中」—— 断链后的退避重连**每一轮都在真的连**
 * ⇒ 那期间扫描与重连抢同一条射频 ⇒ 与其让扫描**静默返回空**（用户看到「没扫到」= 假陈述），
 * 不如把扫描按钮置灰。
 *
 * @param state 当前连接状态。
 * @return 正在连接 = `true`。
 */
internal fun connectionBusy(state: DeviceConnectionState): Boolean = when (state) {
    DeviceConnectionState.DISCOVERING,
    DeviceConnectionState.CONNECTING,
    DeviceConnectionState.SYNCING_CLOCK,
    DeviceConnectionState.RECONNECTING,
    -> true

    DeviceConnectionState.READY,
    DeviceConnectionState.IDLE,
    DeviceConnectionState.UNAVAILABLE,
    -> false
}

/** 「强」的门槛（dBm）。 */
private const val STRONG_RSSI_THRESHOLD: Int = -60

/** 「中」的门槛（dBm；低于它就是「弱」）。 */
private const val MEDIUM_RSSI_THRESHOLD: Int = -75
