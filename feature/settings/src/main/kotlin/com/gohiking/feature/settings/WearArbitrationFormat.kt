package com.gohiking.feature.settings

import com.gohiking.core.designsystem.component.wear.WearArbitrationDefaults
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.MetricClass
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

    /**
     * 掉线判定（滞回）的**可选档位**。
     *
     * ⚠ 审查修复：SPC-7-07 —— 档位表**归口**到设计系统的 [WearArbitrationDefaults]
     *   （UI 层不再自己写一份字面量 ⇒ DEV §1.1「禁止在 UI 里写字面量阈值」）。
     * ⚠ 与 PRD §6.11.3 缺省规则表对齐（10 / 30 / 60 / 120 秒 +「不判定」）
     *   ⇒ 规格外的「5 分钟档」**已去掉**（PRD 的 300 s 在「切换锁定」列，不是掉线判定列）。
     */
    val DEBOUNCE_OPTIONS: List<Long> = WearArbitrationDefaults.DEBOUNCE_OPTIONS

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
     * **逐行**显示用的策略文案（数据类 × 策略 ⇒ 文案）。
     *
     * ⚠⚠ **睡眠是唯一的特例**（所有者裁定 2026-11-20）：睡眠**不进数值仲裁**
     *   ⇒ 走**区间仲裁**（`domain.mergeSleepNights`：区间切片 + 逐片择优 ⇒ 多源可融合）
     *   ⇒ 睡眠那一行的策略字段是**历史占位**（`EXCLUSIVE` 没人读）。
     *   ⚠ **为什么不能显示「只用第一个来源」**：`EXCLUSIVE` 语义 = **只认一个源**
     *   ⇒ **会把第二个来源的睡眠整段丢掉** ⇒ 那正是睡眠**不能**走数值仲裁的原因
     *   ⇒ ⇒ 显示它会**误导用户**（听起来像睡眠只取一个源）。
     *
     * ⚠ **取值行只留「口径」**（「不在此设置」那层意思**移到下方说明行** ⇒ 那里是整句、有空间）
     *   ⇒ 且取值必须**短**（见 [SLEEP_VALUE_MAX_CHARS]）⇒ 否则窄屏会被截断。
     *
     * ⚠ **其余数据类（心率 / 血氧 / 步数 …）一字不改** ⇒ 仍走 [strategyLabelRes]。
     */
    fun strategyLabelRes(metric: MetricClass, strategy: ArbitrationStrategy): Int =
        if (metric == MetricClass.SLEEP) {
            CoreR.string.wear_arb_strategy_sleep_fixed
        } else {
            strategyLabelRes(strategy)
        }

    /**
     * 睡眠行取值文案的**字数上限**（中文）。
     *
     * ⚠ 取值行的右列只有约 **50% 宽** + `maxLines = 1` + `TextOverflow.Ellipsis`
     *   ⇒ 中文取值**超长会被截断**（「睡眠按时间段合并多来…」）⇒ ⇒ 12 字以内才装得下。
     *   ⇒ **钉死这个上限**，别再往后加字；「不在此设置」那层意思放**说明行**。
     */
    const val SLEEP_VALUE_MAX_CHARS: Int = 12

    /** 睡眠行取值文案**装不装得下**（≤ [SLEEP_VALUE_MAX_CHARS] 字 ⇒ 窄屏不会被截断）。 */
    fun sleepValueFits(text: String): Boolean = text.length <= SLEEP_VALUE_MAX_CHARS

    /**
     * **只读行下方**的说明文案（设备属性族 ⇒ 「为什么不能改」）。
     *
     * ⚠⚠ **睡眠是唯一的特例**：它属设备属性族，但睡眠恰恰**按时间段合并多来源**
     *   ⇒ 用设备属性族那条（「每台设备各显示各的，**不合并**，也不能改。」）会与上一行
     *     「按时间段合并」**自相矛盾**（同一屏上两句打架）⇒ ⇒ 睡眠**单独一条**说明。
     *   ⇒ 睡眠那条必须同时讲清：**按时间段合并多来源**（不走这里的数值仲裁）+
     *     **所以这里的选项对它没有意义、也改不了**。
     *
     * ⚠ **电量 / 设备信息继续用设备属性族那条**（对它们是**准确**的 ⇒ 一个字都不改）。
     */
    fun readOnlyNoteRes(metric: MetricClass): Int =
        if (metric == MetricClass.SLEEP) {
            CoreR.string.wear_arb_sleep_note
        } else {
            CoreR.string.wear_arb_device_property_note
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
     * ⚠ 审查修复：SPC-7-07 —— 档位表与文案映射**归口**到设计系统的
     *   [WearArbitrationDefaults.debounceLabelRes]（**一处口径**）。
     *
     * @return 该时长**正好落在某个档位上** ⇒ 对应资源 id；
     *   **不是档位**（持久化里被手改成别的值）⇒ **null** ⇒ 调用方改用「自定义」文案
     *   （⚠ 绝不硬凑成最接近的档位 —— 那是在替用户撒谎）。
     */
    fun debouncePresetRes(debounceMs: Long): Int? = WearArbitrationDefaults.debounceLabelRes(debounceMs)

    /**
     * 掉线判定时长 → 自定义文案里的秒数。
     *
     * ⚠ 「不判定」（[ArbitrationRule.NEVER_EXPIRES_MS]）**不是**秒数 ⇒ 返回 null。
     */
    fun debounceCustomSeconds(debounceMs: Long): Int? =
        WearArbitrationDefaults.debounceCustomSeconds(debounceMs)
}

/**
 * **睡眠阶段 → 图例文案资源**（⚠ 审查整改：**D-151**；⚠ **只用 core:resources 那一份**）。
 *
 * ⚠ 「睡眠中（深浅未分）」也有（⚠ 它在仲裁页**不参与排序**⇒ ⇒ 这里只作兜底）。
 */
fun sleepStageLabelRes(stage: SleepStage): Int = when (stage) {
    SleepStage.DEEP -> CoreR.string.health_sleep_stage_deep
    SleepStage.LIGHT -> CoreR.string.health_sleep_stage_light
    SleepStage.REM -> CoreR.string.health_sleep_stage_rem
    SleepStage.AWAKE -> CoreR.string.health_sleep_stage_awake
    SleepStage.ASLEEP -> CoreR.string.health_sleep_stage_asleep
}
