package com.gohiking.feature.settings

import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.SourcePreference

/**
 * 「数据仲裁」页的**纯逻辑层**：枚举 → 文案资源 id、掉线判定的档位表。
 *
 * 抽出来是为了能被 JVM 单测直接加载（不碰 Compose / Context）——
 * 「缺省值落进哪一档」「自定义值怎么显示」这些**容易写错**的地方由测试钉死。
 *
 * ⚠ **口径只在仲裁层有一份**（`core:wearable` 的枚举）⇒ 这里**只补「界面怎么显示」**，
 *   不另写一份策略 / 优先级清单（D-37）。
 */
object WearArbitrationFormat {

    /** 一秒（毫秒）。 */
    private const val SECOND: Long = 1_000L

    /**
     * 掉线判定（滞回）的**可选档位**。
     *
     * ⚠ 覆盖了缺省规则表里的**全部**取值（10 / 30 / 60 / 120 秒）+「不判定」，
     *   另外给 5 分钟一档 ⇒ 常见的调整都在一屏之内，不用手填毫秒。
     */
    val DEBOUNCE_OPTIONS: List<Long> = listOf(
        10 * SECOND,
        30 * SECOND,
        60 * SECOND,
        120 * SECOND,
        300 * SECOND,
        ArbitrationRule.NEVER_EXPIRES_MS,
    )

    /** 仲裁策略 → 文案。 */
    fun strategyLabelRes(strategy: ArbitrationStrategy): Int = when (strategy) {
        ArbitrationStrategy.FALLBACK -> CoreR.string.wear_arb_strategy_fallback
        ArbitrationStrategy.MEDIAN_FUSE -> CoreR.string.wear_arb_strategy_median_fuse
        ArbitrationStrategy.MAX_FUSE -> CoreR.string.wear_arb_strategy_max_fuse
        ArbitrationStrategy.MIN_FUSE -> CoreR.string.wear_arb_strategy_min_fuse
        ArbitrationStrategy.EXCLUSIVE -> CoreR.string.wear_arb_strategy_exclusive
        ArbitrationStrategy.PER_DEVICE -> CoreR.string.wear_arb_strategy_per_device
    }

    /**
     * 融合策略的**说明文案**（非融合策略 ⇒ **null** ⇒ 界面**不显示**那一行）。
     *
     * ⚠ 选了「取中位数 / 取最大值 / 取最小值」都要**说清楚它到底怎么合并**
     *   （尤其「取最大」是为了对付「某个源不报数 / 报 0」—— 用户得知道为什么会出现这个档）。
     */
    fun strategyNoteRes(strategy: ArbitrationStrategy): Int? = when (strategy) {
        ArbitrationStrategy.MEDIAN_FUSE -> CoreR.string.wear_arb_strategy_median_note
        ArbitrationStrategy.MAX_FUSE -> CoreR.string.wear_arb_strategy_max_note
        ArbitrationStrategy.MIN_FUSE -> CoreR.string.wear_arb_strategy_min_note
        ArbitrationStrategy.FALLBACK,
        ArbitrationStrategy.EXCLUSIVE,
        ArbitrationStrategy.PER_DEVICE,
        -> null
    }

    /** 来源优先级（类别偏好）→ 文案。 */
    fun preferenceLabelRes(preference: SourcePreference): Int = when (preference) {
        SourcePreference.WEARABLE_ONLY -> CoreR.string.wear_arb_preference_wearable_only
        SourcePreference.WEARABLE_FIRST -> CoreR.string.wear_arb_preference_wearable_first
        SourcePreference.PHONE_FIRST -> CoreR.string.wear_arb_preference_phone_first
        SourcePreference.NONE -> CoreR.string.wear_arb_preference_none
    }

    /** 输出颗粒度 → 文案（⚠ **只有两档**：1 分钟 / 30 分钟，`F-WEAR-43`）。 */
    fun granularityLabelRes(granularity: Granularity): Int = when (granularity) {
        Granularity.ONE_MINUTE -> CoreR.string.wear_arb_granularity_one_minute
        Granularity.THIRTY_MINUTES -> CoreR.string.wear_arb_granularity_thirty_minutes
    }

    /**
     * 掉线判定时长 → 档位文案。
     *
     * @return 该时长**正好落在某个档位上** ⇒ 对应资源 id；
     *   **不是档位**（持久化里被手改成别的值）⇒ **null** ⇒ 调用方改用「自定义」文案
     *   （⚠ 绝不硬凑成最接近的档位 —— 那是在替用户撒谎）。
     */
    fun debouncePresetRes(debounceMs: Long): Int? = when (debounceMs) {
        10 * SECOND -> CoreR.string.wear_arb_debounce_10s
        30 * SECOND -> CoreR.string.wear_arb_debounce_30s
        60 * SECOND -> CoreR.string.wear_arb_debounce_1m
        120 * SECOND -> CoreR.string.wear_arb_debounce_2m
        300 * SECOND -> CoreR.string.wear_arb_debounce_5m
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
