package com.gohiking.core.wearable.domain

import java.time.LocalDate

/**
 * **睡眠多源融合**后的夜的**来源标识**（wire 串 `KIND|vendorId|deviceId|channel`）。
 *
 * ## ⚠⚠ 为什么融合出来的夜要**自成一个来源**
 *
 * 【实证】仓库既有口径（`arbitration/FusedSource.kt`）：融合出的值**不是任何一台设备读出来的数**
 * ⇒ 挂在某个贡献源名下就是**谎报来源**（界面会显示成「源 A 的值」）⇒
 * ⇒ 融合源自成一家（`kind = FUSED`），`channel` = **融合方法名**。
 *
 * ⇒ ⇒ 本常量 = `FUSED|fused||sleep-stage-priority`：
 * - `vendorId = "fused"`（**不是**任何贡献源的厂商段）；
 * - `deviceId` 段**留空**（融合源不是任何一台设备）；
 * - `channel = "sleep-stage-priority"`（**融合方法** = 按阶段优先级择优）。
 *
 * ⚠ **口径与仲裁层 `DataSourceId` 完全一致** ⇒ ⇒ 单测把它与
 * `DataSourceId(SourceKind.FUSED, "fused", null, "sleep-stage-priority").wire` **对拍**
 * ⇒ ⇒ **不会**出现两份写法（`domain` 不反向依赖 `arbitration` ⇒ 只在测试里对拍）。
 */
const val SLEEP_FUSED_SOURCE_ID: String = "FUSED|fused||sleep-stage-priority"

/**
 * **睡眠的多源融合**（**纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐⭐ 所有者裁定的三条融合规则（2026-11-20，原话）
 *
 * 1. 「**如果睡眠时间段不冲突，按提供者的数据来算**」
 *    ⇒ ⇒ **不重叠 ⇒ 各按各的**（并集）⇒ ⇒ **一段都不许丢**。
 * 2. 「**如果有冲突，可以优先级按：深睡 > 浅睡 > 快速眼动 > 清醒，来计算，深睡侧优先选取**」
 *    ⇒ ⇒ **重叠 ⇒ 按阶段优先级取更深的**（⚠ 「无阶段」= 最低档 ⇒ **让位**）。
 * 3. 「**如果多个数据源拿到的阶段不同，那就拆分成更细的阶段进行融合**」
 *    ⇒ ⇒ **按时间切片**：重叠区在**阶段边界**处切开 ⇒ ⇒ **每一片独立择优**
 *    ⇒ ⇒ 输出是**合并后的分段列表**。
 *
 * ⇒ ⇒ **核心算法 = 时间连通分量 + 分量内区间切片 + 逐片择优**。
 *
 * ## ⭐⭐ 为什么**先按时间连通性分组**（而不是按归属日分组）
 *
 * ⚠⚠ **按归属日分组 ⇒ 跨源同夜永远融不到一起** ⇒ ⇒ **库里落两行** ⇒ ⇒ 同一个夜晚
 * 在界面上出现两遍、时长看着像重复计了。
 *
 * 【实证】归属日是**按「分段开始时刻」**算的 ⇒ ⇒ **同一个物理夜**，
 * 不同来源**可能算出不同的归属日**：
 * - 表侧：23:10 → 07:05 ⇒ 整段算 **11-19**；
 * - 戒指侧：00:10 → 01:00 ⇒ 算 **11-20**；
 * ⇒ ⇒ **其实是同一夜**（绝对时间交叠）⇒ ⇒ 必须**先并成一体**。
 *
 * ⇒ ⇒ 本函数的做法：
 * 1. **汇总所有源的段**（⚠ 非法段剔掉）；
 * 2. **求时间连通分量**（**重叠或相接** ⇒ 同一个「物理夜」⇒ 跨源、跨归属日都在这一步并起来）；
 * 3. **分量内切片择优**（按阶段优先级逐片取更深的）；
 * 4. **归属日 = 融合后首段开始时刻**的本地日期（⚠ 按「开始时刻」归属 ⇒ 与既有口径一致）；
 * 5. ⭐⭐ **一个连通分量 = 一夜**（⚠ **不再按归属日归并** ⇒ 详见下方取舍 2）。
 *
 * ## ⭐ 规则表（情形 → 结果）
 *
 * | 情形 | 结果 |
 * |---|---|
 * | 两段**完全不重叠**（中间有空档） | ⚠ **两夜**（⚠ 各按各的 ⇒ **一段都不许丢**） |
 * | 两段**部分重叠** | 重叠区归**优先级高**的那一侧；**不重叠的两头原样保留** |
 * | 两段**完全重叠** | 整段归**优先级高**的那一侧 |
 * | 一侧**没有阶段**（表侧）、另一侧有 | 有阶段的那侧赢；**表侧不重叠的部分仍保留**（阶段仍为 null） |
 * | 两侧**都没有阶段** | 输出仍是那一段（阶段 = null）⇒ **不崩**、结果确定 |
 * | 段长 **0 / 负** | **跳过**（不算冲突、不占时间轴） |
 * | **跨源同夜、不同归属日** | **并成一夜**（⇒ 库里只有一行）⇒ 归属日 = 首段开始时刻那天 |
 * | ⚠ **同一天、但中间有空档**（两段独立睡眠） | ⚠ **两夜**（⚠ **不再按归属日归并** ⇒ 见取舍 2） |
 * | ⚠ 整夜**一个合法段都没有** | ⚠ **这一夜被丢弃**（⚠ **空夜不进输出** ⇒ 见取舍 3） |
 *
 * ## ⚠⚠ 不变量（十条硬保证 —— 改这个函数时**逐条对照**）
 *
 * | # | 不变量 |
 * |---|---|
 * | I1 | ⚠⭐ **一个连通分量 = 一夜**（重叠或相接 ⇒ 同一夜；有空档 ⇒ 不同夜）。⚠ **不再按归属日归并。** |
 * | I2 | 输出按**分量首段起点**升序。 |
 * | I3 | 同一夜内，段**互不重叠**、按起点升序、时长 > 0。 |
 * | I4 | `totalSleepMs` = 各段时长之和 = **该分量内所有输入段的并集长度**（不冲突 ⇒ 各源之和；冲突 ⇒ 重叠区**只算一次**）。 |
 * | I5 | `fallAsleepAtMs` = 段起点最小值；`wakeUpAtMs` = 段终点最大值。 |
 * | I6 | 段的 `stage` = 该片**胜出方**的阶段；「无阶段」= 最低档 ⇒ 让位但**不重叠部分原样保留**；两侧都无阶段 ⇒ 结果仍是 `null`（⚠ **绝不编阶段**）。 |
 * | I7 | 夜级 `sourceId`：贡献来源去重后 = 1 ⇒ 该来源；≥ 2 ⇒ [SLEEP_FUSED_SOURCE_ID]。 |
 * | I8 | ⚠ **输出里没有空夜**（无合法段的输入夜被**丢弃**）。 |
 * | I9 | 同样输入 ⇒ 同样输出；⚠ **与输入顺序无关**（排序键钉死：起点 / 终点 / 来源 / 阶段）。 |
 * | I10 | 输出夜之间**互不重叠**（不同分量之间必有空档 ⇒ 跨分量不重计）。 |
 *
 * ⚠ I7 的 `sourceName` 口径：单源取该 `sourceId` 下**字典序最小**的非空名；多源 = `null`。
 *
 * ## ⭐ 切片是怎么做的（举例）
 *
 * 输入（两个来源）：
 * - A（表侧，无阶段）：`[0, 100)`
 * - B（戒指侧，深睡）：`[50, 150)`
 *
 * ① **切点** = 所有相关分段的**端点** ⇒ `{0, 50, 100, 150}`；
 * ② 逐片择优：
 * - `[0, 50)`：只有 A 覆盖 ⇒ `(0, 50, 无阶段)`；
 * - `[50, 100)`：A + B 覆盖 ⇒ **深睡赢** ⇒ `(50, 100, DEEP)`；
 * - `[100, 150)`：只有 B 覆盖 ⇒ `(100, 150, DEEP)`；
 * ③ 输出 = 上面三段（**时间升序、互不重叠**）⇒ ⇒ 再**归并相邻同阶段**（见取舍 1）。
 *
 * ## ⚠⚠ 三个刻意的取舍（都写在这里，别当 bug 修）
 *
 * 1. ⚠ **相邻的同阶段段**（例：`(50,100,DEEP)` 与 `(100,150,DEEP)`）**在落库前归并成一段**
 *    ⇒ ⇒ **段表不膨胀**（⚠ 落库的去重键是「夜 + 段」⇒ 片数直接等于行数）。
 *    ⚠⚠ **为什么不再保留「切片痕迹」**：段表**没有 origin 列** ⇒ 切片痕迹进了库**没人看得到**
 *    ⇒ ⇒ 「可回溯」在存储层是**空头支票** ⇒ ⇒ 只在**融合域内**保留切片的精度
 *    （⚠ 阶段边界仍精确：归并只合并**同阶段**的相邻片 ⇒ 阶段时间线一点没丢）。
 *    ⚠⚠ **只合并「同阶段」的相邻片**（⚠ **不要求同来源** ⇒ 领域类型里**没有**来源字段
 *    ⇒ ⇒ 想按来源区分 = 要改 DDL ⇒ 不做）。
 * 2. ⚠⭐⭐ **一个连通分量 = 一夜**（⚠ **不再按归属日归并**）
 *    ⇒ ⇒ 夜里的觉（23:10 → 07:05）与白天的补觉（13:00 → 14:00）⇒ **两夜**
 *    （⚠ 旧实现把它们并成一夜 ⇒ 与「支持多个睡眠段」**直接冲突**）。
 *    ⚠⚠ **为什么删掉「按归属日归并」这一步**：那一步存在的**唯一理由**是**旧的落库去重键**
 *    「**（归属日，来源）**」⇒ ⇒ 键已经改成「**（来源，本夜首段起点）**」
 *    ⇒ ⇒ 再按日期归并 = **把「同一天的两段独立睡眠」并成一夜** ⇒ ⇒ 冲突。
 * 3. ⚠⚠ **丢弃空夜**（输入里**没有合法段**的夜 ⇒ **不再输出**）
 *    ⇒ ⇒ 旧实现是「保留夜、分段为空」⇒ ⇒ 现在**直接丢掉**。
 *    ⚠⚠ **为什么改**：区间读法（`nightsOverlapping`）**永远命中不到没有区间的行**
 *    ⇒ ⇒ 保留它 = 往库里塞**永远读不出来**的死行（⚠ 界面读不到、库里白占行数）
 *    ⇒ ⇒ 与「落库键 =（来源，本夜首段起点）」也自洽（⚠ 空夜**没有**首段起点 ⇒ **凑不出键**）。
 *
 * ## ⚠⚠ 确定性（两条硬要求）
 *
 * - ⚠ **同样输入 ⇒ 同样输出**（纯函数，无全局状态、无时钟、无随机）；
 * - ⚠ **与输入顺序无关**（打乱输入 ⇒ 结果**逐字相同**）
 *   ⇒ 实现上：段先按**排序键**（起点 / 终点 / 来源 / 阶段）**钉死排序**、
 *   择优比较用**全序**（阶段优先 ⇒ 起点 ⇒ 终点）、来源显示名取**字典序最小**的那个。
 *
 * ## ⚠ 本函数**不接入** `ArbitrationEngine`
 *
 * ⚠ 本次**不碰仲裁引擎**（PRD `F-WEAR-44` ㉕ 的「睡眠进仲裁」是**另一条 lane**）
 * ⇒ ⇒ 这里只是一个**独立的**多源融合函数 ⇒ 谁要用谁显式调。
 *
 * @param nights 待融合的夜（⚠ **可以乱序** ⇒ 结果与输入顺序无关；⚠ 多个来源各给各的夜）。
 * @param tzOffsetMinutes **时区偏移（分钟）**（东八区 = `480`）—— ⚠ **必填**：
 *   ⇒ 归属日 = **首段开始时刻**的本地日期 ⇒ 没有偏移就算不出归属日
 *   ⇒ ⇒ **不许**读系统默认时区（红线：时区一变，历史归属日就乱）。
 *   ⚠⚠ **只有一个偏移**（⚠ **不引入「每夜各自的偏移」**）：融合分量**跨夜、跨偏移**
 *   ⇒ ⇒ per-night 偏移在**融合域**里**无定义**；per-night 偏移的唯一用途是**渲染本地时刻**
 *   ⇒ ⇒ 由存储层的 `SleepNightRecord.tzOffsetMinutes` 承担。
 * @param stagePriority 阶段优先级表（**下标越小优先级越高**）。
 * @return 融合后的夜（⚠ **一个连通分量 = 一夜**；⚠ 按**分量首段起点**升序；⚠ **没有空夜**）。
 */
fun mergeSleepNights(
    nights: List<SleepNight>,
    tzOffsetMinutes: Int,
    stagePriority: List<SleepStage> = DEFAULT_SLEEP_STAGE_PRIORITY,
): List<SleepNight> {
    if (nights.isEmpty()) return emptyList()
    val order = stagePriority.distinct()

    // ⚠ ① 汇总**所有源**的段（⚠ **非法段（0 / 负长）剔掉** ⇒ 既不算冲突、也不占时间轴）
    val candidates: List<Pair<SleepSegment, SleepNight>> = nights
        .flatMap { night -> night.segments.map { segment -> segment to night } }
        .filter { (segment) -> segment.isValid }

    // ⚠ ② **时间连通分量**（**重叠或相接** ⇒ 同一个「物理夜」）
    //   ⇒ ⇒ **跨源、跨归属日**的同一夜 ⇒ 在这一步并成一体（⚠ 否则库里落两行）
    val components = connectedComponents(candidates)

    // ⚠ ③ 分量内**切片择优** ⇒ 该分量的合并段
    //   ⇒ ⇒ ⚠⭐⭐ **一个连通分量 = 一夜**（⚠ **不再按归属日归并** ⇒ 同一天的两段独立睡眠 = 两夜）
    val merged = ArrayList<SleepNight>(components.size)
    for (component in components) {
        val fused = fuseSegments(component.map { it.first }, order)
        // ⚠ **没有切出任何片** ⇒ 跳过（⚠ 防御：脏段不该把夜弄丢 ⇒ 也不能造出空片 ⇒ 空夜不进输出）
        val first = fused.firstOrNull() ?: continue
        merged += buildNight(
            segments = fused,
            contributors = component.map { it.second },
            // ⚠ 归属日 = **融合后首段开始时刻**的本地日期（⚠ 按「开始时刻」归属 ⇒ 既有口径）
            localDate = SleepNights.localDateOf(first.startMs, tzOffsetMinutes),
        )
    }

    // ⚠ ④ 输出按**分量首段起点**升序（⚠ 分量天然有序 ⇒ 这里显式再钉一次 ⇒ 输出确定）
    return merged.sortedBy { it.fallAsleepAtMs ?: Long.MIN_VALUE }
}

/**
 * **把一个连通分量造成一夜**（**内部**）。
 *
 * ⚠ **一个分量 = 一夜** ⇒ ⇒ 入参就是「这个分量的合并段」+「贡献了段的夜列表」。
 *
 * ## ⚠ 来源怎么判
 *
 * - **贡献来源去重后 = 1** ⇒ 就是**那个来源**（⚠ 融合域里只有一个源 ⇒ 不谎报来源）；
 * - **≥ 2** ⇒ [SLEEP_FUSED_SOURCE_ID]（⚠ 融合值不是任何一台设备读出来的 ⇒ 自成一家）；
 * - `sourceName`：单源时取该 `sourceId` 下**字典序最小**的**非空**名（⚠ 确定性 ⇒ 与输入顺序无关）；
 *   多源时 = `null`（⚠ 融合源**没有**自己的显示名 ⇒ 由界面按 `kind = FUSED` 本地化）。
 *
 * @param segments 该分量的**合并段**（⚠ 已切片择优；⚠ 相邻同阶段**还没归并**）。
 * @param contributors **贡献了段**的夜（⚠ 同一夜可能出现多次 ⇒ 来源判定用 `distinct`）。
 * @param localDate 归属日（= **合并后首段起点**的本地日期）。
 */
private fun buildNight(
    segments: List<SleepSegment>,
    contributors: List<SleepNight>,
    localDate: LocalDate,
): SleepNight {
    val sourceIds = contributors.map { it.sourceId }.distinct().sorted()
    val sourceId: String
    val sourceName: String?
    if (sourceIds.size <= 1) {
        sourceId = sourceIds.firstOrNull() ?: UNKNOWN_SOURCE_ID
        // ⚠⚠ **确定性取值**：⚠ 原先取「输入里的第一个」⇒ **依赖输入顺序** ⇒ 违反「与输入顺序无关」
        //   ⇒ ⇒ 改成「同一 sourceId 下**字典序最小**的非空显示名」⇒ 无论输入怎么排都一样
        sourceName = contributors
            .filter { it.sourceId == sourceId }
            .mapNotNull { it.sourceName }
            .minOrNull()
    } else {
        sourceId = SLEEP_FUSED_SOURCE_ID
        // ⚠ 融合源**没有**自己的显示名 ⇒ 由界面按 `kind = FUSED` 本地化
        //   ⇒ ⇒ 这里给 null（与 `FusedSource` 的既有口径一致）。
        sourceName = null
    }
    // ⚠ **落库前归并**：相邻**同阶段**的片 ⇒ 合成一段（⚠ 段表不膨胀）
    val compacted = SleepNights.compactAdjacentSameStage(segments)
    // ⚠ 造夜走 [SleepNight.of]（**唯一口径**：剔非法段 + 排序 + 由分段推导入睡/醒来/总时长）
    return SleepNight.of(
        localDate = localDate,
        segments = compacted,
        sourceId = sourceId,
        sourceName = sourceName,
    )
}

/**
 * **求时间连通分量**（**内部**）。
 *
 * ## ⚠ 判据
 *
 * ⚠ **重叠或相接**（`下一段.startMs <= 当前分量的最远结束`）⇒ **同一个物理夜**；
 * ⚠ 中间**有空档** ⇒ **不同的夜**（⚠ 白天的小睡与夜里的觉是两段 ⇒ 不能并成一夜）。
 *
 * ⚠ **排序键钉死**（起点 / 终点 / 来源 / 阶段）⇒ ⇒ 与输入顺序无关。
 *
 * @param candidates (段, 所属夜) 列表。
 * @return 分量列表（⚠ 按时间升序）。
 */
private fun connectedComponents(
    candidates: List<Pair<SleepSegment, SleepNight>>,
): List<List<Pair<SleepSegment, SleepNight>>> {
    if (candidates.isEmpty()) return emptyList()
    val ordered = candidates.sortedWith(
        compareBy(
            { it.first.startMs },
            { it.first.endMs },
            { it.second.sourceId },
            { it.first.stage?.ordinal ?: -1 },
        ),
    )
    val components = ArrayList<List<Pair<SleepSegment, SleepNight>>>()
    var current = ArrayList<Pair<SleepSegment, SleepNight>>()
    var reach = Long.MIN_VALUE
    for (candidate in ordered) {
        val segment = candidate.first
        // ⚠ **新分量**的判据：这一段的开始**晚于**当前分量的最远结束（⇒ 中间有**空档**）
        if (current.isNotEmpty() && segment.startMs > reach) {
            components += current
            current = ArrayList()
            reach = Long.MIN_VALUE
        }
        current += candidate
        reach = maxOf(reach, segment.endMs)
    }
    if (current.isNotEmpty()) components += current
    return components
}

/**
 * **分量内的切片 + 逐片择优**（**内部**）。
 *
 * ⚠ 切点 = 分量内所有段的**端点** ⇒ 覆盖区被切成互不重叠的片 ⇒ 每片独立择优。
 *
 * @param segments 分量内的段。
 * @param order 阶段优先级表（**下标越小优先级越高**）。
 * @return 合并后的段（⚠ **时间升序、互不重叠**；⚠ 相邻同阶段**还没归并** ⇒ 归并在造夜时做）。
 */
private fun fuseSegments(
    segments: List<SleepSegment>,
    order: List<SleepStage>,
): List<SleepSegment> {
    val boundaries = segments
        .flatMap { listOf(it.startMs, it.endMs) }
        .distinct()
        .sorted()
    val merged = ArrayList<SleepSegment>(boundaries.size)
    for (index in 0 until boundaries.size - 1) {
        val sliceStart = boundaries[index]
        val sliceEnd = boundaries[index + 1]
        if (sliceEnd <= sliceStart) continue
        // ⚠ 比较用**全序**（阶段 ⇒ 起点 ⇒ 终点）⇒ ⇒ 与输入顺序无关
        val winner = segments
            .filter { it.startMs <= sliceStart && it.endMs >= sliceEnd }
            .minWithOrNull { a, b -> compareByStage(a, b, order) }
            ?: continue
        merged += SleepSegment(startMs = sliceStart, endMs = sliceEnd, stage = winner.stage)
    }
    return merged
}

/**
 * **两段谁更"深"**（**内部**；⚠ **全序** ⇒ 择优结果与输入顺序无关）。
 *
 * ⚠ 主序 = **阶段优先级**（深睡 > 浅睡 > 快速眼动 > 清醒；⚠ 「没有阶段」= 最低档）。
 * ⚠ 同阶段时 ⇒ 比**起点**、再比**终点**（⚠ 只是为了**定序**，不影响阶段结果）。
 *
 * @param a 段 a。
 * @param b 段 b。
 * @param order 阶段优先级表。
 * @return 负数 = `a` 更深。
 */
private fun compareByStage(a: SleepSegment, b: SleepSegment, order: List<SleepStage>): Int {
    val byStage = SleepStagePriority.compare(a.stage, b.stage, order)
    if (byStage != 0) return byStage
    val byStart = a.startMs.compareTo(b.startMs)
    if (byStart != 0) return byStart
    return a.endMs.compareTo(b.endMs)
}
