package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID

/**
 * 一条样本的**来源标签**（落库 / 导出用的两列；PRD F-WEAR-25）。
 *
 * @property sourceId **稳定**来源标识：= [DataSourceId] 的 wire 串
 *   （`KIND|vendorId|deviceId|channel`）。**不含 MAC / 序列号** ⇒ 不违反 F-WEAR-18。
 *   无来源时为 [UNKNOWN_SOURCE_ID]（**非空**）。
 * @property sourceName **显示名快照**（可空）：写样本那一刻的显示名
 *   （"HUAWEI WATCH GT 3 Pro" / "本机气压计"）。
 *   必须是快照而不是「回头去查设备登记」—— 解绑 / 改名**不影响已写入的样本**（F-WEAR-19）。
 */
data class SampleSource(
    val sourceId: String,
    val sourceName: String?,
)

/**
 * [DataSourceRef] → 落库 / 导出用的**来源两列**（PRD F-WEAR-25）。
 *
 * 规则：
 * - `sourceId` = [DataSourceRef.id] 的 wire 串（**稳定**：只由 kind + vendorId + deviceId + channel
 *   决定，**不含 MAC / 序列号** ⇒ 不违反 F-WEAR-18）；与显示名、设备自述名无关 ⇒ 改名不影响分组；
 * - `sourceName` = [DataSourceRef.displayName] 的**快照**（空串归一成 null）；
 * - **无来源**（`null` 源，或源本身拿不到）⇒ `sourceId = "unknown"`、`sourceName = null`
 *   —— **绝不写空串**（空串会被误当成「某个匿名来源」），也绝不编一个设备名。
 *
 * ⚠ 接收者刻意声明为**可空**（`DataSourceRef?`）：仲裁层允许「没有可用值」的输出
 * （[ArbitratedValue.value] 为 null 时仍保留最后一次成功的源；连那个都没有时就是 null），
 * 调用方不必先判空再调。
 */
fun DataSourceRef?.toSampleSource(): SampleSource = when {
    this == null -> SampleSource(sourceId = UNKNOWN_SOURCE_ID, sourceName = null)
    else -> SampleSource(
        sourceId = id.wire,
        sourceName = displayName.takeIf { it.isNotBlank() },
    )
}
