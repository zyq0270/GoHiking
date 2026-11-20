package com.gohiking.core.wearable.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * **睡眠「夜」的归属与构造**（**纯 Kotlin 纯函数** ⇒ 可 JVM 单测）。
 *
 * ## ⭐⭐ 归属口径（三条，全部写死在这里，别各处另搞一套）
 *
 * 1. **归属：按「分段开始时刻」的本地日期** ⇒ **跨本地午夜的那一段，
 *    整个算在「它开始的那一天」**（夜里 23:10 → 第二天 07:05 ⇒ 算 **11-19** 那天）。
 *    ⚠ 这是**既有口径**（`driver/huawei/sleep/HuaweiSleepDay.kt` 的类注释里已写死）
 *    ⇒ ⇒ **本结构沿用它**（D-37「一个口径」）⇒ ⇒ **别改**。
 * 2. **时区偏移可注入** ⇒ ⇒ **不依赖系统默认时区** ⇒ 单测稳定
 *    ⇒ 真机上由调用方给手机当前的本地偏移。
 * 3. **时长 = 各段 `end − start` 之和**（**不做跨天切分** ⇒ 跨天那一段算满整个时长）。
 *
 * ## ⭐⭐ 分夜口径：**全仓只剩这一套**（= 时间连通分量）
 *
 * ⚠ **生产侧的分夜口径 = 时间连通分量**（见 [groupByConnectedComponent]）；
 * ⚠ **解析层**（`driver/huawei/sleep/`）只负责**字节级解析**，**不再做日级聚合**
 * ⇒ ⇒ 两边**不再有第二套口径**。
 *
 * ⚠⚠ **为什么解析层不再按日期聚合**（2026-11-20 起）：
 * - 华为表侧的日级聚合函数（`aggregateByLocalDate` / `aggregateForDate`）**已无任何生产调用方**
 *   ⇒ ⇒ 已删除 ⇒ ⇒ 解析层退回成**纯字节级解析**（`sleep_state.bin` / `sleep_data.bin`）；
 * - ⚠⚠ 「按本地日期分组」的旧口径函数（`groupByLocalDate`）**同样无任何生产调用方**
 *   ⇒ ⇒ 一并删除 ⇒ ⇒ **代码里只剩「归属日」这一个日期概念**（⚠ 只用于展示、**不参与分夜**）
 *   ⇒ ⇒ 不再有第二套分夜口径。
 */
object SleepNights {

    /**
     * **时区偏移的合法范围（分钟）** —— `ZoneOffset` 只允许 ±18 小时。
     *
     * ⚠ 超范围的偏移**会被夹到边界**（**不抛异常** ⇒ 真机上不会因一个脏值崩掉）。
     */
    const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

    /**
     * 时区偏移（分钟）→ [ZoneOffset]（**夹到合法范围**，**不抛异常**）。
     *
     * @param tzOffsetMinutes 时区偏移（分钟；东八区 = `480`）。
     */
    fun zoneOffsetOf(tzOffsetMinutes: Int): ZoneOffset =
        // ⚠ `ZoneOffset` 只有 `ofTotalSeconds`（没有 `ofTotalMinutes`）⇒ 分钟 × 60
        ZoneOffset.ofTotalSeconds(
            tzOffsetMinutes.coerceIn(-MAX_TZ_OFFSET_MINUTES, MAX_TZ_OFFSET_MINUTES) * 60,
        )

    /**
     * **绝对时刻 → 本地日期**。
     *
     * @param epochMs 绝对时刻（epoch 毫秒）。
     * @param tzOffsetMinutes 时区偏移（分钟；**可注入**）。
     */
    fun localDateOf(epochMs: Long, tzOffsetMinutes: Int): LocalDate =
        Instant.ofEpochMilli(epochMs).atOffset(zoneOffsetOf(tzOffsetMinutes)).toLocalDate()

    /**
     * ⚠ **一段睡眠归属到哪一天** = **它「开始时刻」**所在的本地日期（既有口径）。
     *
     * ⚠⚠ **不是结束时刻** —— 夜里 23:10 开始、第二天 07:05 结束的那一段
     * ⇒ ⇒ 算 **开始那天**（11-19）⇒ ⇒ 单测钉死了这一条。
     *
     * @param segment 分段。
     * @param tzOffsetMinutes 时区偏移（分钟；**可注入**）。
     */
    fun localDateOfSegment(segment: SleepSegment, tzOffsetMinutes: Int): LocalDate =
        localDateOf(segment.startMs, tzOffsetMinutes)

    /**
     * 由**分段列表 + 来源 + 时区偏移**造**一夜**。
     *
     * @param segments 分段（⚠ 可以乱序 ⇒ 内部排序）。
     * @param sourceId 来源 wire 串。
     * @param sourceName 来源显示名快照（可空）。
     * @param tzOffsetMinutes 时区偏移（分钟；**可注入** ⇒ 单测稳）。
     * @return 一夜；⚠ **没有合法段 ⇒ null**（没有「一夜」可言 ⇒ **不造一个空夜出来冒充**）。
     */
    fun nightOf(
        segments: List<SleepSegment>,
        sourceId: String,
        sourceName: String? = null,
        tzOffsetMinutes: Int,
    ): SleepNight? {
        val valid = segments.filter { it.isValid }
        if (valid.isEmpty()) return null
        return SleepNight.of(
            localDate = localDateOfSegment(valid.minBy { it.startMs }, tzOffsetMinutes),
            segments = valid,
            sourceId = sourceId,
            sourceName = sourceName,
        )
    }

    /**
     * 把分段按「**时间连通分量**」分组 ⇒ **每个分量 = 一夜**（= 物理夜 / 白天补觉）。
     *
     * ## ⚠⚠ 判据与 [mergeSleepNights] 的连通分量**完全一致**
     *
     * - **重叠或相接**（下一段的开始 ≤ 当前分量的最远结束）⇒ **同一个分量**；
     * - 中间**有空档** ⇒ **不同分量**（⚠ 白天的小睡与夜里的觉是两段 ⇒ 不能并成一夜）。
     *
     * ## ⭐⭐ 为什么**不能**按「归属日（本地日期）」分组
     *
     * ⚠⚠ **同一物理夜的不同来源，可能算出不同的归属日**：
     * - 表侧 23:10 → 07:05 ⇒ 整段算 **11-19**；
     * - 戒指侧 00:10 → 01:00 ⇒ 算 **11-20**；
     *
     * ⇒ ⇒ 按日期分组 ⇒ **跨源同夜永远融不到一起** ⇒ ⇒ 库里落**两行**
     * ⇒ ⇒ 界面上「同一夜」出现**两遍**、时长看着像**重复计了**。
     *
     * ⚠ 而且**同一个来源自己的两段**也会被日期切开（夜里 **23:10–00:30 + 00:30–07:05**，
     * ⚠ 两段**相接**）⇒ 跨了本地午夜 ⇒ 按日期分成两夜 ⇒ 但它们其实**是同一夜**
     * ⇒ ⇒ 库里一行 ≠ 物理夜 ⇒ 界面上的「这一夜」被劈成两半）。
     * ⚠ **反面**：真的醒了一次（中间**有缺口**，例 23:10–00:30 + 01:00–07:05）
     * ⇒ ⇒ 连通分量口径**也会**分成两夜（⚠ 这是**有意的**：缺测区间不该假装在睡）
     * ⇒ ⇒ 界面按「醒来时刻落在哪天」归属 ⇒ 两段都落在同一天 ⇒ 用户看到的是
     * **一条时间轴上的两段**，不是「两个夜晚」。
     *
     * ## ⭐⭐ 本函数是**全仓唯一**的分夜入口
     *
     * ⚠ **生产侧的分夜口径 = 时间连通分量**（见 [groupByConnectedComponent]）；
     * ⚠ **解析层**（`driver/huawei/sleep/`）只负责**字节级解析**，**不再做日级聚合**
     * ⇒ ⇒ 两边**不再有第二套口径**。
     *
     * ## ⭐ 夜的各字段怎么来
     *
     * | 字段 | 取值 |
     * |---|---|
     * | [SleepNight.localDate] | **分量首段起点**的本地日期（⚠ 既有归属口径不变：按「开始时刻」归属） |
     * | [SleepNight.fallAsleepAtMs] | 分量首段起点 |
     * | [SleepNight.wakeUpAtMs] | 分量末段终点（⚠ 取**各段终点的最大值** ⇒ 分段重叠时也准） |
     * | [SleepNight.totalSleepMs] | **该分量各段时长之和**（⚠ **不是**首尾跨度 ⇒ 中间空档不计时） |
     * | [SleepNight.segments] | 该分量的段（**按起点升序**） |
     *
     * ## ⚠ 没有合法段 ⇒ 返回**空列表**（**不产出空夜**）
     *
     * ⚠⚠ **为什么**：区间读法（`nightsOverlapping`）**永远命中不到没有区间的行**
     * ⇒ ⇒ 产出空夜 = 往库里塞**永远读不出来的死行**（⇒ 界面读不到、但库里占着行数）。
     *
     * @param segments 分段（⚠ **可乱序** ⇒ 内部排序 ⇒ 结果与输入顺序无关）。
     * @param sourceId 来源 wire 串。
     * @param sourceName 来源显示名快照（可空）。
     * @param tzOffsetMinutes 时区偏移（可注入；⚠ **不读系统默认时区**）。
     * @return 夜列表（按**分量首段起点**升序；`localDate` = 分量首段起点的本地日期）。
     */
    fun groupByConnectedComponent(
        segments: List<SleepSegment>,
        sourceId: String,
        sourceName: String? = null,
        tzOffsetMinutes: Int,
    ): List<SleepNight> {
        // ⚠ **非法段（0 / 负长）剔掉** ⇒ 既不占时间轴、也不该单独撑起一夜
        val valid = segments.filter { it.isValid }
        if (valid.isEmpty()) return emptyList()
        // ⚠ **排序键钉死**（起点 ⇒ 终点）⇒ ⇒ 与输入顺序无关（⚠ 段可乱序 ⇒ 内部排序）
        val ordered = valid.sortedWith(compareBy<SleepSegment>({ it.startMs }, { it.endMs }))
        // ⚠ **时间连通分量**（重叠或相接 ⇒ 同一分量 ⇒ 同一夜）
        val components = ArrayList<List<SleepSegment>>()
        var current = ArrayList<SleepSegment>()
        var reach = Long.MIN_VALUE
        for (segment in ordered) {
            // ⚠ **新分量**的判据：这一段的开始**晚于**当前分量的最远结束（⇒ 中间有**空档**）
            if (current.isNotEmpty() && segment.startMs > reach) {
                components += current
                current = ArrayList()
                reach = Long.MIN_VALUE
            }
            current += segment
            reach = maxOf(reach, segment.endMs)
        }
        if (current.isNotEmpty()) components += current
        // ⚠ 分量天然按**首段起点**升序（⚠ 上面已经排过序）⇒ ⇒ 输出顺序确定
        return components.map { component ->
            // ⚠ 造夜走 [SleepNight.of]（**唯一口径**：剔非法段 + 排序 + 由分段推导入睡/醒来/总时长）
            SleepNight.of(
                localDate = localDateOf(component.first().startMs, tzOffsetMinutes),
                segments = component,
                sourceId = sourceId,
                sourceName = sourceName,
            )
        }
    }

    /**
     * **归并相邻的同阶段段**（**落库前**的那一步）—— 纯函数（⇒ 可 JVM 单测）。
     *
     * ## ⭐ 为什么要有这一步
     *
     * ⚠⚠ **多源融合的输出是「切片」**（每个阶段边界一片）⇒ ⇒ 相邻的**同阶段**片会连成好几片
     * ⇒ ⇒ **段表行数 = 片数** ⇒ ⇒ 不归并 ⇒ **段表膨胀**（⚠ 一夜几十片 ⇒ 几十行）。
     *
     * ⚠⚠ **为什么「保留切片痕迹」这个理由在存储层站不住**：
     * ⚠ 段表**没有 origin 列** ⇒ ⇒ 切片痕迹进了库**根本没人看得到**
     * ⇒ ⇒ 「可回溯」是**空头支票** ⇒ ⇒ 只在**融合域内**保留切片的精度，
     * ⇒ ⇒ 落库前**归并**（⚠ 只合并**同阶段**的相邻片 ⇒ **阶段时间线一点没丢**）。
     *
     * ## ⚠ 归并的判据（两个都要满足）
     *
     * 1. ⚠ **首尾相接**（前一段的结束 = 后一段的开始 ⇒ 中间**没有空档**）；
     * 2. ⚠ **阶段相同**（⚠ 两个「没有阶段」也算相同 ⇒ 表侧那一段照归并）。
     *
     * ⚠ **中间有空档** ⇒ **不归并**（⚠ 空档 = 两次醒来 ⇒ 醒着 ⇒ 不该连成一段）。
     *
     * @param segments 分段（⚠ 可以乱序 ⇒ 内部按开始时刻排序）。
     * @return 归并后的分段（⚠ **时间升序**；⚠ 输入为空 ⇒ 空列表）。
     */
    fun compactAdjacentSameStage(segments: List<SleepSegment>): List<SleepSegment> {
        if (segments.isEmpty()) return emptyList()
        val ordered = segments.sortedBy { it.startMs }
        val result = ArrayList<SleepSegment>(ordered.size)
        for (segment in ordered) {
            val last = result.lastOrNull()
            // ⚠ **相邻**（首尾相接 ⇒ 中间没有空档）**且同阶段** ⇒ 合成一段
            if (last != null && last.endMs == segment.startMs && last.stage == segment.stage) {
                result[result.lastIndex] = last.copy(endMs = segment.endMs)
            } else {
                result += segment
            }
        }
        return result
    }
}
