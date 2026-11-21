package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.ArbitrationEngine
import com.gohiking.core.wearable.arbitration.ArbitrationOutcome
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.ArbitrationState
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.DefaultArbitrationRules
import com.gohiking.core.wearable.arbitration.EffectiveArbitrationConfig
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceCandidate
import com.gohiking.core.wearable.arbitration.isDeviceProperty
import com.gohiking.core.wearable.arbitration.toHealthCapability
import com.gohiking.core.wearable.arbitration.toMetricClass
import com.gohiking.core.wearable.arbitration.toSampleSource
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample

/**
 * 记录期的**仲裁会话**（PRD `F-WEAR-22` / §6.11.3）：把「手机传感器链 + 可穿戴设备」的候选源
 * 喂进 [ArbitrationEngine]，选出**对外唯一的值**（必带来源）。
 *
 * ## 它做什么 / 不做什么
 *
 * - ✅ **只选源**：候选值由各自的既有链算好（步数 = `StepSourcePlan` 链、海拔 = `AltitudeFuser`、
 *   速度 / 配速 = GPS 链、心率 / 血氧 = 设备上报）⇒ 本类**不重算任何公式**（D-37）；
 * - ❌ **不混算、不平均**：多源并存时按缺省规则**选一个**（引擎内部只允许中位数融合，默认关）；
 * - ❌ **不写 0**：候选集为空 ⇒ 该数据类**没有输出**（`value = null`），绝不写 0 冒充。
 *
 * ## 状态
 *
 * 每个数据类各持一份 [ArbitrationState]（G7：一个类切源不牵动别的类）。
 * ⚠ **可累加量（步数 / 爬升）必须冻结源**（`freezeOnFirstValid`）：中途换源会让累计值跳变。
 * 状态**逐场重建**（`reset()`），绝不跨场继承 —— 否则上一场冻结的源会锁死下一场。
 *
 * 纯逻辑（零 Android 依赖）⇒ 可 JVM 单测。
 */
class HealthArbitrationSession(
    private val engine: ArbitrationEngine = ArbitrationEngine(),
    // ⚠ @Volatile：换规则（[applyRules]）与提交候选可能不在同一个线程上
    //   ⇒ 「整份替换一个不可变对象」要保证别的线程看得见（引用本身是原子的，缺的是可见性）。
    @Volatile private var rules: Map<MetricClass, ArbitrationRule> = DefaultArbitrationRules.rules,
) {

    /** 并发保护（设备样本流与手机链在不同线程上提交）。 */
    private val lock = Any()

    /** 各数据类的仲裁状态（跨次调用的记忆：生效源 / 冻结源 / 上次切源时刻）。 */
    private val states = mutableMapOf<MetricClass, ArbitrationState>()

    /** 各数据类的**候选源最新取值**（key = 数据类；value = 源 id → 该源当前的值）。 */
    private val candidates = mutableMapOf<MetricClass, LinkedHashMap<DataSourceId, SourceCandidate>>()

    /**
     * **只把候选记进候选池**，**不触发仲裁**。
     *
     * ## 为什么要这一条
     *
     * ⚠ 常态链里，手机计步器是**连续**上报的（一步一报），而可穿戴设备是**按需查询**的
     *   （常态取数周期 = 生效颗粒度，缺省 30 分钟）⇒ 若每次手机上报都触发仲裁，
     *   融合出的「汇总值」会在两次设备上报之间**只跟着手机走** ⇒ 汇总曲线的增量失真。
     * ⇒ 手机侧只**记数**（[record]），仲裁由**设备样本**触发（[submit]）⇒
     *   每个出口值都落在「两源都有值」的时刻。
     *
     * ⚠ 记进来的候选**不会自己生效** ⇒ 要让它参与仲裁，仍需由某个源再 [submit] 一次。
     *
     * @param metric 数据类。
     * @param candidate 候选源此刻的取值（`value = null` = 该源没报这个量，**≠ 值是 0**）。
     */
    fun record(metric: MetricClass, candidate: SourceCandidate) {
        synchronized(lock) {
            // 同一源只保留最新值（候选集 = 「此刻实际存在的源」）
            candidates.getOrPut(metric) { LinkedHashMap() }[candidate.source.id] = candidate
        }
    }

    /**
     * 提交一个候选源的取值，并**立即对该数据类仲裁一次**。
     *
     * @param metric 数据类（该值归哪条规则）。
     * @param candidate 候选源此刻的取值（`value = null` = 该源没报这个量，**≠ 值是 0**）。
     * @param nowMs 手机侧当前时刻（引擎**不读系统时钟** ⇒ 单测完全确定）。
     * @return 仲裁结果（值可能为 null = 无可用值）。
     */
    fun submit(metric: MetricClass, candidate: SourceCandidate, nowMs: Long): ArbitrationOutcome {
        val rule = requireNotNull(rules[metric]) { "缺省规则表里没有数据类 $metric" }
        synchronized(lock) {
            val pool = candidates.getOrPut(metric) { LinkedHashMap() }
            // 同一源只保留最新值（候选集 = 「此刻实际存在的源」）
            pool[candidate.source.id] = candidate
            val outcome = engine.arbitrate(
                metric = metric,
                candidates = pool.values.toList(),
                rule = rule,
                nowMs = nowMs,
                state = states[metric] ?: ArbitrationState(),
            )
            states[metric] = outcome.state
            return outcome
        }
    }

    /**
     * 提交一条**设备样本**（设备链 ⇒ 候选源）。
     *
     * - 能力 → 数据类：走 [toMetricClass]（**唯一映射**）；`UNKNOWN` ⇒ 不参与仲裁；
     * - 设备**声明了能力但没报值**（`value = null`）⇒ 提交一个「空值候选」⇒
     *   该数据类**没有输出**（**绝不 0 冒充**）；
     * - 设备属性（电量 / 设备信息）照常仲裁（`PER_DEVICE`：各设备各出各的），
     *   但**不作为样本落库**（见 [toHealthSamples]）。
     *
     * @param source 候选源身份（由 `DataSourceRef` 还原）；null ⇒ 本条**不参与仲裁**（无来源不编造）。
     */
    fun submitDeviceSample(
        sample: HealthSample,
        source: DataSourceRef?,
        nowMs: Long,
    ): ArbitrationOutcome? {
        val metric = sample.capability.toMetricClass() ?: return null
        if (source == null) return null
        return submit(
            metric = metric,
            candidate = SourceCandidate(
                source = source,
                value = sample.value,
                measuredAtMs = sample.measuredAtMs,
                receivedAtMs = sample.receivedAtMs,
            ),
            nowMs = nowMs,
        )
    }

    /**
     * 把某个候选源**从候选池里移走**（该源**不可用**了：断链 / 权限被收回 / 设备重启回退）。
     *
     * ⚠ **为什么不能只是「不再提交」**：候选池是「**此刻实际存在的源**」的快照
     *   ⇒ 一个源不可用了，它**之前**提交的值还留在池子里 ⇒ 仲裁还会拿它当候选
     *   ⇒ **拿一个已经失效的源去融合** ⇒ 出来的数是假的。
     * ⇒ 不可用 ⇒ **立刻移走** ⇒ 池子里只剩真正还在报值的源。
     *
     * @param metric 数据类。
     * @param sourceId 要移走的源（**稳定标识**，不是显示名）。
     */
    fun evict(metric: MetricClass, sourceId: DataSourceId) {
        synchronized(lock) {
            candidates[metric]?.remove(sourceId)
        }
    }

    /**
     * **换规则**（用户在设置里改了某个指标的策略 ⇒ 立即对新数据生效）。
     *
     * ⚠ **不重建会话** ⇒ 已有的仲裁状态（生效源 / 切源时刻 / 冻结源）**保留**
     *   ⇒ 改设置不会让曲线乱跳、也不会把「已经生效的源」忘掉。
     * ⚠ 规则表里**必须**仍有该数据类 ⇒ 否则 [submit] 会抛（缺省规则表覆盖全部数据类）。
     */
    fun applyRules(newRules: Map<MetricClass, ArbitrationRule>) {
        synchronized(lock) {
            rules = newRules
        }
    }

    /** 某数据类**当前生效的源**（null = 还没有过任何一次仲裁）。 */
    fun activeSource(metric: MetricClass): DataSourceRef? = synchronized(lock) {
        states[metric]?.activeSource
    }

    /** 某数据类的仲裁状态（测试 / 诊断用）。 */
    fun stateOf(metric: MetricClass): ArbitrationState = synchronized(lock) {
        states[metric] ?: ArbitrationState()
    }

    /** 某数据类当前的候选集（测试 / 诊断用；顺序 = 提交顺序）。 */
    fun candidatesOf(metric: MetricClass): List<SourceCandidate> = synchronized(lock) {
        candidates[metric]?.values?.toList().orEmpty()
    }

    /** 逐场重建：清空状态与候选集（绝不跨场继承冻结源）。 */
    fun reset() = synchronized(lock) {
        states.clear()
        candidates.clear()
    }

    companion object {
        /**
         * 按**生效配置**造一个会话（记录期用 `SPORT` 套）。
         *
         * ⚙ **调用点在 `:core:data` 的记录链**（`RecordingSession`）——
         *   ⚠ 审查修复：SPC-6-04 —— **已接上**：`RecordingSession` 用
         *   `settingsRepository.arbitrationConfig(GranularityScenario.SPORT)` 的生效配置建会话
         *   ⇒ 「运动套」的策略 / 优先级 / 滞回 / 冻结 / 融合**真正生效**（PRD `F-WEAR-41` ①③）。
         *
         * ⚠ 仲裁**只选源**、不聚合 ⇒ 这里只带**规则**（颗粒度由窗口聚合器消费）。
         */
        fun withConfig(config: EffectiveArbitrationConfig): HealthArbitrationSession =
            HealthArbitrationSession(rules = config.rules)
    }
}

/**
 * 仲裁输出 → **可落库的样本**（能力 + 值 + 来源两列）。
 *
 * 过滤规则（三条，都是 PRD 红线）：
 * 1. `value = null` ⇒ **不产出样本**（无源可用时输出空，**绝不写 0 冒充**）；
 * 2. **设备属性**（电量 / 设备信息）⇒ 不产出样本（F-WEAR-09：设备状态不是行程数据）；
 * 3. 手机侧派生量（气压 / 海拔 / 爬升 / 配速 / 速度）⇒ **没有**对应的 [HealthCapability]
 *    ⇒ 不作为 `health_sample` 的行（那些量各有既有的权威落点，D-37）。
 *
 * ⚠ 来源两列一律用 `DataSourceRef.toSampleSource()`（**唯一出处**）⇒ `sourceId` 必然是
 * 仲裁层的 wire 串（`KIND|vendorId|deviceId|channel`），不会拼错、也不会把同一来源拆成多组。
 *
 * @param transform 落库值的换算（默认原样）。用于**可累加量**把源自己的累计值换算成
 *   「本场增量」（步数：设备报的是累计值 ⇒ 不换算的话行程步数会离谱）。
 */
fun ArbitrationOutcome.toHealthSamples(
    transform: (DataSourceRef, Double) -> Double = { _, value -> value },
): List<ArbitratedHealthSample> =
    values.mapNotNull { value ->
        if (value.metric.isDeviceProperty) return@mapNotNull null
        val capability = value.metric.toHealthCapability() ?: return@mapNotNull null
        val v = value.value ?: return@mapNotNull null
        val source = value.source ?: return@mapNotNull null
        val sample = source.toSampleSource()
        ArbitratedHealthSample(
            capability = capability,
            value = transform(source, v),
            measuredAtMs = value.measuredAtMs,
            receivedAtMs = value.receivedAtMs,
            sourceId = sample.sourceId,
            sourceName = sample.sourceName,
        )
    }

/**
 * 一条**仲裁后的**样本（= 落库前的形态：能力 + 值 + 时间 + 来源两列）。
 *
 * @property measuredAtMs 设备侧时间；null = 无设备时钟（落库时间戳退回手机接收时间）。
 * @property receivedAtMs 手机侧接收时间（**降采样基准**用它）。
 */
data class ArbitratedHealthSample(
    val capability: HealthCapability,
    val value: Double,
    val measuredAtMs: Long?,
    val receivedAtMs: Long,
    val sourceId: String,
    val sourceName: String?,
)
