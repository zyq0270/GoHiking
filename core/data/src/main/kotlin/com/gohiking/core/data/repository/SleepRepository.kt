package com.gohiking.core.data.repository

import com.gohiking.core.wearable.domain.SleepNight
import com.gohiking.core.wearable.sleep.SleepStageSupport
import com.gohiking.core.wearable.sleep.sleepStageSupportOf
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

/**
 * **睡眠仓储**（落库通道；PRD `F-WEAR-44` ㉔）。
 *
 * ⚠ 审查修复：STD-6-08 —— 本接口**搬到 `repository/` 包**（DEV §2.1 明写
 *   「接口放 `:core:data` 的 `repository/` 包，实现放 `impl/`」；同轮的 `HealthRepository`
 *   就在 `repository/`）⇒ ⇒ 实现仍在 `impl/sleep/`（`SleepRepositoryImpl`）。
 *
 * ## ⭐ 为什么睡眠要走**独立通道**（而不是复用健康样本那条路）
 *
 * - `health_sample` 的形状是「能力 + 窗口 + **标量**值 + 行级来源」⇒ **装不下「一夜多段」**；
 * - 睡眠属 `MetricFamily.DEVICE_PROPERTY` ⇒ 现有落库出口
 *   （`HealthArbitrationSession.toHealthSamples()`）会把它**整批丢掉**；
 * - ⇒ ⇒ 本仓储就是睡眠的**那条独立通道**（表：`sleep_night` / `sleep_segment`）。
 *
 * ## ⭐⭐ 写入语义 = **替换**（不是追加）
 *
 * 去重键 = **(来源, 本夜首段起点)** ⇒ 同一来源的**同一觉**只应有一行。
 *
 * ⚠⚠ **为什么去重键不是「(归属日, 来源)」**：一天可以睡多次（夜里一觉 + 白天补一觉）
 *   ⇒ 旧键会把**同一天的第二觉整段吞掉**（数据丢失）
 *   ⇒ ⇒ 新键 = `(sourceId, fallAsleepAtMs)` ⇒ 「同一觉」被认成同一行（⇒ 替换），
 *   而「同一天的另一觉」**各存各的**（⇒ 不丢）。
 *
 * ## ⚠ 本层**不接驱动**
 *
 * 「从华为表取到睡眠 ⇒ 落库」那一段属于**下一条 lane**（驱动侧）⇒
 * ⇒ 本层只提供**入口**（[persist]）与**出口**（[nightsBetween] / [observeNightsBetween] /
 *   [nightsOverlapping] / [observeNightsOverlapping] / [nightsAt]）。
 *
 * @see SleepNightRecord
 */
interface SleepRepository {

    /**
     * **落一夜**（**替换**语义）。
     *
     * ## ⚠ 替换语义
     *
     * 同一 **(来源, 本夜首段起点)** 再写一次 ⇒ 库里**只有一夜**，且它的分段是**这一次**的
     * （旧的**先删掉**，不残留）。
     *
     * ## ⚠⚠ **没有合法段 ⇒ 不落库**
     *
     * 「一夜」的定义就是「**至少一个合法分段**」⇒ ⇒ 没有合法段就没有「一夜」可言
     * ⇒ ⇒ 落下来的只会是**死行**（区间读法永远读不到它 ⇒ 落它只是往库里塞垃圾）
     * ⇒ ⇒ 直接**不落**（⚠ 绝不许写 `fallAsleepAtMs = 0` 之类的哨兵值冒充）。
     *
     * @param night 要落的一夜（⚠ 内部的**非法段会被剔掉**、分段会按开始时刻排序
     *   ⇒ 落库与读回是同一口径）。
     * @param tzOffsetMinutes 落这一夜时的**时区偏移**（分钟，东八区 = `+480`）
     *   ⇒ ⚠ **必须由调用方给**：那是「落这一夜当时」的偏移 ⇒ 事后改时区也能还原那晚的本地时刻。
     */
    suspend fun persist(night: SleepNight, tzOffsetMinutes: Int)

    /**
     * 按**起始日范围**取夜（**闭区间**：含两端）。
     *
     * ## ⚠⚠ 这是「**起始日**」口径（历史列表用）
     *
     * - ⚠ 归属日 = **首段起点的本地日期** ⇒ 一觉 23:10 → 07:05 归在 **D-1**；
     * - ⇒ ⇒ 「界面看的是哪一天」**不能**用它来判（跨午夜的夜会漏）
     *   ⇒ ⇒ 那要用 [nightsOverlapping]（**区间**口径）。
     * - ⇒ 本方法**只**用于「历史列表 / 日历」这种**按起始日归档**的场景。
     *
     * @param start 起始归属日（含）。
     * @param end 结束归属日（含）。
     * @return 按 `(归属日 ASC, 来源 ASC, id ASC)` 排序的记录；没有 ⇒ 空列表。
     *
     * ## ⚠⚠ **同一天可能返回多条**
     *
     * ⇒ 一天可有多个夜（补觉）× 多个来源 ⇒ ⇒ **调用方要自己择一**
     *   （健康页取「**最新落库**」那条 ⇒ 按 [SleepNightRecord.updatedAtMs]）。
     * ⇒ ⇒ 本仓储**不做择一**（⚠ 择一是**口径**，归界面那一层 ⇒ 见「一份口径」原则）。
     */
    suspend fun nightsBetween(start: LocalDate, end: LocalDate): List<SleepNightRecord>

    /**
     * 按**起始日范围**观察夜（**闭区间**；睡眠页 / 日历的实时刷新用）。
     *
     * ⚠ 排序口径与 [nightsBetween] **完全一致** ⇒ 冷读与实时流不会打架。
     * ⚠ 同样是「**起始日**」口径（⚠ 跨午夜的夜要用 [observeNightsOverlapping]）。
     */
    fun observeNightsBetween(start: LocalDate, end: LocalDate): Flow<List<SleepNightRecord>>

    /**
     * 取与**时间窗口**有重叠的那些夜（**半开区间**：窗口 = `[windowStartMs, windowEndMs)`）。
     *
     * ## ⭐⭐ 为什么需要「区间」口径
     *
     * - 归属日是「**起始日**」⇒ 一觉 23:10 → 07:05 归在 **D-1**
     *   ⇒ ⇒ 按**归属日**查 **D** 那天**查不到**它（⇒ 界面会显示「昨晚明明睡了却查不到」）；
     * - ⇒ ⇒ 「这一觉落在哪一天」必须用**区间**判 ⇒ ⇒ 本方法才是**界面口径**。
     *
     * ⚠ **半开区间** ⇒ **边界相接**不算重叠（夜的结束 == 窗口的开始 / 夜的开始 == 窗口的结束
     *   ⇒ **不命中**）；⚠ 两个**完全相同**的区间则是**相交**的（交集非空）⇒ 命中。
     *
     * @param windowStartMs 窗口起点（含）。
     * @param windowEndMs 窗口终点（不含）。
     * @return 按 `(入睡时刻 ASC, 来源 ASC, id ASC)` 排序的记录；没有 ⇒ 空列表。
     */
    suspend fun nightsOverlapping(windowStartMs: Long, windowEndMs: Long): List<SleepNightRecord>

    /**
     * 与 [nightsOverlapping] **同一口径**的 Flow 版（睡眠页 / 日历的实时刷新用）。
     *
     * ⚠ 排序口径与 [nightsOverlapping] **完全一致** ⇒ 冷读与实时流不会打架。
     */
    fun observeNightsOverlapping(windowStartMs: Long, windowEndMs: Long): Flow<List<SleepNightRecord>>

    /**
     * 某个 **(起始日, 来源)** 的那些夜（⚠ **可能有多夜** ⇒ 返回 List）。
     *
     * ⚠⚠ **为什么不是「单条」**：新去重键下「一源一天可多夜」（夜里一觉 + 白天补一觉）
     *   ⇒ ⇒ 单条语义**失效** ⇒ ⇒ 要单条的话由调用方自己从 List 里挑
     *   （⚠ 那是**口径**，归界面那一层）。
     *
     * @param date 起始日（= 首段起点的本地日期）。
     * @param sourceId 来源的稳定标识（wire 串）。
     * @return 按 `(入睡时刻 ASC, id ASC)` 排序的记录；没有 ⇒ 空列表。
     */
    suspend fun nightsAt(date: LocalDate, sourceId: String): List<SleepNightRecord>
}

/**
 * **落库的一夜**（仓储对外的返回单元）。
 *
 * ## ⭐⭐ 为什么需要这个包装类（而不是直接返回 [SleepNight]）
 *
 * ⚠ **[SleepNight] 里没有时区偏移** ⇒ 而界面要渲染的是**「入睡 23:44」**这种**本地时刻**
 * ⇒ ⇒ 光有 epoch 毫秒，界面只能按**当前**时区去渲染
 * ⇒ ⇒ **那一晚的真实本地时刻就丢了**（用户改了时区 / 换了时区看历史 ⇒ 时刻全错）。
 *
 * ⇒ ⇒ 用本包装类把**那一夜的时区偏移**带出来 ⇒ 界面用 `fallAsleepAtMs + tzOffsetMinutes`
 *   还原「当时当地的入睡时刻」⇒ 历史不被时区变更篡改。
 *
 * ⚠ **不要**为此去改 `core:wearable` 的领域类型（那会牵动别的 lane）⇒ ⇒ 用包装类解决。
 *
 * @property night 这一夜（⚠ 分段已剔掉非法段并按开始时刻排序）。
 * @property tzOffsetMinutes 落这一夜时的时区偏移（分钟）。
 * @property updatedAtMs **本次落库时刻**（epoch 毫秒）—— ⚠ **只读投影**（原样透出
 *   `sleep_night.updatedAtMs` 这一列，⚠ **不改表、不改写入语义**）。
 *
 *   ## ⚠⚠ 为什么读路径需要它（多源择一）
 *
 *   库的**去重键 = (来源, 首段起点)** ⇒ **同一天可以有多条夜**（表一条、戒指一条；补觉再来一条）
 *   ⇒ ⇒ 而健康页**一行只画一夜** ⇒ ⇒ 必须有办法判断「哪一条是**最新落库**的」
 *   ⇒ ⇒ **落库时刻**就是那个信号（⚠ 与健康页其它指标「每个窗口选一行 ⇒ 最新落库那条赢」
 *   是**同一套口径**；⚠ 那边靠列表顺序代理，这里有**真的落库时刻** ⇒ 更准）。
 *
 *   ⚠ 默认值 `0L` 只为**兼容既有构造点**（老代码不传 ⇒ 拿不到落库时刻）
 *   ⇒ ⇒ 真正的实现（`SleepRepositoryImpl`）**一定会**把它填上。
 */
data class SleepNightRecord(
    val night: SleepNight,
    val tzOffsetMinutes: Int,
    val updatedAtMs: Long = 0L,
) {
    /**
     * **这一夜的来源「产得出」哪些阶段**（⚠ **能力声明**；⚠ **不落库** ⇒ 现算）。
     *
     * ## ⭐ 为什么是**计算属性**（而不是构造参数）
     *
     * - ⚠⚠ **不落库**（红线：不改 Room、不加迁移）⇒ ⇒ 由 `night.sourceId` **现场推导**
     *   ⇒ ⇒ **构造签名不变** ⇒ ⇒ 既有构造点**零改动**（⚠ 零 ripple）；
     * - ⇒ ⇒ **能力**跟着**来源**走 ⇒ ⇒ 来源换了 ⇒ 能力自动跟着换（⚠ 不会过期）。
     *
     * ## ⚠ 返回 `null` = **未知来源**（⚠ **不是**「一个都产不出」）
     *
     * - `null` ⇒ **查不到这个厂商的阶段能力声明** ⇒ ⇒ 调用方**必须**当成
     *   「**四档全可产**」（fail-safe ⇒ **一档都不灰**）
     *   ⇒ ⇒ 理由：判「不可得」是**有损**的（灰掉一档 ⇒ 用户以为那档不存在）；
     * - ⇒ ⇒ 而「产不出」是**另一个值**（空集）⇒ ⇒ 两者**不许混**。
     *
     * @see com.gohiking.core.wearable.sleep.SleepStageSupport 厂商 → 可产阶段的声明表
     */
    val stageSupport: SleepStageSupport?
        get() = sleepStageSupportOf(night.sourceId)
}
