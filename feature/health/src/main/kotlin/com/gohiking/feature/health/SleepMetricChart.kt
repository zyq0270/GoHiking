package com.gohiking.feature.health

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
 * ● 深睡 ● 浅睡 ● 快速眼动（不可得） ● 清醒      ← 阶段图例（⚠ **四档齐全**）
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
 * | **有分段 + 有阶段** | 彩色阶梯块 + **四色图例** + 「阶段为本机自算」 |
 * | **有分段 + 没有阶段** | **一条中性色的实心带** + 一句「**未提供阶段**」（⚠ 不列四色图例） |
 * | **没有分段** | **空态占位**（一句说明，⚠ **不画空图框**；⚠ 槽位高度照旧 ⇒ 布局不跳） |
 *
 * ⚠⚠ **「没有阶段」是常态**（华为表侧阶段判定在闭源 `libCPC.so` 里 ⇒ 我们只拿到区间）
 * ⇒ ⇒ **不许把「无阶段」伪装成「有阶段」** ⇒ ⇒ 三种形态各自**一眼可辨**。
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
) {
    val segments = remember(model) { model?.segments.orEmpty() }
    val normalized = remember(segments) { sleepSegmentsNormalized(segments) }
    // ⚠⚠ **图例列哪几档 = 纯逻辑**（⚠ 没有阶段 ⇒ **一档都不列** ⇒ 「不可得」文案也不出现）
    val legendStages = remember(normalized) { sleepLegendStagesOf(normalized) }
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
        )
        // ⚠⚠ **没有数据 ⇒ 连图例 / 说明都不给**（⚠ 空图框 + 空图例 = 一堆噪音）
        //   ⇒ 空态由 [SleepStageTimeline] 自己渲染（一句话的占位）
        if (normalized.isNotEmpty()) {
            val coverage = sleepStageCoverageOf(normalized)
            // ⚠⚠ **「未提供阶段」紧跟图**（⚠ 它解释的是**图里那些中性色的块** ⇒ 挨着才说得通）
            if (coverage != SleepStageCoverage.FULL) {
                Spacer(Modifier.height(SLEEP_NOTE_GAP_DP.dp))
                SleepStageNote(
                    partial = coverage == SleepStageCoverage.PARTIAL,
                    colors = colors,
                )
            }
            if (legendStages.isNotEmpty()) {
                // ⚠⚠ **有阶段 ⇒ 四色图例**（⚠ 与健康页既有图例同一套规格）
                //   ⇒ ⚠ **不可得的档置灰 + 标「不可得」**
                //   ⇒ ⚠⚠ **只有 REM 会被置灰**（⚠ 三档永远上色 ⇒ 那一晚没有 ⇒ 图上就没有那一层）
                Spacer(Modifier.height(SLEEP_LEGEND_GAP_DP.dp))
                SleepStageLegend(
                    colors = colors,
                    stages = legendStages,
                    unavailableStages = sleepUnavailableStagesOf(normalized),
                )
                // ⚠⚠⚠ **「阶段为本机自算」紧跟图例**（⚠ 它解释的是**图例里那些颜色**）
                //   ⇒ ⇒ 避免用户把阶段误认成官方 App 的数据
                Spacer(Modifier.height(SLEEP_NOTE_GAP_DP.dp))
                SleepStagesComputedNote()
            }
        }
    }
}

/** 时间轴与图例之间的间距（dp）。 */
const val SLEEP_LEGEND_GAP_DP: Int = 8

/** 说明与图 / 图例之间的间距（dp）。 */
const val SLEEP_NOTE_GAP_DP: Int = 6
