package com.gohiking.core.wearable.arbitration

/**
 * **窗口聚合器**（PRD v1.43 §6.11.3.1 / DEV §9.3 **D-115**）。
 *
 * ## 它在仲裁链路里的位置
 *
 * ```
 * 多源候选 ──► [仲裁引擎：选源] ──► [窗口聚合器：按颗粒度聚合] ──► 出口
 *                （哪个源）              （一个窗口一个值）        （展示 + 落库同一个出口）
 * ```
 *
 * ⚠ **先选源、再聚合** —— 聚合器**只处理单个来源**的样本：
 * 跨源平均 = `F-WEAR-27` 明令禁止的伪数据（误差不独立，平均不降噪只增不可解释性）。
 *
 * ## 窗口大小**不是写死的**
 *
 * ⚠ 窗口长度 = **生效颗粒度**（[settings] + [scenario] 解析出来的档位）——
 *   界面改颗粒度 ⇒ 用 [applySettings] 换进来 ⇒ **只对新数据生效**（⚠ 不重算历史）。
 *
 * ## 窗口对齐：**墙钟**，不是「第一条样本起算」
 *
 * `窗口起点 = floor(时刻 / 窗口) × 窗口` ⇒ 同一时刻落在哪个窗口**是确定的**，
 * 与「谁先来」无关 ⇒ 两台设备 / 两条链各自上报时也不会切进不同的窗口。
 *
 * ## ⚠ 「进行中窗口」的两态
 *
 * - 窗口**未结束** ⇒ 界面显示**当前窗口的部分聚合**（[currentWindow]），随样本到来而变化；
 * - 窗口**结束**（来了更晚窗口的样本）⇒ 产出**定稿**行（[accept] 的返回值）。
 *
 * ⇒ 「展示与存储同一出口」成立（同一条聚合链路），同时不牺牲实时感。
 * ⚠ 部分值与定稿值**可能略有差异**（样本在窗口边界附近到达）⇒ 界面必须标注「进行中」。
 *
 * ## ⚠ `SUM_DELTA` 的基线**跨窗口延续**
 *
 * 可累加量（步数 / 爬升）报的是**累计值** ⇒ 窗口内取的是**相邻两点的差之和**。
 * ⚠ 基线**必须跨窗口延续**（用上一个窗口的最后一个值）——
 * 否则「1 分钟窗口、每分钟一条样本」时每个窗口只有 1 条样本 ⇒ 增量恒为 0 ⇒ **步数永远是 0**。
 * ⇒ 只有**全链路的第一条**样本没有基线（它的增量无从得知 ⇒ 计 0）。
 *
 * 纯逻辑、零 Android 依赖、时间**一律由参数传入**（不读系统时钟 ⇒ 可确定复现）。
 */
class WindowAggregator(
    // ⚠ @Volatile：换设置（[applySettings]）与收样本可能不在同一个线程上
    //   ⇒ 「整份替换一个不可变对象」要保证别的线程看得见（引用本身是原子的，缺的是可见性）。
    @Volatile private var settings: GranularitySettings = GranularitySettings(),
    private var scenario: GranularityScenario = GranularityScenario.SPORT,
) {

    /**
     * 用**已解析的生效配置**造一个聚合器（省掉「手动拼 [GranularitySettings]」这一步）。
     *
     * ⚠ 只带**颗粒度**（仲裁规则不参与聚合 —— 聚合发生在选源**之后**）。
     */
    constructor(config: EffectiveArbitrationConfig) : this(
        settings = config.toGranularitySettings(),
        scenario = config.scenario,
    )

    /** 各（指标 × 来源）的**当前窗口**状态。 */
    private val windows = mutableMapOf<WindowKey, WindowState>()

    /**
     * 各（指标 × 来源）**历史上**的最后一个值 —— `SUM_DELTA` 的**基线**。
     *
     * ⚠ **必须挂在 (指标 × 来源) 这一层，不能挂在窗口里** ——
     * 窗口一换就新建状态 ⇒ 基线随窗口一起没了 ⇒ 「1 分钟窗口、每分钟一条样本」
     * 时每个窗口只有 1 条样本 ⇒ 增量恒为 0 ⇒ **步数永远是 0**。
     */
    private val baselines = mutableMapOf<WindowKey, Double>()

    /**
     * **迟到样本计数**（时刻早于当前窗口起点 ⇒ 已丢弃）。
     *
     * ⚠ 暴露出来是为了让界面 / 日志能说明「这段时间的数据不全」，
     * 而不是**静默**丢掉（静默丢 = 数据看起来完整，其实是假的）。
     */
    var droppedLateSamples: Int = 0
        private set

    /**
     * 收一条样本，**必要时**产出上一个窗口的定稿行。
     *
     * @param metric 数据类。
     * @param sourceId 来源稳定标识（**聚合绝不跨源**）。
     * @param value 该源的取值；**null = 没报这个量** ⇒ 整条忽略（**不是**值是 0）。
     * @param timestampMs 样本时刻（epoch 毫秒；设备时钟已同步 ⇒ 可与墙钟对齐）。
     * @return 被**定稿**的窗口行（0 或 1 条；`NONE` 模式下会直接透传当前样本）。
     */
    fun accept(
        metric: MetricClass,
        sourceId: String,
        value: Double?,
        timestampMs: Long,
    ): List<AggregatedWindow> {
        // ⚠ null = 该源**没报**这个量（≠ 值是 0）⇒ 整条忽略，连窗口都不推进
        if (value == null) return emptyList()

        val mode = metric.aggregationMode
        // ⚠ `NONE`（睡眠）：一段而非连续流 ⇒ 按时间窗口切它没有意义 ⇒ 原样透传
        if (mode == AggregationMode.NONE) {
            val granularity = settings.granularityOf(metric, scenario)
            val windowStart = granularity.windowStartOf(timestampMs)
            return listOf(
                AggregatedWindow(
                    metric = metric,
                    sourceId = sourceId,
                    windowStartMs = windowStart,
                    windowEndMs = windowStart + granularity.windowMs,
                    value = value,
                    min = null,
                    max = null,
                    sampleCount = 1,
                ),
            )
        }

        val granularity = settings.granularityOf(metric, scenario)
        val windowStart = granularity.windowStartOf(timestampMs)
        val key = WindowKey(metric, sourceId)
        val current = windows[key]

        // ⚠ **迟到样本**：时刻落在**已经开过的窗口之前** ⇒ 丢弃并计数
        //   （并进当前窗口会污染聚合；静默丢弃又会让数据「看起来完整」）
        if (current != null && windowStart < current.windowStartMs) {
            droppedLateSamples++
            return emptyList()
        }

        // ⚠ **更晚的窗口** ⇒ 先把当前窗口定稿，再开新窗口
        if (current != null && windowStart > current.windowStartMs) {
            val finalized = current.toAggregated()
            val next = WindowState(
                metric = metric,
                sourceId = sourceId,
                windowStartMs = windowStart,
                windowEndMs = windowStart + granularity.windowMs,
                mode = mode,
            )
            windows[key] = next
            next.add(value, key, baselines)
            return listOf(finalized)
        }

        val state = current ?: WindowState(
            metric = metric,
            sourceId = sourceId,
            windowStartMs = windowStart,
            windowEndMs = windowStart + granularity.windowMs,
            mode = mode,
        ).also { windows[key] = it }
        state.add(value, key, baselines)
        return emptyList()
    }

    /**
     * 取**当前进行中窗口**的部分聚合（界面显示「近 30 分钟均值（进行中）」用）。
     *
     * @return 该（指标 × 来源）当前窗口的聚合视图；**没有进行中的窗口 ⇒ null**。
     */
    fun currentWindow(metric: MetricClass, sourceId: String): AggregatedWindow? =
        windows[WindowKey(metric, sourceId)]?.toAggregated()

    /**
     * 把**所有**进行中的窗口定稿并返回（⇒ 落库 / 收尾时用）。
     *
     * ⚠ 定稿后这些窗口**仍然保留**（再收样本会继续往同一个窗口里加）——
     * 要彻底清掉请调 [reset]。
     */
    fun finalizeAll(): List<AggregatedWindow> =
        windows.values.map { it.toAggregated() }.filter { it.value != null }

    /** 清空全部窗口状态（**逐场重建**：绝不跨场继承）。 */
    fun reset() {
        windows.clear()
        // ⚠ 基线也要清：跨场继承基线 ⇒ 上一场最后一个累计值会让本场第一段增量算错
        baselines.clear()
        droppedLateSamples = 0
    }

    /**
     * **换设置**（用户改了颗粒度 ⇒ 立即对新数据生效）。
     *
     * ## ⚠ 切换颗粒度**不重算历史**
     *
     * - **已落库的行**（上一场定稿的窗口）**一律不动** —— 它们是聚合结果，拆不回原始
     *   （PRD `F-WEAR-41` ④ / `F-WEAR-43`）；
     * - **进行中的窗口**：颗粒度变了 ⇒ 它的边界是按**旧**颗粒度算的 ⇒ 混进新窗口会算错
     *   ⇒ **丢弃**（它还没落库，丢了不丢历史）；
     * - ⚠ **`SUM_DELTA` 基线保留**：基线是**源自己的累计值**，与窗口大小无关
     *   ⇒ 保留才不会把「这一段走了多少」算错。
     *
     * @param newSettings 新的颗粒度设置（通常是解析出来的生效配置）。
     */
    fun applySettings(newSettings: GranularitySettings) {
        // ⚠ 先算「哪些指标的颗粒度变了」：没变的指标**窗口照旧**（不打断正在进行的窗口）
        val changed = MetricClass.entries.filter { metric ->
            settings.granularityOf(metric, scenario) != newSettings.granularityOf(metric, scenario)
        }
        settings = newSettings
        if (changed.isEmpty()) return
        // ⚠ 丢掉受影响指标的**进行中**窗口（边界已按旧颗粒度算 ⇒ 不能混）
        windows.keys.filter { key -> key.metric in changed }.forEach { windows.remove(it) }
    }

    /** 某指标**当前生效**的颗粒度（诊断 / 日志用）。 */
    fun granularityOf(metric: MetricClass): Granularity = settings.granularityOf(metric, scenario)

    /** 窗口状态的键（指标 × 来源）。 */
    private data class WindowKey(val metric: MetricClass, val sourceId: String)

    /**
     * 一个窗口的**累加状态**。
     *
     * ⚠ 这里**不存** `SUM_DELTA` 的基线 —— 基线挂在聚合器那一层（跨窗口延续），
     * 见 [WindowAggregator.baselines]。
     */
    private class WindowState(
        val metric: MetricClass,
        val sourceId: String,
        val windowStartMs: Long,
        val windowEndMs: Long,
        val mode: AggregationMode,
    ) {
        var count: Int = 0
        var sum: Double = 0.0
        var min: Double = Double.MAX_VALUE
        var max: Double = -Double.MAX_VALUE
        var latest: Double? = null
        var sumDelta: Double = 0.0

        fun add(value: Double, key: WindowKey, baselines: MutableMap<WindowKey, Double>) {
            count++
            sum += value
            if (value < min) min = value
            if (value > max) max = value
            latest = value
            when (mode) {
                AggregationMode.MEAN -> Unit
                AggregationMode.LATEST -> Unit
                AggregationMode.NONE -> Unit
                AggregationMode.SUM_DELTA -> {
                    // ⚠ 基线**跨窗口延续**（否则 1 分钟窗口 ⇒ 增量恒为 0 ⇒ 步数永远是 0）
                    val previous = baselines[key]
                    if (previous != null) {
                        sumDelta += value - previous
                    }
                    baselines[key] = value
                }
            }
        }

        fun toAggregated(): AggregatedWindow {
            val value: Double? = when (mode) {
                AggregationMode.MEAN -> if (count == 0) null else sum / count
                AggregationMode.LATEST -> latest
                AggregationMode.NONE -> latest
                // ⚠ `SUM_DELTA` 的值 = **增量之和**（不是累计值本身）
                AggregationMode.SUM_DELTA -> if (count == 0) null else sumDelta
            }
            // ⚠ 最高 / 最低**只对 `MEAN` 有意义**（累计值的「最高最低」没有解释力）
            val hasExtremes = mode == AggregationMode.MEAN && count > 0
            return AggregatedWindow(
                metric = metric,
                sourceId = sourceId,
                windowStartMs = windowStartMs,
                windowEndMs = windowEndMs,
                value = value,
                min = if (hasExtremes) min else null,
                max = if (hasExtremes) max else null,
                sampleCount = count,
            )
        }
    }
}
