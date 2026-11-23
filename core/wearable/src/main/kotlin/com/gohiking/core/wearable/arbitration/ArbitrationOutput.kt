package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin

/**
 * **仲裁出口**（PRD v1.43 `F-WEAR-40`；PRD v1.47 **`F-WEAR-48` ①**；DEV §9.3 **D-115** ①⑥）。
 *
 * ## 它在链路里的位置
 *
 * ```
 * 多源候选 ──► [仲裁引擎：选源] ──► [仲裁出口：按窗口聚合] ──► 出口
 *                （哪个源）              （一个窗口一个值）        （展示 + 落库同一个出口）
 * ```
 *
 * ⚠ **先选源、再聚合** —— 聚合**只在该源内部**做（跨源平均 = `F-WEAR-27` 明令禁止的伪数据）。
 *
 * ## ⭐ 它是「输出颗粒度」对**推流源**生效的地方（`F-WEAR-48` ①）
 *
 * ⚠ **实时推流源**（戒指等 1 Hz 上报）⇒ **按颗粒度时长合成窗口数据**再交出去
 *   ⇒ 界面看到的**不是** 1 Hz 原始点，而是**一个窗口一个值**（与落库口径完全一致）。
 * ⚠ **按需查询源**（华为表）⇒ 取数**周期** = 颗粒度（见 [FetchSchedule]）⇒ 同样落到本出口。
 *
 * ## 出口给两种值（D-115 ⑥）
 *
 * - **定稿窗口**（[accept] 的返回值）—— 落库用它；
 * - **进行中窗口的部分聚合**（[currentValue]）—— 界面用它（⚠ **必须标注「进行中」**）。
 *
 * ⚠ **不编造**：窗口内没有可用值 ⇒ `value = null`（**绝不写 0 冒充**，PRD 红线）。
 * ⚠ 纯逻辑、零 Android 依赖、时间由参数传入 ⇒ 可 JVM 单测。
 *
 * @property settings 颗粒度设置（缺省 = 该场景的缺省表）。
 * @property scenario 场景套（`SPORT` 记录进行中 / `AMBIENT` 常态采集）。
 */
class ArbitrationOutput(
    settings: GranularitySettings = GranularitySettings(),
    private val scenario: GranularityScenario = GranularityScenario.SPORT,
) {

    /** 窗口聚合器（**只经它** ⇒ 出口值与落库行的形状由它保证）。 */
    private val aggregator = WindowAggregator(settings, scenario)

    /**
     * 收一条**已选源**的样本 ⇒ **定稿**窗口 ⇒ **出口值**（0 或 1 条）。
     *
     * ⚠ **推流源的调度入口**（`F-WEAR-48` ①）—— 样本到达即合成（**事件驱动**）：
     *   没有取数周期、**不阻塞**、不重试 ⇒ 表息屏 / 没数据都不影响别的链路。
     *
     * @param metric 数据类（归哪条仲裁规则 / 哪种聚合语义）。
     * @param capability 出口值用的能力（wire 值落库）。
     * @param sourceId 来源稳定标识（**聚合绝不跨源** ⇒ 必带）。
     * @param sourceName 来源显示名快照。
     * @param value 该源的取值；**null = 没报这个量** ⇒ 整条忽略（≠ 值是 0）。
     * @param timestampMs 样本时刻（设备时钟；已同步 ⇒ 可与墙钟对齐）。
     */
    fun accept(
        metric: MetricClass,
        capability: HealthCapability,
        sourceId: String,
        sourceName: String?,
        value: Double?,
        timestampMs: Long,
    ): List<HealthSample> =
        aggregator.accept(
            metric = metric,
            sourceId = sourceId,
            value = value,
            timestampMs = timestampMs,
        ).map { it.toOutputValue(capability, sourceName, inProgress = false) }

    /**
     * 当前**进行中**窗口的**部分聚合** ⇒ 出口值（**null = 没有进行中的窗口**）。
     *
     * ⚠⚠ **界面必须标注「进行中」**（D-115 ⑥）—— 部分值与定稿值**可能略有差异**
     *   （样本在窗口边界附近到达）⇒ 让用户以为那是最终值就是在骗人。
     * ⚠ 值 = 该窗口**至今**的聚合（率值取均值、可累加量取增量之和、设备属性取最后一个）。
     */
    fun currentValue(
        metric: MetricClass,
        capability: HealthCapability,
        sourceId: String,
        sourceName: String?,
    ): HealthSample? =
        aggregator.currentWindow(metric, sourceId)?.toOutputValue(capability, sourceName, inProgress = true)

    /**
     * **换颗粒度**（用户改了设置 ⇒ 立即对新数据生效）。
     *
     * ⚠ **不重算历史**：已落库的行**一律不动**（PRD `F-WEAR-41` ④）。
     */
    // 审查修复：STD-3-02 公开 API 必须显式声明返回类型
    fun applySettings(newSettings: GranularitySettings): Unit = aggregator.applySettings(newSettings)

    /** 某指标**当前生效**的颗粒度（诊断 / 调度用）。 */
    fun granularityOf(metric: MetricClass): Granularity = aggregator.granularityOf(metric)

    /**
     * **累计被丢弃的迟到样本数**（诊断用）。
     *
     * ⚠ 迟到样本 = 时刻早于当前窗口的样本 ⇒ 丢弃它（不混进当前窗口）。
     * ⚠ 这个计数**必须被露出来** —— 静默丢 = 数据看起来完整、其实是假的。
     */
    val droppedLateSamples: Int get() = aggregator.droppedLateSamples

    /**
     * **累计计数器回退次数**（`SUM_DELTA` 指标上报值小于上一次 ⇒ 视为计数器重置）。
     *
     * ⚠ 与 [droppedLateSamples] 同理：必须露出来。回退时**不计增量、绝不写负数**，
     *   但「这段没有增量」与「设备重置了计数器」是两件事 ⇒ 用计数说明后者。
     */
    val counterResets: Int get() = aggregator.counterResets

    /** 聚合窗口 ⇒ **出口值**（窗口五列齐全 ⇒ 界面能按窗口切段）。 */
    private fun AggregatedWindow.toOutputValue(
        capability: HealthCapability,
        sourceName: String?,
        inProgress: Boolean,
    ): HealthSample = HealthSample(
        capability = capability,
        value = value,
        // ⚠ **时刻 = 窗口起点**（这一行代表整段 ⇒ 与落库、按天分组同一口径）
        measuredAtMs = windowStartMs,
        receivedAtMs = windowStartMs,
        // ⚠ 出口不声称是实时流（保守取值）
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sourceId,
        sourceName = sourceName,
        windowStartMs = windowStartMs,
        windowEndMs = windowEndMs,
        minValue = min,
        maxValue = max,
        sampleCount = sampleCount,
        // ⚠⚠ **进行中标记**（界面必须据此标注「进行中」）
        inProgress = inProgress,
    )
}
