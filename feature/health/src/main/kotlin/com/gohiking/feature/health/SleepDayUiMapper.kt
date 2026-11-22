package com.gohiking.feature.health

import com.gohiking.core.data.repository.SleepNightRecord
import com.gohiking.core.wearable.domain.DEFAULT_SLEEP_STAGE_PRIORITY
import com.gohiking.core.wearable.domain.SleepNights
import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.mergeSleepNights
import java.time.LocalDate

/**
 * **睡眠的「落库记录 → 界面模型」映射**（健康页睡眠那一行 + 下面那张图）。
 *
 * ## ⭐⭐ 读口径：**按时间窗口取 → 区间融合 → 按「醒来时刻落在哪天」归属**
 *
 * ⚠⚠⚠ **为什么不是「按归属日取当天那一夜」**（所有者裁定 2026-11-20「支持多个睡眠段、多个来源」）：
 *
 * - 睡眠**跨本地午夜**（夜里 23:10 → 第二天 07:05）⇒ ⇒ 「那一夜」**天然跨天**
 *   ⇒ ⇒ 页面按天分页时，**按归属日过滤永远读不到**「昨夜的那一觉」；
 * - ⚠⚠ **而且一天不止一段觉**：夜里那一觉 + 白天补觉 ⇒ ⇒ 两者**都可能落在同一天**
 *   ⇒ ⇒ 「按归属日取一条」这个形状**装不下**；
 * - ⇒ ⇒ 读路径改成三步：
 *   1. **读一个时间窗**（`[D-1 本地零点, D+1 本地零点)` ⇒ 由调用方负责，见 [HealthViewModel.sleepFor]）；
 *   2. **区间融合**（多来源重叠 ⇒ 按「深睡 > 浅睡 > 快速眼动 > 清醒」择优）；
 *   3. **按「醒来时刻落在哪天」归属**（⚠ **不是**「入睡那天」）
 *      ⇒ 夜间觉（23:10(D-1) → 07:05(D)）与白天补觉（13:00 → 14:00）**都归 D**。
 *
 * ## ⚠⚠ 为什么**不许**再「择一」（EXCLUSIVE）
 *
 * ⚠⚠ 旧实现按「最新落库」在多来源里**择一** ⇒ ⇒ **第二个来源整段被丢掉**
 * ⇒ ⇒ 与所有者的裁定「**不冲突 ⇒ 各按各的 / 冲突 ⇒ 深睡优先**」**直接冲突**
 * ⇒ ⇒ **本文件不再有「择一」函数**（⚠ 择一不是口径，是**丢数据**）。
 *
 * ## ⚠⚠ 三件容易出错的事，全都在这一层
 *
 * 1. ⚠⚠ **多源重叠**：重叠区按阶段优先级择一 ⇒ ⇒ **融合在数据层做**
 *    （[mergeSleepNights]）⇒ ⇒ **界面层绝不二次裁剪**
 *    （⚠ 再裁一次 = 丢一段阶段 = **界面编数据**）；
 * 2. ⚠⚠ **阶段可空**：表侧（华为表）阶段在闭源算法库里 ⇒ **拿不到**
 *    ⇒ ⇒ `null` 必须**原样**传下去（⚠ 编一个「浅睡」就是在骗用户）
 *    ⇒ ⇒ 组件据此走「无阶段降级形态」；
 * 3. ⚠⚠ **时区**：**归属判定**用「当前偏移」（= 用户心里的「今天」）
 *    ⇒ ⇒ 但**渲染本地时刻**用「那一夜自己的偏移」（⚠ 否则改了时区看历史 ⇒ 时刻全错）。
 *
 * ## ⚠⚠⚠ **阶段：界面直接用领域那一份**（oracle 复审 2026-11-20 修正）
 *
 * 曾经界面**自己又定义**了一套 `SleepStage` ⇒ ⇒ 这里还要做一次「按名字逐个映射」
 * ⇒ ⇒ **一次手写映射就能把阶段名写错**（⚠ 静默造假：图上「深睡」被画成「浅睡」）。
 * ⇒ ⇒ 现在 `SleepSegmentUi.stage` **就是领域那一份** ⇒ ⇒ **没有映射** ⇒ **不可能漏**。
 *
 * ⇒ ⇒ 全在这里**一次做完**（⇒ 界面只负责「按这些数画」）。
 */

/**
 * **一个本地日期的「本地零点」= epoch 毫秒**（睡眠窗口与归属判定都用它）。
 *
 * ## ⚠ 为什么单独抽出来（**一份口径**）
 *
 * ⚠ 窗口两端（`D-1` / `D+1` 的零点）与归属判定（`[D 零点, D+1 零点)`）
 *   **必须用同一个偏移算** ⇒ ⇒ 混用两个偏移 ⇒ 边界那一夜会**同时**落到两天（⚠ 界面会跳）。
 * ⇒ ⇒ 抽成一个纯函数 ⇒ 读侧**只有一处**算零点。
 *
 * @param date 那个本地日期。
 * @param tzOffsetMinutes 时区偏移（分钟；东八区 = `480`）—— ⚠ **可注入**
 *   （⚠ **不读系统默认时区** ⇒ 单测可换偏移 ⇒ 结果确定）。
 * @return 该日本地零点的 epoch 毫秒。
 */
fun sleepLocalMidnightMsOf(date: LocalDate, tzOffsetMinutes: Int): Long =
    // ⚠ 用领域那份 `zoneOffsetOf`（⚠ 它会把非法偏移**夹到合法范围** ⇒ 脏值也不会崩）
    date.atStartOfDay(SleepNights.zoneOffsetOf(tzOffsetMinutes)).toInstant().toEpochMilli()

/**
 * **把「窗口内读到的所有夜」折成**一天**的睡眠展示模型**（纯函数 ⇒ 可 JVM 单测）。
 *
 * ## ⚠⚠ 归属口径（**醒来时刻落在哪天**，不是「入睡那天」）
 *
 * | 那一段觉 | 醒来时刻 | 归哪天 |
 * |---|---|---|
 * | 夜间觉 23:10(D-1) → 07:05(D) | 07:05(D) | **D** ✓ |
 * | 白天补觉 13:00(D) → 14:00(D) | 14:00(D) | **D** ✓ |
 * | 夜间觉 23:10(D) → 07:05(D+1) | 07:05(D+1) | **D+1**（⇒ **D 这一页是空的**） |
 *
 * ## ⚠⚠ 窗口读**由调用方负责**（本函数只吃结果）
 *
 * ⚠ 窗口 = `[D-1 本地零点, D+1 本地零点)` ⇒ **昨夜开始的那一觉一定在窗口里**
 * ⇒ ⇒ 而「23:10(D) → 07:05(D+1)」**也在**窗口里（⚠ 但它归 D+1 ⇒ D 这一页不显示它）。
 *
 * ## ⚠⚠ 各字段的口径
 *
 * - **段** ⇒ 归 D 的各分量的**全部段**，按时间升序 ⇒ ⇒ 画在**一条时间轴**上
 *   （⚠ 夜间觉与补觉之间那段空档**保持空着** ⇒ 不编数据）；
 * - ⚠⚠ **总时长** ⇒ 归 D 的各分量 `totalSleepMs` **之和**
 *   （⚠ 各分量互不重叠 ⇒ **= 并集长度**）
 *   ⇒ ⚠ **不是**各源之和、**不是**某一源的值、**也不是**首尾跨度
 *   ⇒ ⇒ **绝不显示某一来源的值**；
 * - ⚠⚠ **两端标注** ⇒ 画出来的那批段的**最早开始 / 最晚结束**
 *   ⇒ ⇒ **必须与图的域逐字一致**（⚠ 不许「右端标 07:05 而图延伸到 14:00」）；
 * - ⚠ **时区偏移** ⇒ **拥有窗口首段的那个夜**自己的偏移（⚠ 历史不被改时区篡改）
 *   ⇒ ⚠ 找不到就取窗口内第一条记录的偏移。
 * - ⚠⚠ **可产阶段并集** ⇒ **融合前**按**贡献来源**求并集（⚠ 见 [sleepProducibleStagesOf]）
 *   ⇒ ⇒ 图例据此决定「**哪一档不可得**」（⚠ 产不出**且这一晚也没出现** ⇒
 *   ⇒ ⇒ **置灰 +「（不可得）」**；⚠ **数据优先** ⇒ 这一晚真出现了 ⇒ 也不灰）。
 *
 * ## ⚠⚠ 没有任何分量归 D ⇒ 返回 **`null`**（⇒ 界面走现有的**空态**）。
 *
 * @param records 窗口内读到的**所有**记录（⚠ 多来源都传进来 ⇒ 本函数**不择一**）。
 * @param day 页面当前那一页的日期（= 要归属的那一天）。
 * @param tzOffsetMinutesNow **当前**时区偏移（分钟）—— ⚠ **归属判定用它**
 *   （= 用户心里的「今天」）；⚠ **渲染**本地时刻用「那一夜自己的偏移」（见上）。
 * @param stagePriority **重叠区的阶段择优顺序**（⚠ 审查整改：**D-151**）
 *   —— ⚠ **用户可在数据仲裁页排**（缺省 = 深睡 > 浅睡 > 快速眼动 > 清醒）；
 *   ⚠ 认不出的顺序由调用方挡掉（`core:wearable` 的 [sleepStagePriorityOf]）⇒ ⇒ **不编造**。
 * @return 那一天的睡眠展示模型；**没有归到这一天的段觉 ⇒ `null`**。
 */
fun sleepDayUiModelOfWindow(
    records: List<SleepNightRecord>,
    day: LocalDate,
    tzOffsetMinutesNow: Int,
    stagePriority: List<SleepStage> = DEFAULT_SLEEP_STAGE_PRIORITY,
): SleepDayUiModel? {
    if (records.isEmpty()) return null

    // ⚠ ① **融合**：所有来源的夜 ⇒ **时间连通分量**
    //   ⇒ ⚠ 一个分量 = **一段觉**（夜间觉 / 白天补觉 ⇒ 中间有空档 ⇒ 两段）
    //   ⇒ ⚠ 融合域里**没有「按归属日归并」**（⚠ 那样会把同一天的两段独立睡眠并成一夜）
    //   ⇒ ⚠ 融合**已经把重叠区择一**了（深睡 > 浅睡 > REM > 清醒）⇒ 界面层**不再裁**
    // ⚠⚠ **阶段优先级可由用户排**（审查整改：D-151）⇒ ⇒ 传进合并侧
    //   （⚠ `mergeSleepNights` 的 `stagePriority` 参数**早就支持** ⇒ 本层只负责把
    //   **设置里那一份**送进去 ⇒ ⇒ 重叠区按**用户排的顺序**择优）
    val fused = mergeSleepNights(
        nights = records.map { it.night },
        tzOffsetMinutes = tzOffsetMinutesNow,
        stagePriority = stagePriority,
    )

    // ⚠ ② **归属**：该分量的**醒来时刻**落在哪天 ⇒ 归哪天（⚠ 半开区间 ⇒ 边界那一夜只归一天）
    val dayStartMs = sleepLocalMidnightMsOf(day, tzOffsetMinutesNow)
    val nextDayStartMs = sleepLocalMidnightMsOf(day.plusDays(1), tzOffsetMinutesNow)
    val owned = fused.filter { night ->
        val wakeUpAtMs = night.wakeUpAtMs ?: return@filter false
        wakeUpAtMs >= dayStartMs && wakeUpAtMs < nextDayStartMs
    }
    // ⚠ 没有任何一段觉归这一天 ⇒ **这一天没有睡眠**（⇒ 界面显示「无数据」+ 空态占位）
    if (owned.isEmpty()) return null

    // ⚠ ③ **图上的段** = 归这一天的**全部段**（⚠ 画在**一条**时间轴上）
    val segments = owned.flatMap { it.segments }.sortedBy { it.startMs }

    // ⚠ ④ **两端标注** = 画出来的那批段的**最早开始 / 最晚结束**
    //   ⇒ ⇒ **与图的域逐字一致**（⚠ 图画到哪 ⇒ 标到哪）
    val fallAsleepAtMs = segments.minOfOrNull { it.startMs }
    val wakeUpAtMs = segments.maxOfOrNull { it.endMs }

    // ⚠ ⑤ **总时长 = 融合后的并集**
    //   ⇒ 归 D 的各分量**互不重叠**（⚠ 融合保证了这一点）⇒ 它们的 `totalSleepMs` 之和 = 并集长度
    //   ⇒ ⚠ **不是**各源之和（⚠ 那样重叠区会被计两次）/ **不是**某一源的值 / **不是**首尾跨度
    val totalSleepMs = owned.sumOf { it.totalSleepMs }

    // ⚠ ⑥ **渲染用的时区偏移** = **拥有窗口首段的那个夜**自己的偏移
    //   ⇒ ⚠ 历史不被改时区篡改（⚠ 归属判定用当前偏移、渲染用那一夜的偏移 —— 两件事）
    val tzOffsetMinutes = sleepTzOffsetMinutesOf(records)

    // ⚠⚠ **审查修复：SPC-5-09** —— **两端各用自己所属那一夜的偏移**
    //   （PRD v1.68 ㊱ ④ / DEV D-125 ④「渲染时钟用**那一夜自己的偏移**」）
    // ⚠⚠ **为什么不能一律用页级偏移**：一天里可能有「夜间觉」与「白天补觉」两段
    //   ⇒ ⇒ 两段**可能来自不同的夜**（⚠ 甚至不同的时区偏移）
    //   ⇒ ⇒ 用同一份偏移渲染 ⇒ **其中一段的本地时刻会错**（⚠ 改时区看历史时尤其明显）。
    // ⚠⚠ **找不到主人就退回页级偏移**（⚠ 不编造 ⇒ 退化而不是瞎填）。
    val fallAsleepTzOffsetMinutes = sleepTzOffsetMinutesOfOwner(
        records = records,
        matches = { segment -> segment.startMs == fallAsleepAtMs },
        fallback = tzOffsetMinutes,
    )
    val wakeUpTzOffsetMinutes = sleepTzOffsetMinutesOfOwner(
        records = records,
        matches = { segment -> segment.endMs == wakeUpAtMs },
        fallback = tzOffsetMinutes,
    )

    // ⚠⚠ ⑦ **来源可产阶段并集**（⚠ **必须在融合前**算 ⇒ 见 [sleepProducibleStagesOf]）
    val producibleStages = sleepProducibleStagesOf(records, segments)

    return SleepDayUiModel(
        segments = segments.map { segment ->
            SleepSegmentUi(
                startMs = segment.startMs,
                endMs = segment.endMs,
                // ⚠⚠ **阶段可空 ⇒ 原样传 null**（⚠ 编一个阶段 = 骗用户）
                // ⚠⚠ **阶段类型 = 领域那一份**（⚠ 没有第二份枚举 ⇒ **没有映射** ⇒ 不会写错）
                stage = segment.stage,
            )
        },
        fallAsleepAtMs = fallAsleepAtMs,
        wakeUpAtMs = wakeUpAtMs,
        totalSleepDurationMs = totalSleepMs,
        tzOffsetMinutes = tzOffsetMinutes,
        fallAsleepTzOffsetMinutes = fallAsleepTzOffsetMinutes,
        wakeUpTzOffsetMinutes = wakeUpTzOffsetMinutes,
        producibleStages = producibleStages,
    )
}

/**
 * **这一页的「来源可产阶段并集」**（⚠ **能力**；⚠ 供图例决定「列哪几档」）。
 *
 * ## ⚠⚠⚠ 为什么**必须在融合前**算（⚠⚠ **这一条是本轮的关键**）
 *
 * - ⚠⚠ **融合会把夜级 `sourceId` 换成 `FUSED`**（见 `domain.SleepNightMerger` 的 I7）
 *   ⇒ ⇒ **融合后再查表 ⇒ 厂商段 = `fused` ⇒ 查不到 ⇒ 「未知」**
 *   ⇒ ⇒ **fail-safe 会把「清醒」漏回来**（⚠ 未知 ⇒ 视为四档全可产 ⇒ 清醒被列出来）
 *   ⇒ ⇒ ⚠⚠ **这正是必须提前算的理由**；
 * - ⇒ ⇒ 本函数吃的是**融合前**的 [records]（⚠ 每条记录还带着**自己那个来源**的 `sourceId`）
 *   ⇒ ⇒ **纯数据搬运**（⚠ 不改任何仲裁 / 融合规则）。
 *
 * ## ⚠ 并集 = **这一页任何来源能不能给这一档**
 *
 * - ⚠ 取**贡献了这一夜的段**的那些记录（⚠ 时间上与这一夜重叠 ⇒ ⇒ 融合时它们进了同一个分量）
 *   ⇒ ⇒ **并集** = 它们各自的可产集合之并；
 * - ⚠ **未知来源 ⇒ 整页按「四档全可产」处理**（fail-safe ⇒ **一档都不灰**）
 *   ⇒ ⇒ 理由：**判「不可得」是有损的**（灰掉一档 ⇒ 用户以为那档不存在）。
 *
 * @param records 窗口内读到的**所有**记录（⚠ **融合前**）。
 * @param ownedSegments 归到这一页的那些段（⚠ 用来圈出「贡献者」）。
 * @return 可产阶段并集（⚠ **四档全可产** = 未知来源时的 fail-safe 兜底）。
 */
private fun sleepProducibleStagesOf(
    records: List<SleepNightRecord>,
    ownedSegments: List<SleepSegment>,
): Set<SleepStage> {
    val startMs = ownedSegments.minOfOrNull { it.startMs }
    val endMs = ownedSegments.maxOfOrNull { it.endMs }
    val contributing = if (startMs != null && endMs != null) {
        records.filter { record ->
            record.night.segments.any { it.endMs > startMs && it.startMs < endMs }
        }
    } else {
        records
    }
    val supports = contributing.map { it.stageSupport }
    // ⚠⚠ **未知来源（`null`）⇒ fail-safe ⇒ 四档全可产**（⚠ **不许**据此删档）
    if (supports.isEmpty() || supports.any { it == null }) return SleepStage.entries.toSet()
    return supports.filterNotNull().flatMap { it.producibleStages }.toSet()
}

/**
 * **渲染用的时区偏移** = **拥有窗口首段的那个夜**的偏移（找不到就取窗口内第一条记录的）。
 *
 * ## ⚠⚠ 为什么是「**拥有首段的那个夜**」
 *
 * ⚠ 渲染的是「入睡 23:10 / 醒来 14:00」这种**本地时刻** ⇒ ⇒ 必须用**那一段觉当时当地**的偏移
 * ⇒ ⇒ 用「窗口里最早那一段」所属的夜 ⇒ ⇒ **历史不被改时区篡改**。
 *
 * @param records 窗口内读到的所有记录（⚠ 非空）。
 * @return 该夜的时区偏移（分钟）。
 */
private fun sleepTzOffsetMinutesOf(records: List<SleepNightRecord>): Int {
    val firstSegmentStartMs = records
        .flatMap { it.night.segments }
        .minOfOrNull { it.startMs }
        // ⚠ 窗口里一条段都没有 ⇒ 退化成「第一条记录的偏移」（⚠ 不崩）
        ?: return records.first().tzOffsetMinutes
    val owners = records.filter { record ->
        record.night.segments.any { it.startMs == firstSegmentStartMs }
    }
    // ⚠ 多个来源同时拥有那一段（脏数据）⇒ 按 (来源, 落库时刻) 定序取第一条
    //   ⇒ ⚠ **与输入顺序无关**（⚠ 否则同一份数据可能渲染出两个不同的时刻 ⇒ 界面会跳）
    val picked = owners.minWithOrNull(
        compareBy<SleepNightRecord>({ it.night.sourceId }, { it.updatedAtMs }),
    )
    return picked?.tzOffsetMinutes ?: records.first().tzOffsetMinutes
}

/**
 * **某一段所属那一夜**的时区偏移（⚠ **审查修复：SPC-5-09**）。
 *
 * ## ⚠⚠ 为什么两端要**各算各的**（而不是共用页级偏移）
 *
 * ⚠ 一天里可能有「**夜间觉**」与「**白天补觉**」两段 ⇒ ⇒ 两段**可能来自不同的夜**
 *   （⚠ 甚至落在**不同的时区偏移**上）⇒ ⇒ 共用一份偏移渲染 ⇒ **其中一段的本地时刻会错**
 *   ⇒ ⇒ 与 PRD v1.68 ㊱ ④ / DEV D-125 ④「渲染时钟用**那一夜自己的偏移**」不符。
 *
 * ⚠⚠ **找不到主人 ⇒ 退回页级偏移**（⚠ **不编造** ⇒ 退化而不是瞎填）。
 * ⚠ **多个来源同时拥有那一段**（脏数据）⇒ 按 (来源, 落库时刻) 定序取第一条
 *   ⇒ ⚠ **与输入顺序无关**（⚠ 否则同一份数据可能渲染出两个不同的时刻 ⇒ 界面会跳）。
 *
 * @param records 窗口内读到的所有记录（⚠ 非空）。
 * @param matches 判断「这一段是不是我要的那一段」的谓词。
 * @param fallback 找不到主人时的退路（= 页级偏移）。
 * @return 那一夜的时区偏移（分钟）。
 */
private fun sleepTzOffsetMinutesOfOwner(
    records: List<SleepNightRecord>,
    matches: (com.gohiking.core.wearable.domain.SleepSegment) -> Boolean,
    fallback: Int,
): Int {
    val owners = records.filter { record -> record.night.segments.any(matches) }
    val picked = owners.minWithOrNull(
        compareBy<SleepNightRecord>({ it.night.sourceId }, { it.updatedAtMs }),
    )
    return picked?.tzOffsetMinutes ?: fallback
}
