package com.gohiking.feature.health

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.SleepStageCoverage

/**
 * **睡眠的「图」**（= 指标行下面挂的那一张；⚠ **不是独立区块**）。
 *
 * ## ⭐ 它在健康页上的位置（口径纠正 2026-11-20）
 *
 * ```
 * 睡眠                      8 小时 49 分钟      ← 指标行（⚠ 与其它指标**同一个行组件**）
 * ▁▂▃ 阶段时间轴（阶梯块）                     ← 本组件
 * 7/27                              7/28
 * 入睡 23:44                       醒来 08:56
 * 部分时段未提供阶段                             ← ⚠ 数据层面的说明（没有就整行不出现）
 * ● 深睡 ● 浅睡 ● 快速眼动（不可得） ● 清醒      ← 阶段图例（⚠ **恒列四档**）
 * 阶段为本机自算                                 ← ⚠ 来源层面的说明（避免误认成官方数据）
 * ```
 *
 * ⇒ ⇒ **一行指标 + 下面挂图** ⇒ **与心率 / 步数完全同构**
 * ⇒ ⇒ **没有独立页、没有日期切换、没有大字区块**（⚠ 参考图**只要它的图**）。
 *
 * ## ⚠⚠ 三种形态（**由数据决定**，不是三套组件）
 *
 * | 数据 | 形态 |
 * |---|---|
 * | **有分段 + 有阶段** | 彩色阶梯块 + **四档图例（不可得的那档置灰）** + 「阶段为本机自算」 |
 * | **有分段 + 没有阶段** | **一条中性色的实心带** + 一句「**未提供阶段**」（⚠ 不列阶段图例） |
 * | **没有分段** | **空态占位**（一句说明，⚠ **不画空图框**；⚠ 槽位高度照旧 ⇒ 布局不跳） |
 *
 * ⚠⚠ **「没有阶段」是常态**（华为表侧阶段判定在闭源 `libCPC.so` 里 ⇒ 我们只拿到区间）
 * ⇒ ⇒ **不许把「无阶段」伪装成「有阶段」** ⇒ ⇒ 三种形态各自**一眼可辨**。
 *
 * ## ⚠⚠ **图例恒列四档，「不可得」的那一档置灰**（⚠ 2026-11-21「按来源能力显示」）
 *
 * - ⚠⚠ **睡眠阶段是标准数据类别** ⇒ 图例**恒列四档**（⚠ 一个都不删）；
 * - ⚠ **判据 = 能力 + 数据（⚠ 数据优先）**：
 *   `灰 = 四档 − ( 可产并集 ∪ 这一晚实际有的阶段 )`
 *   ⇒ ⇒ 当前来源**产不出**、**且这一晚也没出现**的那一档 ⇒ **置灰 + 「（不可得）」**；
 *   ⇒ ⇒ **产得出 ⇒ 不灰**；**这一晚真出现了 ⇒ 也不灰**（⚠ 能力声明属推断
 *   ⇒ ⇒ **不许拿推断的声明去藏真实数据**）；
 * - ⇒ ⇒ 能力并集由读侧算好（`model.producibleStages`）；判据在 [sleepUnavailableStagesOf]
 *   ⇒ ⇒ **灰集合只算一次**、图例与图上的泳道块**共用这一份**。
 *
 * ## ⚠⚠ 两句说明**并存、不冲突**（所有者裁定 2026-11-20）
 *
 * - 「**未提供阶段**」= **数据**层面（这一段压根没拿到阶段）⇒ 只在**没有阶段**时出现；
 * - 「**阶段为本机自算**」= **来源**层面（拿到的那些阶段是**我们自己算**的）⇒ 只在**有阶段**时出现。
 *
 * ⇒ ⇒ 「部分时段有阶段」时**两句同时出现**（一句说缺、一句说来源）⇒ 互不打架。
 *
 * @param model 那一夜的睡眠（⚠ **null 或没有段 ⇒ 空态占位**）。
 * @param colors 阶段配色（⚠ **必须与图上是同一份** ⇒ 与健康页其它图同源）。
 * @param modifier 修饰符。
 */
@Composable
fun SleepMetricChart(
    model: SleepDayUiModel?,
    colors: SleepStageColors,
    modifier: Modifier = Modifier,
): Unit {
    val segments = remember(model) { model?.segments.orEmpty() }
    val normalized = remember(segments) { sleepSegmentsNormalized(segments) }
    // ⚠⚠ **来源可产阶段并集**（⚠ 未知来源 ⇒ 模型默认 = 四档全可产 ⇒ fail-safe ⇒ 一档都不灰）
    val producibleStages = remember(model) { model?.producibleStages ?: SleepStage.entries.toSet() }
    // ⚠⚠ **图例恒列四档**（⚠ 没有阶段 ⇒ **一档都不列** ⇒ 走「未提供阶段」的降级形态）
    val legendStages = remember(normalized) { sleepLegendStagesOf(normalized) }
    // ⚠⚠⚠ **灰集合只算一次**（⚠ 判据 = 能力 + 数据（数据优先）⇒ 见 [sleepUnavailableStagesOf]）
    //   ⇒ ⇒ **图例与图上的泳道块共用这一份** ⇒ ⇒ 不会出现「图例不灰、图上却是灰块」
    val unavailableStages = remember(normalized, producibleStages) {
        sleepUnavailableStagesOf(normalized, producibleStages)
    }
    Column(modifier = modifier) {
        SleepStageTimeline(
            segments = normalized,
            fallAsleepAtMs = model?.fallAsleepAtMs,
            wakeUpAtMs = model?.wakeUpAtMs,
            colors = colors,
            modifier = Modifier.fillMaxWidth(),
            // ⚠⚠ **时区偏移跟着那一夜走**（⚠ 「入睡 23:44」必须是**那一晚当地**的时刻
            //   ⇒ 事后改了时区看历史 ⇒ 时刻不被篡改；⚠ null ⇒ 退回系统时区）。
            tzOffsetMinutes = model?.tzOffsetMinutes,
            // ⚠⚠ **不可得档的泳道用中性灰**（⚠ 同图例置灰色 ⇒ 图与图例对得上
            //   ⇒ ⇒ **同一份灰集合** ⇒ 不会出现「图例不灰、图上却是灰块」）
            unavailableStages = unavailableStages,
        )
        // ⚠⚠ **没有数据 ⇒ 连图例 / 说明都不给**（⚠ 空图框 + 空图例 = 一堆噪音）
        //   ⇒ 空态由 [SleepStageTimeline] 自己渲染（一句话的占位）
        if (normalized.isNotEmpty()) {
            val coverage = sleepStageCoverageOf(normalized)
            // ⚠⚠ **「未提供阶段」紧跟图**（⚠ 它解释的是**图里那些中性色的块** ⇒ 挨着才说得通）
            if (coverage != SleepStageCoverage.FULL) {
                Spacer(Modifier.height(SleepMetricChartDefaults.SLEEP_NOTE_GAP_DP.dp))
                SleepStageNote(
                    partial = coverage == SleepStageCoverage.PARTIAL,
                    colors = colors,
                )
            }
            if (legendStages.isNotEmpty()) {
                // ⚠⚠ **阶段图例**（⚠ 与健康页既有图例同一套规格）
                //   ⇒ ⚠⚠ **恒列四档**；**不可得**的那一档 ⇒ **置灰 + 「（不可得）」**
                Spacer(Modifier.height(SleepMetricChartDefaults.SLEEP_LEGEND_GAP_DP.dp))
                SleepStageLegend(
                    colors = colors,
                    stages = legendStages,
                    unavailableStages = unavailableStages,
                )
                // ⚠⚠⚠ **「阶段为本机自算」紧跟图例**（⚠ 它解释的是**图例里那些颜色**）
                //   ⇒ ⇒ 避免用户把阶段误认成官方 App 的数据
                Spacer(Modifier.height(SleepMetricChartDefaults.SLEEP_NOTE_GAP_DP.dp))
                SleepStagesComputedNote()
            }
        }
    }
}
