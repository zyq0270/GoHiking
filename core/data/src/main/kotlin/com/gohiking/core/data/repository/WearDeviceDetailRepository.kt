package com.gohiking.core.data.repository

import com.gohiking.core.wearable.domain.HealthCapability
import kotlinx.coroutines.flow.StateFlow

/**
 * **设备详情**（型号 / 固件 / 设备标识 / 能力）—— **厂商中立**的一层。
 *
 * ## 为什么要有这一层（审查修复：STD-7-03 / SPC-7-12）
 *
 * ⚠ 此前设备详情页的「型号 / 固件 / 设备标识 / 已验证能力」**只从华为专有的**
 *   `HuaweiDeviceInfoHub` 取 ⇒
 *   - **feature 层直接 import 厂商实现类**（违反 DEV §2.1「只有 `:core:data` 的 Impl 做跨模块编排」）；
 *   - **换厂商 / 戒指驱动时该页恒为空**（违反 PRD §6.11「型号无关：接入层厂商中立，
 *     App 侧只认**能力**，不认品牌」）。
 *
 * ⇒ 现在：**厂商私有实现留在 `:core:wearable` 的驱动包内**，
 *   由 `:core:data` 的 Impl 把它翻译成**这一份厂商中立的契约**，
 *   feature 只依赖本接口（**不认品牌**）。
 *
 * ## ⚠ 字段语义（**不编造**）
 *
 * ⚠ 每个字段都是「**驱动实际报告出来的**」：
 * - `modelName` / `firmwareVersion` / `identifier` = 设备**自述**的值（`null` = 没读到）；
 * - `verifiedCapabilities` = **我们真的从它取到了东西**的能力（**绝不谎报能力**，PRD 红线）；
 * - `claimedCapabilities` = 设备**声称/已知支持**的能力 ⇒ **只用于判断要不要提示点亮屏幕**，
 *   **不进「可用指标」列表**。
 *
 * ⚠ **厂商专属信息拿不到 ⇒ 就是 null**（界面显示「未读取到」/「不支持」）
 *   ⇒ **绝不**拿别的厂商的字段去凑，也**绝不**显示一个猜出来的型号。
 */
data class WearDeviceDetail(
    /** 这些详情属于哪台设备（**null** = 还没连过任何设备 / 没有登记设备）。 */
    val deviceId: String? = null,
    /** 型号（设备自述；null = 没读到）。 */
    val modelName: String? = null,
    /** 固件版本（设备自述；null = 没读到）。 */
    val firmwareVersion: String? = null,
    /** 设备标识（序列号优先；null = 没读到）。 */
    val identifier: String? = null,
    /** **已验证**的能力（真的取到了东西）。 */
    val verifiedCapabilities: Set<HealthCapability> = emptySet(),
    /** 设备**声称**支持的能力（⚠ **只用于「要不要提示点亮屏幕」**）。 */
    val claimedCapabilities: Set<HealthCapability> = emptySet(),
)

/**
 * **设备详情**的契约（feature 只依赖本接口 —— DEV §2.1）。
 *
 * ⚠ **可空实现**：拿不到（老版本 App / Hilt 没装好）⇒ 调用方按「未读取到」显示，**不崩**。
 */
interface WearDeviceDetailRepository {

    /** 当前设备详情（**厂商中立**）。 */
    val detail: StateFlow<WearDeviceDetail>
}
