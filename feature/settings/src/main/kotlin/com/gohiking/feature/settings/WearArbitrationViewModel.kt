package com.gohiking.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gohiking.core.data.arbitration.arbitrationConfig
import com.gohiking.core.data.arbitration.resetArbitrationOverride
import com.gohiking.core.data.repository.HealthRepository
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.datastore.ArbitrationOverrideEntry
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.EffectiveArbitrationConfig
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.arbitration.SourcePreference
import com.gohiking.core.wearable.arbitration.isEditable
import com.gohiking.core.wearable.arbitration.isFusion
import com.gohiking.core.wearable.arbitration.resolveArbitrationConfig
import com.gohiking.core.wearable.arbitration.storageKey
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import com.gohiking.core.wearable.domain.DEFAULT_SLEEP_STAGE_PRIORITY
import com.gohiking.core.wearable.domain.EDITABLE_SLEEP_STAGES
import com.gohiking.core.wearable.domain.SleepStage
import com.gohiking.core.wearable.domain.sleepStagePriorityOf
import com.gohiking.core.wearable.domain.sleepStagePriorityWireOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 「数据仲裁」子页的状态（PRD `F-WEAR-39` / `F-WEAR-41`；DEV §9.3 **D-115** ⑧）。
 *
 * ## 它管什么
 *
 * - **两套场景**（`SPORT` 记录进行中 / `AMBIENT` 常态采集）**各自独立** ⇒ 改一套不动另一套；
 * - 每项指标（15 项）的**策略 / 优先级 / 滞回 / 输出颗粒度**都能单独改，也能**单项恢复缺省**；
 * - **设备属性族**（电量 / 设备信息 / 睡眠）**不可编辑**（模型层也挡住 ⇒ 界面不必再判断）。
 *
 * ## 口径只有一份
 *
 * - 生效值一律读 [EffectiveArbitrationConfig]（缺省表 + 该场景的覆盖）⇒ 界面显示的与
 *   仲裁 / 落库用的是**同一份**（D-37「一份口径」）；
 * - 「已改」标记以 [EffectiveArbitrationConfig.isOverridden] 为准（用户改回缺省**也算改过**）；
 * - **颗粒度只有两档**（1 分钟 / 30 分钟）——**没有「保留原始」**（`F-WEAR-43`）。
 */
class WearArbitrationViewModel(
    private val health: HealthRepository,
    private val settings: SettingsRepository,
) : ViewModel() {

    private fun write(tag: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                Timber.w(t, "仲裁设置写入失败 key=%s", tag)
            }
        }
    }

    /**
     * ⭐⭐ **睡眠阶段优先级**（⚠ 审查整改：**D-151**；**用户可排**）。
     *
     * ⚠ **为什么单独一个设置**（⚠ 不放在 `arbitration_` 前缀下）：
     *   阶段优先级**不分场景**（运动套 / 日常套用同一条）⇒ ⇒ 单独一个键。
     *
     * ⚠ **读侧挡不出的顺序会退回缺省**（`core:wearable` 的 [sleepStagePriorityOf]）
     *   ⇒ ⇒ **不编造**用户没排过的顺序（PRD 红线：不编数据）。
     */
    val sleepStagePriority: StateFlow<List<SleepStage>> = settings.settings
        .map { sleepStagePriorityOf(it.sleepStagePriority) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = DEFAULT_SLEEP_STAGE_PRIORITY,
        )

    /**
     * **把睡眠阶段的某一档上移一位**（⚠ 「上移」= 优先级提高 ⇒ 重叠时**它先被选中**）。
     *
     * ⚠ **已经是第一档 ⇒ 不动**（⚠ 没有「再上一位」这个位置）。
     * ⚠ **「睡眠中（深浅未分）」不参与排序**（⚠ 兜底档 ⇒ 恒最弱 ⇒ 恒在最后）。
     */
    fun moveSleepStageUp(index: Int) {
        val editable = sleepStagePriority.value.filter { it in EDITABLE_SLEEP_STAGES }
        if (index <= 0 || index >= editable.size) return
        val next = editable.toMutableList()
        val moved = next.removeAt(index)
        next.add(index - 1, moved)
        write("sleepStagePriority") {
            settings.setSleepStagePriority(sleepStagePriorityWireOf(next))
        }
    }

    /** 当前编辑的场景套（两套各自独立）。 */
    private val _scenario = MutableStateFlow(GranularityScenario.SPORT)
    val scenario: StateFlow<GranularityScenario> = _scenario.asStateFlow()

    /**
     * 当前场景下的**生效规则集**（缺省 + 覆盖）。
     *
     * ⚠ 切换场景 ⇒ 换一份 `arbitrationConfig` 流 ⇒ 读到的永远是**当前场景**的那份。
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val config: StateFlow<EffectiveArbitrationConfig> = _scenario
        .flatMapLatest { settings.arbitrationConfig(it) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = resolveArbitrationConfig(GranularityScenario.SPORT),
        )

    /**
     * **当前生效源**（指标 → 正在报这个数的来源）。
     *
     * ⚠ 取不到来源 ⇒ **没有这一项**（界面显示「暂无来源」）——
     *   来源描述的是「这个数哪来的」，没来源时**不编一个**（绝不写「未知来源」）。
     */
    val currentSources: StateFlow<Map<MetricClass, SampleSource>> = combine(
        health.connection,
        health.snapshot,
        health.history,
    ) { connection, snapshot, history ->
        collectCurrentSources(connection.state, snapshot, history)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** 切换场景套（两套互不影响）。 */
    fun setScenario(scenario: GranularityScenario) {
        _scenario.value = scenario
    }

    /** 改仲裁策略。 */
    fun setStrategy(metric: MetricClass, strategy: ArbitrationStrategy) {
        updateEntry(metric) { entry ->
            // ⚠ 选了融合策略（取中位数 / 取最大值 / 取最小值）就得同时**打开融合开关**
            //   ⇒ 否则引擎仍按「取第一个有数据的」跑，用户选了却没生效（= 界面在骗人）。
            if (strategy.isFusion) {
                entry.copy(strategy = strategy.name, fusionAllowed = true)
            } else {
                entry.copy(strategy = strategy.name)
            }
        }
    }

    /** 改来源优先级（类别偏好）。 */
    fun setSourcePreference(metric: MetricClass, preference: SourcePreference) {
        updateEntry(metric) { entry -> entry.copy(sourcePreference = preference.name) }
    }

    /** 改掉线判定时长（滞回，毫秒）。 */
    fun setSwitchDebounce(metric: MetricClass, debounceMs: Long) {
        updateEntry(metric) { entry -> entry.copy(switchDebounceMs = debounceMs) }
    }

    /** 改输出颗粒度（只有 1 分钟 / 30 分钟两档）。 */
    fun setGranularity(metric: MetricClass, granularity: Granularity) {
        updateEntry(metric) { entry -> entry.copy(granularity = granularity.name) }
    }

    /** **单项恢复缺省** = 删掉这一格（指标 × 场景）的覆盖；⚠ 另一套场景不动。 */
    fun resetMetric(metric: MetricClass) {
        val scenario = _scenario.value
        write("resetMetric") { settings.resetArbitrationOverride(metric, scenario) }
    }

    /**
     * **全部恢复缺省**（两套场景 × 15 项）。
     *
     * ⚠ 持久化层只有「整体清空」这一个入口（`resetArbitrationSettings`）⇒
     *   这一下会把**两套场景**一起清掉 ⇒ 界面在确认框里说清楚。
     */
    fun resetAll() {
        write("resetAll") { settings.resetArbitrationSettings() }
    }

    /**
     * **逐字段**改一项覆盖（⚠ 不是整项替换）。
     *
     * ## 为什么不能整项替换
     *
     * 整项替换会把**所有字段**都写成显式值 ⇒ 用户只改了颗粒度，策略 / 优先级也变成了
     * 「写死的值」（以后缺省表变了，这几项不会跟着变）⇒ 「已改」也就名不副实了。
     *
     * ⇒ 先读回**当前这一格**的原始条目，只把要改的那个字段换掉，其余原样带回
     *   （null 的字段 ⇒ 该字段沿用缺省，持久化层会把这个键删掉）。
     */
    private fun updateEntry(
        metric: MetricClass,
        transform: (ArbitrationOverrideEntry) -> ArbitrationOverrideEntry,
    ) {
        // ⚠ 设备属性族**不可编辑**（PRD F-WEAR-39 ④）—— 模型层也挡一道（`isEditable`）。
        if (!metric.isEditable) return
        val scenario = _scenario.value
        write(metric.storageKey) {
            settings.updateArbitrationEntry(
                metricKey = metric.storageKey,
                scenarioKey = scenario.storageKey,
                transform = transform,
            )
        }
    }
}

/**
 * 当前的**生效源**（指标 → 来源）。
 *
 * ## 数据从哪来
 *
 * - 心率 / 血氧 / 电量 ⇒ [HealthSnapshot] 里各自带的来源（与落库口径**同源**）；
 * - 其余能对应到设备能力的指标 ⇒ 会话内**最新一条样本**的来源
 *   （`HealthRepository.history` = 本次会话收到的样本，按能力分组）；
 * - 手机侧派生量（气压 / 海拔 / 爬升 / 配速 / 速度 / 步数）⇒ **手机侧的来源**
 *   （⚠ 审查修复：**SPC-7-10**）—— 按「**本机硬件 / 链路确实存在**」给
 *   （`snapshot.phoneSources`；⚠ 数据层给的，⚠ **不编**）。
 *   ⚠ 此前这些项**一律没有来源** ⇒ ⇒ 用户在仲裁页**看不到「这个数是谁给的」**
 *   ⇒ ⇒ 与 PRD `F-WEAR-39` ⑤ 不符。
 *
 * ## ⚠ 非 READY ⇒ 一律没有来源
 *
 * 未连接 / 连接中 / 断链重连时，设备侧的值都不可信（PRD §9.0.4）⇒ 来源同样不可信
 * ⇒ 一起清空（留着来源名会让人以为「现在有人在报」）。
 *
 * @param state 当前连接状态。
 * @param snapshot 实时快照（心率 / 血氧 / 电量 + 各自来源）。
 * @param history 会话内按能力分组的样本序列。
 * @return 指标 → 来源（**没有来源的指标不在表里**）。
 */
internal fun collectCurrentSources(
    state: DeviceConnectionState,
    snapshot: HealthSnapshot,
    history: Map<HealthCapability, List<HealthSample>>,
): Map<MetricClass, SampleSource> {
    // ⚠ 可信号由领域层给（唯一出处）
    if (!state.dataTrustworthy) return emptyMap()
    val out = LinkedHashMap<MetricClass, SampleSource>()
    // 样本流（会话内最新一条）
    for ((capability, samples) in history) {
        val metric = capability.toMetricClass() ?: continue
        val latest = samples.maxByOrNull { it.receivedAtMs } ?: continue
        // ⚠ 没有来源的样本（`unknown`）⇒ **不列**（不写「未知来源」这种断言）。
        if (latest.sourceId == UNKNOWN_SOURCE_ID) continue
        out[metric] = SampleSource(sourceId = latest.sourceId, sourceName = latest.sourceName)
    }
    // 快照（当前值）**覆盖**样本流 ⇒ 快照才是「此刻生效的那个源」
    snapshot.heartRateSource?.let { out[MetricClass.HEART_RATE] = it }
    snapshot.spo2Source?.let { out[MetricClass.SPO2] = it }
    snapshot.batterySource?.let { out[MetricClass.BATTERY] = it }
    // ⚠⚠ **审查修复：SPC-7-10** —— **手机侧派生量**的来源也列出来
    //   （PRD `F-WEAR-39` ⑤「必须显示『当前生效源』」⇒ 用户要能一眼看出「这个数是谁给的」）
    //   ⇒ ⚠ 这些项**在仲裁页是列出来的**（气压 / 海拔 / 爬升 / 配速 / 速度 / 步数）
    //   ⇒ ⇒ 此前它们**一律没有来源** ⇒ ⇒ 缺口。
    // ⚠ 顺序：放在最后 ⇒ **设备侧优先**（同键时设备侧覆盖手机侧）。
    out.putAll(snapshot.phoneSources)
    return out
}
