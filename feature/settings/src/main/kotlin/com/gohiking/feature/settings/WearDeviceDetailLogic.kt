package com.gohiking.feature.settings

import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample

/**
 * **设备详情页的「纯逻辑」**（不碰 Compose ⇒ 可 JVM 单测）。
 *
 * ⚠ 这里只放**判断**，不碰文案（文案在 `core:resources`）。
 */

/**
 * **这台设备「可用指标」的最终口径**。
 *
 * ## ⚠ 三个来源**取并集**（缺一个都不行）
 *
 * | 来源 | 是什么 | 为什么要有 |
 * |---|---|---|
 * | [declared] | 契约层发布的（`BoundHealthDevice.capabilities`） | 驱动复核后的权威结果 |
 * | [verified] | 驱动**会话**里验证过的（`0x0107` / `0x0108` 回过包、分钟块里真的有值） | 契约层那条路**首次连接时会把能力清空** ⇒ 界面会空 ⇒ 这条是兜底 |
 * | [observed] | 界面**这次会话真收到过样本**的能力 | 最后的兜底：**我们真的读到过** ⇒ 一定支持 |
 *
 * ⚠ **只放「真的支持」的** ⇒ 绝不谎报能力（PRD 红线）。
 * ⚠ 排序按枚举声明顺序（稳定 ⇒ 界面不会每次重组都换顺序）。
 *
 * @param declared 契约层发布的能力。
 * @param verified 驱动会话验证过的能力。
 * @param observed 这次会话真收到过样本的能力。
 * @return 可用指标（**空集 = 还不知道**，**不等于**「这台设备没有指标」）。
 */
internal fun resolveAvailableCapabilities(
    declared: Set<HealthCapability>,
    verified: Set<HealthCapability>,
    observed: Set<HealthCapability>,
): List<HealthCapability> {
    val merged = declared + verified + observed
    if (merged.isEmpty()) return emptyList()
    return HealthCapability.entries.filter { it != HealthCapability.UNKNOWN && it in merged }
}

/**
 * **要不要提示「请点亮手表屏幕」？**
 *
 * ## ⚠ 四个条件**同时**成立才提示（少一个都不提示 ⇒ 不制造噪音）
 *
 * 1. 连接状态 = **已连接** —— 没连上就没有「息屏」这回事；
 * 2. 实时值**一个都没有**（心率 / 血氧 / 电量都是空）；
 * 3. 会话内**一条样本都没有**；
 * 4. 这台设备**有健康指标** —— 「已验证的」或「设备声称支持的」任一非空即可。
 *
 * ## ⚠ 第 4 条为什么不能只看「已验证的」
 *
 * **表息屏 ⇒ 业务命令一律不回包**（但握手仍然通）⇒
 * 「已验证的」在这种情况下**必然是空的** ⇒ 只看它 ⇒ **提示条永远不会出现**
 * （2026-11-19 真机验收：提示条没出来，就是这个原因）。
 *
 * ⇒ 第 4 条改成「**已验证的 ∪ 设备声称支持的**」：
 * 「设备声称支持的」来自官方能力位图（`0x0103`）与厂商档案 ⇒ **表息屏时也确定**。
 *
 * @param connection 连接状态。
 * @param snapshot 实时指标快照。
 * @param history 会话内收到的样本（按能力分组）。
 * @param capabilities 已验证 / 已观察到的可用指标。
 * @param claimed 设备**声称支持**的指标（官方位图 / 厂商档案）。
 * @return 该提示是否该出现。
 */
internal fun wakeUpHintNeeded(
    connection: HealthConnection,
    snapshot: HealthSnapshot,
    history: Map<HealthCapability, List<HealthSample>>,
    capabilities: List<HealthCapability>,
    claimed: Set<HealthCapability>,
): Boolean {
    // ⚠ 可信号由领域层给（唯一出处）
    if (!connection.state.dataTrustworthy) return false
    if (snapshot.heartRateBpm != null) return false
    if (snapshot.spo2Percent != null) return false
    if (snapshot.batteryPercent != null) return false
    if (history.isNotEmpty()) return false
    return capabilities.isNotEmpty() || claimed.isNotEmpty()
}
