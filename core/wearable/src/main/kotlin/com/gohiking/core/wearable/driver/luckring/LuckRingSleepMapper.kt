package com.gohiking.core.wearable.driver.luckring

import com.gohiking.core.wearable.domain.SleepSegment
import com.gohiking.core.wearable.domain.SleepStage

/**
 * **LuckRing 睡眠阶段码 → 领域睡眠结构**（[SleepStage] / [SleepSegment]）的映射。
 *
 * ⚠ **纯 Kotlin、零 Android 依赖** ⇒ 可 JVM 单测。
 *
 * ## ⭐ 本层**只**做两件事（其余一律不做）
 *
 * 1. **设备码 → 领域阶段**（[stageOf]）；
 * 2. **编解码层切好的区间 → 领域分段**（[segmentsOf] / [segmentsOfStages]）：
 *    **秒 → 毫秒** + **过滤非法段** + **按起点排序**。
 *
 * ⚠⚠ **「区间归属」规则不在本层** —— 它已经由 [LuckRingSleepParser] 做完了：
 * 区间 `(t_{i-1}, t_i]` 归 **`c_{i-1}`（前一个事件的码）**、**码 1 已折算为码 3**、**码 4 不产段**
 * ⇒ ⇒ 本层**不重写**这条规则（⇒ 免得两处口径漂移）。
 *
 * ## ⭐⭐ 落库粒度：**事件驱动（精确区间）**，**不是**分钟网格
 *
 * ⚠⚠ **为什么本源不落分钟网格**：
 *
 * 1. ⚠ **设备给的是「事件切换点」**（例 23:10:30 → 23:45:12）⇒ **分钟网格会丢掉每段头部 < 60 s
 *    的部分**，并**制造人为空洞**（相邻两段相接却落成 `[0,100s) + [120s,200s)` ⇒ 总时长偏少、
 *    入睡被推后、空档被界面读成「中途醒来」）⇒ ⇒ 这是**表侧分钟网格级落库的已知失真**
 *    （见 `docs/archive/代码审查整改核验报告-2026-11-21.md` §4.4）⇒ ⇒ **本源不复制该失真**；
 * 2. ⚠ **混合粒度是安全的**：[com.gohiking.core.wearable.domain.SleepNightMerger] 的融合是
 *    **按端点切片**的 ⇒ ⇒ 表侧（分钟网格）+ 戒指（精确区间）**混在一起也能正确切片择优**；
 * 3. ⚠ **精度无损**：事件切换点本身就是设备给的**最细粒度**事实 ⇒ 落到毫秒即可，无需二次近似。
 *
 * ## ⚠⚠ 本源的阶段是「**设备固件分期**」，**不是**我们自研的阈值分期
 *
 * ⚠ 回包每条 entry **只有 1 B 阶段码 + 4 B epoch 秒** ⇒ ⇒ **App 侧零阈值算法**
 * ⇒ ⇒ 阶段是**设备固件算出来的**（我们只是把它的码翻成我们的 [SleepStage]）
 * ⇒ ⇒ **不是** `driver/jring/sleep/RingSleepStageClassifier` 那种「手机侧阈值分期」。
 *
 * ## ⚠⚠ **永不产 [SleepStage.AWAKE]**
 *
 * ⚠ 固件的阶段码表里**没有「清醒」这一档**（码 4 是**会话终点事件**，不是阶段）
 * ⇒ ⇒ **绝不许**把「没睡着 / 醒了」编成清醒段（那是在编数据 ⇒ 仓库红线）。
 *
 * ## ⚠⚠ 码 5 的物理定义**待真机验证**
 *
 * ⚠ 码 5 在**三处证据**里都被称作 REM / 快速眼动，但**原厂常量名**是
 * `SLEEPDATA_SLEEP_MOVEMENT`（**体动**）⇒ ⇒ 两个说法**互相矛盾**
 * ⇒ ⇒ 本实现按 REM 落地（证据三处互证），但**物理定义待真机验证**（⚠ 真机上对一下体动 vs REM）。
 */
object LuckRingSleepMapper {

    /** 一秒 = 1000 毫秒（设备给的是 **epoch 秒**，领域层要的是 **epoch 毫秒**）。 */
    const val MILLIS_PER_SECOND: Long = 1000L

    /**
     * **设备阶段码 → 领域阶段**。
     *
     * | 设备码 | 语义 | 领域阶段 |
     * |---|---|---|
     * | `0` NONE（未定义） | **产段但阶段为 null**（保留时间覆盖，不编阶段） | `null` |
     * | `1` START（入睡标记） | **是事件不是阶段**；编解码层已折算成码 3 ⇒ 直接遇到则等价浅睡 | [SleepStage.LIGHT] |
     * | `2` DEEP | 深睡 | [SleepStage.DEEP] |
     * | `3` LIGHT | 浅睡 | [SleepStage.LIGHT] |
     * | `4` WAKEUP（会话终点） | **只终止会话，从不产段** | `null`（产段路径会**跳过**它） |
     * | `5` REM | REM / 快速眼动（⚠ 原厂常量名是「体动」⇒ **待真机验证**） | [SleepStage.REM] |
     *
     * ⚠ **码 0 与码 4 都返回 `null`** —— 但**含义完全不同**：
     * 码 0 是「**有时间覆盖、没有阶段**」（⇒ 段要**保留**）；
     * 码 4 是「**会话终点**」（⇒ 段要**跳过**）⇒ ⇒ 两者由 [segmentsOfStages] 分开处理。
     *
     * @param code 设备阶段码。
     * @return 领域阶段；⚠ **「没有阶段」= `null`**（⚠ 绝不兜底成浅睡 —— 那是在编数据）。
     */
    fun stageOf(code: LuckRingSleepCode): SleepStage? = when (code) {
        // ⚠ 码 0 = 未定义 ⇒ **产段但阶段缺省**（保留时间覆盖 ⇒ 不编阶段）
        LuckRingSleepCode.NONE -> null
        // ⚠ 码 1 = 入睡标记（**事件**）⇒ 编解码层已折算成码 3 ⇒ 直接遇到则等价浅睡
        LuckRingSleepCode.START -> SleepStage.LIGHT
        LuckRingSleepCode.DEEP -> SleepStage.DEEP
        LuckRingSleepCode.LIGHT -> SleepStage.LIGHT
        // ⚠ 码 4 = 会话终点（**事件**）⇒ **从不产段**（产段路径会跳过它）
        LuckRingSleepCode.WAKEUP -> null
        LuckRingSleepCode.REM -> SleepStage.REM
    }

    /**
     * **LuckRing 产得出**的阶段集合（⚠ **由 [stageOf] 推导**，不是手写常量）。
     *
     * ## ⭐ 为什么**推导**而不是手写
     *
     * - ⚠⚠ 手写一份 `{DEEP, LIGHT, REM}` ⇒ ⇒ **迟早**会与 [stageOf] 漂移
     *   （有人给某个码补了阶段 ⇒ 声明没跟上 ⇒ 图例**藏掉**了一档真实存在的数据）；
     * - ⇒ ⇒ 这里**遍历全部 [LuckRingSleepCode]**、把 [stageOf] 的**像集**收进来
     *   ⇒ ⇒ **产出逻辑变了 ⇒ 声明自动跟着变** ⇒ ⇒ 不可能漂移。
     *
     * ## ⚠ 当前取值 = {深睡, 浅睡, 快速眼动}（⚠ **无清醒**）
     *
     * - 【实证】固件码表里**没有「清醒」这一档**（码 4 = 会话终点事件 ⇒ 不是阶段）
     *   ⇒ ⇒ LuckRing **产不出清醒**；
     * - ⚠⚠【推断】码 5 的物理定义（REM vs 体动）**待真机核对**
     *   ⇒ ⇒ 这一档**带推断成分**（⚠ 真机对不上 ⇒ 这里会自动跟着变 ⇒ ⇒ 声明永远是真的）。
     *
     * ## ⚠ 这份集合**不是**「界面图例列哪几档」（⚠ 那是**读侧**按来源能力算的）
     *
     * ⇒ ⇒ 本集合是**声明的来源**（`SleepStageSupport` 的表引用它）
     * ⇒ ⇒ 界面那一侧还会**并上「这一晚实际有的阶段」**（⚠ 数据优先 ⇒ 声明过期也不会藏数据）。
     */
    val PRODUCIBLE_STAGES: Set<SleepStage> = LuckRingSleepCode.entries.mapNotNull { stageOf(it) }.toSet()

    /**
     * **整个载荷 → 领域分段**（把各会话的区间**摊平**）。
     *
     * ⚠ **本函数不判断会话是否闭合** —— 未闭合会话的**最后一段是假的**
     * （它的终点只是「最后一个事件时刻」，不是醒来时刻）⇒ ⇒ **落库请用
     * [com.gohiking.core.wearable.driver.luckring.LuckRingSleepAccumulator]**（它只采信已闭合会话）。
     *
     * @param payload 睡眠载荷（编解码层的解析结果）。
     * @return 领域分段（⚠ **按 `startMs` 升序**；⚠ 非法段已剔除；⚠ 码 4 的段已跳过）。
     */
    fun segmentsOf(payload: LuckRingSleepPayload): List<SleepSegment> =
        payload.sessions
            .flatMap { session -> segmentsOfStages(session.segments) }
            .sortedBy { segment -> segment.startMs }

    /**
     * **一层阶段区间 → 领域分段**（**秒 → 毫秒** + 过滤 + 排序）。
     *
     * ## ⭐ 三条过滤规则
     *
     * 1. ⚠ **码 4（醒来）产出的段一律跳过** —— 码 4 是**会话终点事件**，不是阶段
     *    （编解码层已保证不产段，这里**防御性**再跳一次 ⇒ 免得口径被动过之后漏出「清醒段」）；
     * 2. ⚠ **码 0（未定义）产出的段要保留**，阶段 = `null`
     *    （⚠ 保留时间覆盖、**不编阶段** ⇒ 界面走「降级形态」）；
     * 3. ⚠ **`endMs <= startMs` 的段丢弃**（零长 / 负长 = 非法 ⇒ 既不占时间轴、也不该撑起一夜）。
     *
     * @param stages 阶段区间（⚠ **可以乱序** ⇒ 内部按起点排序 ⇒ 结果与输入顺序无关）。
     * @return 领域分段（⚠ **按 `startMs` 升序**）。
     */
    fun segmentsOfStages(stages: List<LuckRingSleepStageSegment>): List<SleepSegment> =
        stages
            .mapNotNull { stage ->
                // ⚠ 码 4 = 会话终点 ⇒ **从不产段**
                if (stage.stageCode == LuckRingSleepCode.WAKEUP) return@mapNotNull null
                val startMs = stage.startSeconds * MILLIS_PER_SECOND
                val endMs = stage.endSeconds * MILLIS_PER_SECOND
                // ⚠ 非法段（零长 / 负长）⇒ 丢弃
                if (endMs <= startMs) return@mapNotNull null
                SleepSegment(
                    startMs = startMs,
                    endMs = endMs,
                    // ⚠ 码 0 ⇒ `stage = null`（**保留时间覆盖、不编阶段**）
                    stage = stageOf(stage.stageCode),
                )
            }
            .sortedBy { segment -> segment.startMs }
}
