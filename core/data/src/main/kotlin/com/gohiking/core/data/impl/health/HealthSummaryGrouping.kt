package com.gohiking.core.data.impl.health

import com.gohiking.core.data.repository.HealthSourceStat
import com.gohiking.core.data.repository.HealthSummaryBySource
import com.gohiking.core.database.entity.HealthSourceSummaryRow
import com.gohiking.core.wearable.domain.HealthCapability

/**
 * DAO 行 → **按来源分组**的摘要（PRD F-WEAR-25）。
 *
 * ## 为什么不混算
 *
 * 分组键在 **SQL 侧**就已经是 `capability + sourceId`（见 `HealthSampleDao.summaryBySource`）
 * ⇒ 同一个量有两个来源时，**两行**（两个组）⇒ 本函数只做「按能力归拢 + 排序」，
 *   **绝不**把两个来源的 avg 合成一个（那个平均值用户从没测过 ⇒ 是伪数据）。
 *
 * ## 排序
 *
 * - 能力：按枚举声明顺序（= PRD 指标全集的顺序）；
 * - 来源：按 `sourceId` 字典序（稳定 ⇒ 同样的数据每次渲染顺序一样）。
 *
 * 纯逻辑（不依赖 Android / Room）⇒ 可 JVM 单测。
 */
fun List<HealthSourceSummaryRow>.toHealthSummaryBySource(): List<HealthSummaryBySource> =
    groupBy { HealthCapability.fromWire(it.capability) }
        .map { (capability, rows) ->
            HealthSummaryBySource(
                capability = capability,
                sources = rows.map { row ->
                    HealthSourceStat(
                        sourceId = row.sourceId,
                        sourceName = row.sourceName,
                        average = row.avg,
                        max = row.max,
                        min = row.min,
                        count = row.cnt,
                        lastAtMs = row.lastAtMs,
                    )
                }.sortedBy { it.sourceId },
            )
        }
        .sortedBy { it.capability.ordinal }
