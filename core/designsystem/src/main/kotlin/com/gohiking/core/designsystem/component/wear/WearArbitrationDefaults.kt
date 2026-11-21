package com.gohiking.core.designsystem.component.wear

import androidx.annotation.StringRes
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.MetricClass

/**
 * **仲裁设置的缺省档位**（PRD §6.11.3「缺省规则」表）。
 *
 * ## ⚠ 为什么档位要归口到这里（审查修复：SPC-7-07）
 *
 * ⚠ 此前 UI 层（`feature:settings` 的 `WearArbitrationFormat`）**自己写了一份**掉线判定的
 *   档位字面量 `10 / 30 / 60 / 120 / 300` 秒 ⇒
 *   - 违反 DEV §1.1「常量…**禁止在 UI 里写字面量阈值**」；
 *   - 且 `300` 秒档是**规格外新增**（PRD §6.11.3 缺省规则表的「掉线判定」列只有 10 / 30 / 60 / 120）。
 *
 * ⇒ 现在档位表只有**这一份**，且**与 PRD 缺省表对齐**（去掉了规格外的 5 分钟档）。
 *
 * ⚠ **为什么去掉 5 分钟档**：PRD 缺省表里的 `300 s` 出现在「**切换锁定**」列（`minHoldMs`），
 *   **不是**「掉线判定」列 ⇒ 把它当掉线判定档位是**规格外新增**。
 *   ⇒ 已列入「需所有者裁定」清单（见交付说明）—— 若所有者要保留，加回本文件即可（**一处**）。
 */
object WearArbitrationDefaults {

    /** 一秒（毫秒）。 */
    private const val SECOND: Long = 1_000L

    /**
     * 掉线判定（滞回）的**可选档位**。
     *
     * ⚠ = PRD §6.11.3 缺省规则表「掉线判定」列出现过的**全部**取值（10 / 30 / 60 / 120 秒）
     *   +「不判定」（[ArbitrationRule.NEVER_EXPIRES_MS]）。
     *
     * ⚠ **必须覆盖缺省规则表的每一个取值** ⇒ 否则界面会把缺省值显示成「自定义」
     *   （用户以为自己改过，其实没改）。
     */
    val DEBOUNCE_OPTIONS: List<Long> = listOf(
        10 * SECOND,
        30 * SECOND,
        60 * SECOND,
        120 * SECOND,
        ArbitrationRule.NEVER_EXPIRES_MS,
    )

    /**
     * 掉线判定时长 → 档位文案。
     *
     * @return 该时长**正好落在某个档位上** ⇒ 对应资源 id；
     *   **不是档位**（持久化里被手改成别的值）⇒ **null** ⇒ 调用方改用「自定义」文案
     *   （⚠ 绝不硬凑成最接近的档位 —— 那是在替用户撒谎）。
     */
    @StringRes
    fun debounceLabelRes(debounceMs: Long): Int? = when (debounceMs) {
        10 * SECOND -> CoreR.string.wear_arb_debounce_10s
        30 * SECOND -> CoreR.string.wear_arb_debounce_30s
        60 * SECOND -> CoreR.string.wear_arb_debounce_1m
        120 * SECOND -> CoreR.string.wear_arb_debounce_2m
        ArbitrationRule.NEVER_EXPIRES_MS -> CoreR.string.wear_arb_debounce_never
        else -> null
    }

    /**
     * 掉线判定时长 → 自定义文案里的秒数。
     *
     * ⚠ 「不判定」（[ArbitrationRule.NEVER_EXPIRES_MS]）**不是**秒数 ⇒ 返回 null。
     */
    fun debounceCustomSeconds(debounceMs: Long): Int? =
        if (debounceMs <= 0L || debounceMs == ArbitrationRule.NEVER_EXPIRES_MS) {
            null
        } else {
            (debounceMs / SECOND).toInt()
        }
}

/**
 * **进「数据仲裁」子页的指标**（**不含睡眠**）。
 *
 * ## ⚠ 为什么睡眠不列（审查修复：SPC-7-08）
 *
 * ⚠ PRD §6.11.3（v1.68 订正）：睡眠「**压根不进仲裁引擎**」⇒ ⇒ 「数据仲裁」子页也**不列**睡眠条目。
 * ⇒ 此前仲裁页遍历 `MetricClass.entries` ⇒ **列出了睡眠** ⇒ 与规格不符。
 *
 * ⚠ **规格自相矛盾（需所有者裁定）**：PRD v1.68 的**修订记录**另有一句「睡眠**只读**
 *   （不提供编辑项）」⇒ 与正文「**不列**」冲突。
 * ⇒ 本实现按**正文**执行（**不列**）；若所有者裁定为「只读」，改本文件一处即可。
 *
 * ⚠ 其余指标**一项不少**（PRD `F-WEAR-39` ①「按数据类逐行列出」）。
 */
val ARBITRATION_METRICS: List<MetricClass> = MetricClass.entries.filter { it != MetricClass.SLEEP }
