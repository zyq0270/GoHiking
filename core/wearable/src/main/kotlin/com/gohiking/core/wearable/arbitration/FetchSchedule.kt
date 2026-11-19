package com.gohiking.core.wearable.arbitration

/**
 * **常态取数的调度**（PRD v1.47 `F-WEAR-48` ②「按需查询型设备：取数周期 = 颗粒度时长」；
 * 所有者裁定 2026-11-19：「取不到数据没事，那就按规则确定的数据颗粒度规则的时长，等待时间下次再取」）。
 *
 * ## 为什么要有它
 *
 * ⚠ **按需查询型设备**（华为表这类「连上后一次性拉历史」）**不推流** ⇒ 数据只能靠**周期性地拉**。
 * ⚠ **表息屏时业务命令一律不回包**（真机实测）⇒ 一次失败的取数会**白等** 3 块 × 8 s ≈ **24 s**
 *   ⇒ 若是「阻塞式重试到分钟级」，链路就被拖死、也拿不到任何数据。
 *
 * ⇒ **口径（本文件就是它的唯一出处）**：
 * 1. **取数周期 = 当前场景的生效「输出颗粒度」**（1 分钟 / 30 分钟）——
 *    颗粒度是用户可配的 ⇒ 周期跟着用户设置走（**一份口径**，D-37）；
 * 2. **取不到就等下个周期** —— 失败**不立刻重试**、也**不阻断**后续周期；
 * 3. **不编造数据** —— 取不到就是空着（界面按「无数据」显示）。
 *
 * ⚠ **纯逻辑、零 Android 依赖、时间一律由参数传入**（不读系统时钟）⇒ 可 JVM 单测钉死。
 */

/**
 * **取数周期**（毫秒）= 该场景下**最细**的生效颗粒度。
 *
 * ## 为什么取「最细」而不是某个指标的档位
 *
 * ⚠ 一次取数**拿全量**（所有能力一起拉）⇒ 周期由**最需要新鲜度**的那个指标决定
 *   ⇒ 取 min ⇒ 用户把某个指标调成 1 分钟 ⇒ 取数周期自动跟到 1 分钟 ✓。
 *
 * ⚠ **只看共享量**（`isDeviceProperty` 的电量 / 设备信息 / 睡眠**不算**）——
 *   它们是**慢变量**且缺省就是 1 分钟 ⇒ 算进来会让常态周期永远变成 1 分钟 ✗。
 *
 * @param granularities 某场景下每项指标的有效颗粒度。
 * @param scenario 场景套（**只用于空表时的兜底**）。
 */
fun fetchIntervalMsOf(
    granularities: Map<MetricClass, Granularity>,
    scenario: GranularityScenario = GranularityScenario.AMBIENT,
): Long {
    val shared = granularities.filterKeys { !it.isDeviceProperty }
    return shared.values.minOfOrNull { it.windowMs }
        ?: when (scenario) {
            GranularityScenario.SPORT -> Granularity.ONE_MINUTE.windowMs
            GranularityScenario.AMBIENT -> Granularity.THIRTY_MINUTES.windowMs
        }
}

/**
 * **当前场景有效颗粒度 ⇒ 取数周期**（毫秒）。
 *
 * ⚠ 这是「常态取数周期」的唯一口径入口（界面 / 编排层都读它）。
 */
val EffectiveArbitrationConfig.fetchIntervalMs: Long
    get() = fetchIntervalMsOf(granularities, scenario)

/**
 * 该场景下**最细**的生效颗粒度（毫秒）⇒ **常态取数的周期**。
 *
 * ⚠ 用户改了某项指标的颗粒度 ⇒ 周期**自动**跟着走（**一份口径**，D-37）。
 */
fun GranularitySettings.finestGranularityMsOf(scenario: GranularityScenario): Long =
    fetchIntervalMsOf(
        granularities = MetricClass.entries.associateWith { granularityOf(it, scenario) },
        scenario = scenario,
    )

/**
 * **常态取数的调度状态**（纯数据）。
 *
 * @property intervalMs 取数周期（毫秒）= 生效颗粒度。
 * @property plannedAtMs 本轮**计划**的时刻（墙钟）。
 */
data class FetchSchedule(
    val intervalMs: Long,
    val plannedAtMs: Long,
) {

    /**
     * 一次取数**结束**后的下一轮计划时刻。
     *
     * ⚠⚠ **不看成功与否** —— 失败照常推进 ⇒
     *   - 「取不到就等下个周期」✓（不立刻重试、不阻塞式重试到分钟级）；
     *   - 「取数失败**不阻断**后续周期」✓。
     *
     * @param finishedAtMs 本轮**结束**的时刻。
     * @param newIntervalMs 新的取数周期（默认沿用当前值）—— ⚠ **用户改了颗粒度 ⇒ 下一轮就生效**
     *   （周期与输出口径同一份，D-37）。
     */
    fun afterAttempt(
        finishedAtMs: Long,
        newIntervalMs: Long = intervalMs,
    ): FetchSchedule = copy(
        intervalMs = newIntervalMs,
        plannedAtMs = nextPlannedAtMs(plannedAtMs, newIntervalMs, finishedAtMs),
    )
}

/**
 * **下一轮的计划时刻**（**固定速率**推进；纯函数）。
 *
 * ⚠ 这一轮耗时**超过**一个周期 ⇒ **跳过已过期的**（不追赶、不堆积）
 *   ⇒ 表息屏白等 24 s 之后，不会把后面几轮挤在一起连着发。
 * ⚠ **失败与成功走同一条路**（参数里没有成功标志）⇒ 语义上就不可能「失败就不推进」。
 *
 * @param plannedAtMs 本轮**计划**的时刻。
 * @param intervalMs 取数周期（毫秒）；`<= 0` ⇒ 退化为「立刻再来一次」（防呆）。
 * @param finishedAtMs 本轮**结束**的时刻。
 */
fun nextPlannedAtMs(plannedAtMs: Long, intervalMs: Long, finishedAtMs: Long): Long {
    if (intervalMs <= 0) return finishedAtMs
    val elapsed = finishedAtMs - plannedAtMs
    // ⚠ 落后不足一个周期 ⇒ 就是下一轮；落后了 n 个周期 ⇒ 跳到第 n+1 个（不追赶）
    val missed = if (elapsed < intervalMs) 0L else elapsed / intervalMs
    return plannedAtMs + (missed + 1) * intervalMs
}

/**
 * ⭐ **纯函数入口**：**当前场景的有效颗粒度 ⇒ 下次取数的时间**。
 *
 * @param config 当前场景的有效配置（`resolveArbitrationConfig` 解析出来的那份）。
 * @param plannedAtMs 本轮**计划**的时刻。
 * @param finishedAtMs 本轮**结束**的时刻。
 * @return 下一轮的计划时刻（墙钟毫秒）。
 */
fun nextFetchAtMs(
    config: EffectiveArbitrationConfig,
    plannedAtMs: Long,
    finishedAtMs: Long,
): Long = nextPlannedAtMs(plannedAtMs, config.fetchIntervalMs, finishedAtMs)
