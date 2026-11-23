package com.gohiking.core.data.arbitration

import com.gohiking.core.database.entity.HealthSampleEntity
import com.gohiking.core.wearable.arbitration.ArbitrationOutput
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.GranularitySettings
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.finestGranularityMsOf
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample

/**
 * **常态落库行**（PRD `F-WEAR-42`「落库只存聚合行」；DEV §9.3 **D-115** ⑦）。
 *
 * ## 它保证什么
 *
 * ⚠ **窗口起止必填** —— 库里那一行 = **一个窗口的聚合结果** ⇒ 必须带
 *   `windowStartMs` / `windowEndMs`（⚠ 审查修复：STD-6-10 —— **成对**才有意义，缺一不落）：
 * - 界面按**窗口**切段（缺测处断线）⇒ 没有窗口信息就切不出来；
 * - 「这一行代表多长时间」只有窗口能回答（PRD `F-WEAR-40`）。
 *
 * ⚠ `minValue` / `maxValue` **只对均值窗口有意义**（其它口径为 null —— 那是「不适用」，
 *   **不是**「缺测」，别当缺失看）；`sampleCount` = 窗口内参与聚合的样本条数。
 *
 * ⚠ **原始样本行不落库** —— 原始样本只作聚合输入（`F-WEAR-42`）⇒
 *   行数 = **窗口数**，**不是样本数**（60 条分钟样本 ⇒ 30 分钟窗口 ⇒ 2 行）。
 *
 * ## 为什么把这一层**抽成纯函数**
 *
 * ⚠ 落库的**形状**（窗口列非空、行数 = 窗口数）是 PRD 红线 ⇒ 必须有单测钉死；
 *   而落库原本写在 [com.gohiking.core.data.impl.health.HealthRepositoryImpl] 里
 *   （要 Context / Room ⇒ **测不了**）⇒ 抽到这里（**纯逻辑、零 Android 依赖**）
 *   ⇒ **生产与单测共用同一处** ⇒ 形状不会被改坏。
 */

/**
 * **出口值 ⇒ 落库行**（⚠ **只有窗口行才落库**）。
 *
 * ⚠ **结构上**保证「落库只存聚合行」（PRD `F-WEAR-42`）：
 *   没有窗口列的值（原始样本）⇒ **返回 null** ⇒ 落不进来 ⇒
 *   库里**不可能**出现「窗口列为 NULL 的常态行」。
 *
 * ⚠ 审查修复：STD-6-10 —— **窗口起止必须成对齐全**：
 *   `windowStartMs` 与 `windowEndMs` **缺一 ⇒ 不落库**（返回 null）。
 *   ⇒ 库里**不可能**出现「只有窗口起点、没有窗口终点」的半截窗口行
 *   （那一行代表多长时间就说不清 ⇒ 界面按窗口切段会切错）。
 *
 * @return 落库行；**不是窗口行 / 窗口起止不成对 / 没有可用值 ⇒ null**（**绝不写 0 冒充**，PRD 红线）。
 */
fun HealthSample.toAmbientRow(): HealthSampleEntity? {
    // ⚠ 非窗口行 ⇒ 不落库（F-WEAR-42：原始样本只作聚合输入）
    val windowStart = windowStartMs ?: return null
    // ⚠ 审查修复：STD-6-10 —— 窗口起止**必须成对**（缺一 ⇒ 半截窗口 ⇒ 不落）
    val windowEnd = windowEndMs ?: return null
    val windowValue = value ?: return null
    return HealthSampleEntity(
        tripId = null, // 常态行：不挂行程（删行程不会动它）
        capability = capability.wire(),
        // ⚠ **时间戳 = 窗口起点**（窗口内的值代表整段 ⇒ 用起点对齐「按天分组」）
        timestamp = windowStart,
        value = windowValue,
        sourceId = sourceId,
        sourceName = sourceName,
        // ⚠⚠ **窗口起止必填**（这就是「只存聚合行」的形状）
        windowStartMs = windowStart,
        windowEndMs = windowEnd,
        // ⚠ 最高 / 最低**只对均值窗口有意义**（其它口径为 null —— 不是缺测，别当缺失看）
        minValue = minValue,
        maxValue = maxValue,
        sampleCount = sampleCount,
    )
}

/**
 * **常态落库的计算器**（`:core:data` 编排层）—— 样本进、**仲裁出口值**出。
 *
 * ## 它是「常态落库必须经窗口聚合」这条口径的**唯一出处**
 *
 * ⚠ 常态落库**只有这一条路** ⇒ 不存在「绕过聚合直接写原始行」的可能
 *   （PRD `F-WEAR-42`：落库只存聚合行）。
 * ⚠ 窗口大小 = **生效颗粒度**（[settings] + [scenario]）⇒ 用户改了颗粒度立即生效
 *   （⚠ 但**不重算历史**：已落库的行不动）。
 *
 * ## ⭐ 它内部就是**仲裁出口**（PRD `F-WEAR-48` ①）
 *
 * ⚠ **落库与界面出口共用同一个出口** ⇒ 界面看到的值与落库的值**永远一致**
 *   （DEV §9.3 **D-115** ⑥「同一出口」）。
 *
 * ⚠ 纯逻辑（零 Android 依赖）⇒ 可 JVM 单测。
 *
 * @property settings 颗粒度设置（缺省 = 该场景的缺省表）。
 * @property scenario 场景套（`SPORT` 记录进行中 / `AMBIENT` 常态采集）。
 */
class AmbientRowPlanner(
    private val settings: GranularitySettings = GranularitySettings(),
    private val scenario: GranularityScenario = GranularityScenario.AMBIENT,
) {

    /** **仲裁出口**（选源 → 按窗口聚合 → 出口）—— 落库与界面**共用**。 */
    private val output = ArbitrationOutput(settings, scenario)

    /**
     * 收一条样本 ⇒ **定稿**窗口 ⇒ **出口值**（0 或 1 条）。
     *
     * ⚠ **推流源的调度入口**（`F-WEAR-48` ①）：样本到达即合成 ⇒ **事件驱动**、不阻塞。
     */
    fun accept(
        metric: MetricClass,
        capability: HealthCapability,
        sourceId: String,
        sourceName: String?,
        value: Double?,
        measuredAtMs: Long,
    ): List<HealthSample> = output.accept(
        metric = metric,
        capability = capability,
        sourceId = sourceId,
        sourceName = sourceName,
        value = value,
        timestampMs = measuredAtMs,
    )

    /**
     * 当前**进行中**窗口的部分聚合 ⇒ 出口值（⚠ 界面必须标注「进行中」）。
     *
     * ⚠ **不落库** —— 进行中的窗口还没定稿（落库只收**定稿**窗口 ⇒ 不会重复落、不会覆盖）。
     */
    fun currentValue(
        metric: MetricClass,
        capability: HealthCapability,
        sourceId: String,
        sourceName: String?,
    ): HealthSample? = output.currentValue(metric, capability, sourceId, sourceName)

    /** 出口值 ⇒ **落库行**（⚠ 只有窗口行才落库 ⇒ 原始行结构上落不进来）。 */
    fun toRows(values: List<HealthSample>): List<HealthSampleEntity> =
        values.mapNotNull { it.toAmbientRow() }

    /**
     * **换颗粒度**（用户改了设置 ⇒ 对新数据立即生效）。
     *
     * ⚠ **不重算历史**：已落库的行**一律不动**（PRD `F-WEAR-41` ④）。
     */
    fun applySettings(newSettings: GranularitySettings) = output.applySettings(newSettings)

    /** 某指标**当前生效**的颗粒度（诊断 / 调度用）。 */
    fun granularityOf(metric: MetricClass): Granularity = output.granularityOf(metric)

    /**
     * **累计被丢弃的迟到样本数**（诊断用）。
     *
     * ⚠ 迟到样本 = 时刻早于当前窗口的样本 ⇒ 聚合器丢弃它（不混进当前窗口）。
     * ⚠ 这个计数**必须被露出来** —— 静默丢 = 数据看起来完整、其实是假的。
     */
    val droppedLateSamples: Int get() = output.droppedLateSamples

    /** **累计计数器回退次数**（`SUM_DELTA` ⇒ 上报值小于上一次；口径见 [ArbitrationOutput.counterResets]）。 */
    val counterResets: Int get() = output.counterResets

    /**
     * **常态取数的周期**（毫秒）= 该场景下**最细**的生效颗粒度（PRD `F-WEAR-48` ②）。
     *
     * ⚠ 用户改了某项指标的颗粒度 ⇒ 周期**自动**跟着走 ⇒ 取数节奏与输出口径**同一份**。
     */
    fun fetchIntervalMs(): Long = settings.finestGranularityMsOf(scenario)
}
