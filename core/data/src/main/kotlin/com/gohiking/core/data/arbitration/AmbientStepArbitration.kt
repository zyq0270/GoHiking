package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.ArbitrationOutcome
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceCandidate
import com.gohiking.core.wearable.arbitration.isFused
import com.gohiking.core.wearable.arbitration.toSampleSource
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin

/**
 * **常态链的步数仲裁**（PRD `F-WEAR-44` ⑫「颜色 = 数据来源」的前提：常态流程里要有**第二个源**）。
 *
 * ## 它解决什么
 *
 * ⚠ 常态落库链（[com.gohiking.core.data.impl.health.HealthRepositoryImpl]）原先**只有一个来源**
 *   （绑定的可穿戴设备）⇒ 真机库里每个能力都只有一行来源 ⇒ 健康页的图例**只有一条**。
 * ⇒ 本类把**手机计步器**（`core:location` 的既有计步链）接成**第二个候选源**，
 *   由仲裁层决定「对外唯一的那个值」（必带来源）。
 *
 * ## ⚠ 与「记录链」的**对齐点**（同一条链、不同接线）
 *
 * | | 记录链（`RecordingSession`） | 常态链（本类） |
 * |---|---|---|
 * | 手机计步的**链** | `StepSourceFactory.create(...)`（`core:location`） | **同一处**（`PhoneStepChain`） |
 * | 手机侧的**源身份** | `PhoneHealthSources.stepCounter(本地化名)` | **同一处** |
 * | 累计值 → 增量 | `SensorCounterStepSource` 自己取基准（级①） | **同一处**（不重算，D-37） |
 * | 设备重启回退 | 级①检出 `raw < lastRaw` ⇒ 出 `-1` ⇒ 不提交候选 | **同一处**（`-1` ⇒ 不提交候选） |
 * | 候选 → 仲裁 | `HealthArbitrationSession.submit(...)` | **同一处**（本类内部） |
 * | 落库 | 记录期缓冲（随行程落库） | 常态窗口聚合（`AmbientRowPlanner`） |
 *
 * ## ⚠ 三个关键取舍（**为什么**）
 *
 * ### ① 手机链**只记数、不触发仲裁**；仲裁**由设备样本触发**
 *
 * ⚠ 可穿戴设备是「**按需查询**型」：常态取数周期 = 生效颗粒度（缺省 **30 分钟**）
 *   ⇒ 设备的步数是**每 30 分钟一批**到；而手机计步器是**连续**的（一步一报）。
 *   若让手机的每一次上报都触发仲裁 ⇒ 融合出的「汇总值」会在两次设备上报之间
 *   **只跟着手机走** ⇒ 汇总曲线的**增量 ≈ 手机增量的一半**（两个数的中位数 = 均值）✗✠。
 * ⇒ 反过来：**只由设备的样本触发仲裁** ⇒ 每个融合值都落在「两源都有值」的时刻
 *   ⇒ 汇总曲线的增量 = 两源增量的中位数 ✓（口径正确）。
 *
 * ### ② 候选值**统一到同一个零点、同一区间**（两条链**同约定**）
 *
 * ⚠ **两条链的原生口径不一样**：
 * - **设备链**：报的是**累计值**（"今天走了 N 步" ⇒ 开机/跨零点以来的总数）；
 * - **手机计步链**：级①（`TYPE_STEP_COUNTER`）在**建链时取基准** ⇒ 吐的是
 *   **本场增量**（建链之后的步数）。
 * ⇒ 两个候选**不同量纲、不同区间** ⇒ 直接求中位数 = **拿两个不同的东西求中位数**
 *   ⇒ 出来的数毫无意义（fix-35 查实的「累加量禁止融合」域规则正是这个道理）。
 *
 * ⇒ ⇒ **本类在仲裁入口把两条链统一成同一种约定**：
 * **两个候选都是「自同一个锚点时刻算起的步数」（增量）** ⇒ 区间相同、量纲相同
 * ⇒ 中位数**才**是「两台设备对同一段时间步数的两个估计」的中位数 ✓。
 *
 * - **锚点 = 设备首次上报的那一刻**（两边都有读数的第一个时刻）；
 * - **设备的基准** = 锚点那一刻的累计值 ⇒ 设备候选 = 累计值 − 基准（**本场增量**）；
 * - **手机的基准** = **同一瞬间**手机的读数 ⇒ 手机候选 = 手机读数 − 基准（**本场增量**）。
 *
 * ⚠ 为什么锚点那一刻手机的读数是准的：手机计步链**每走一步就报一次**
 *   ⇒ 锚点前最后一次上报 = 锚点那一刻的读数（计数器只在迈步时变）⇒ **误差 ≤ 一步**。
 * ⚠ 锚点那一刻手机**没有读数**（链不可用 / 还没出数）⇒ **手机不参选**
 *   ⇒ **宁可不融合，也不融合一个口径对不齐的数**。
 *
 * ⚠ **聚合层不用改**：窗口聚合器（`SUM_DELTA`）对每个来源**各自**做「相邻两点的差」
 *   ⇒ 两条链进来的都是**单调递增**的增量流 ⇒ 聚合层**统一**转成窗口增量 ✓。
 *
 * ### ③ 常态链**不冻结源**（`freezeOnFirstValid = false`；见 [ambientArbitrationRules]）
 *
 * ⚠ 引擎的「首次锁定」是**记录期**语义（一场行程一个源，中途换源会让累计值跳变）。
 *   常态链是**长生命**的（进程级）⇒ 一旦锁在**第一个报数的人**身上（手机计步器建链即报）
 *   ⇒ **手表永远轮不上**（缺省行为被改掉）✗；
 *   而且锁定后引擎走 `frozenOutcome` ⇒ **融合永远不发生**（融合出的值根本进不了那条链）✗。
 * ⇒ 常态链改为**不冻结** ⇒ 切源由「类别偏好 + 掉线判定」决定 ⇒
 *   累计值跳变的顾虑由**聚合层**兜住（窗口聚合器按 (指标 × 来源) 分桶 ⇒ 换源 = 换一条曲线，不是跳变）。
 *
 * 纯逻辑（零 Android 依赖、时间由参数传入）⇒ 可 JVM 单测。
 *
 * @property phoneSource 手机计步器的**源身份**（显示名由调用方本地化后传入）。
 * @property rules 常态链生效的仲裁规则（由 [ambientArbitrationRules] 从设置解析而来）。
 */
class AmbientStepArbitration(
    private val phoneSource: DataSourceRef,
    rules: Map<MetricClass, ArbitrationRule>,
) {

    /** 仲裁会话（**只选源、不重算**；候选值由各自的既有链算好 ⇒ D-37）。 */
    private val session = HealthArbitrationSession(rules = rules)

    /** 并发保护（设备样本流与手机计步链在不同线程上提交）。 */
    private val lock = Any()

    /**
     * **锚点**（按设备源）：两条链**同区间**的那个起点。
     *
     * ⚠ 见类注释 ②：两个候选都必须是「自锚点算起的步数」⇒ 中位数才有意义。
     *
     * @property deviceRaw 锚点那一刻**设备**的累计值（⇒ 设备候选 = 累计 − 这个）。
     * @property phoneValue 锚点那一刻**手机链**的读数（**null = 那一刻手机没读数**
     *   ⇒ 口径对不齐 ⇒ **手机不参选**，宁可不融合）。
     */
    private data class Anchor(
        val deviceRaw: Double,
        val phoneValue: Double?,
    )

    /** 各设备源的锚点（设备源 id → 锚点）。 */
    private val anchors = mutableMapOf<String, Anchor>()

    /**
     * **手机计步器的最新读数**（`null` = 手机链不可用 / 还没报过）。
     *
     * ⚠ 见类注释 ①：手机链**只记数**，不触发仲裁。
     */
    private var phoneSteps: Double? = null

    /**
     * 换规则（用户在设置里改了「步数」的策略 ⇒ 立即对新数据生效）。
     *
     * ⚠ **不重建会话** ⇒ 已有的仲裁状态（生效源 / 切源时刻）保留 ⇒ 改设置不会让曲线乱跳。
     */
    fun applyRules(newRules: Map<MetricClass, ArbitrationRule>) {
        synchronized(lock) { session.applyRules(newRules) }
    }

    /**
     * **重置**（清空锚点 / 候选 / 仲裁状态）。
     *
     * ⚠ **什么时候用**：**手机计步链被重建**时（解绑后重新绑 ⇒ 链的零点变了）
     *   ⇒ 锚点必须重来 ⇒ 否则「本场增量」会算到一个**已经作废**的基准上。
     */
    fun reset() {
        synchronized(lock) {
            anchors.clear()
            phoneSteps = null
            session.reset()
        }
    }

    /**
     * **手机计步链报了一个读数**（只记数，**不触发仲裁**；见类注释 ①）。
     *
     * @param steps 手机计步链的读数；**`-1` = 该链不可用**（无传感器 / 无权限 / 设备重启回退）。
     */
    fun recordPhoneSteps(steps: Int) {
        synchronized(lock) {
            // ⚠ **-1 = 不可用**（**不是「0 步」**）⇒ 记成「没有读数」⇒ **不提交候选**
            //   ⇒ 绝不 0 冒充（PRD 红线）。
            phoneSteps = steps.takeIf { it >= 0 }?.toDouble()
            if (phoneSteps == null) {
                // ⚠ **不可用 ⇒ 立刻从候选池里移走** ⇒ 池子里不能留着它**之前**提交的值
                //   ⇒ 否则仲裁会拿一个已经失效的源去融合（出来的数是假的）。
                session.evict(MetricClass.STEPS, phoneSource.id)
            }
        }
    }

    /**
     * **设备步数样本** → 候选源 → 仲裁 → 出口。
     *
     * @param sample 设备样本（步数）。
     * @param source 设备侧的候选源身份（由 wire 串还原；**认不出来源 ⇒ 不参与仲裁**）。
     * @param nowMs 手机侧当前时刻。
     * @return 出口（值 + 来源 + 该不该落库）；**null = 本次没有候选**（不产出任何值）。
     */
    fun submitDeviceSample(
        sample: HealthSample,
        source: DataSourceRef?,
        nowMs: Long,
    ): AmbientStepResult? {
        if (source == null) return null
        // ⚠ 设备**没报值** ⇒ 不提交候选（绝不 0 冒充）。
        val raw = sample.value ?: return null
        val outcome = synchronized(lock) {
            // ⚠ 手机链此刻的最新读数（**在锁内读**；null = 不可用 / 还没报过）。
            val phone = phoneSteps
            // ⚠ **锚点** = 本设备源的**首次上报**那一刻 ⇒ 两条链从这里起算（同一区间）。
            //   ⚠ 那一刻手机的读数一并记下 ⇒ 手机候选与设备候选**区间相同**（类注释 ②）。
            val anchor = anchors.getOrPut(source.id.wire) {
                Anchor(deviceRaw = raw, phoneValue = phone)
            }
            // ⚠ 手机候选**先进池子**（**不触发仲裁**）⇒ 随后的设备候选一提交，池子里就有**两个来源**。
            val phoneCandidate = phone?.let { steps ->
                val base = anchor.phoneValue
                if (base == null) {
                    // ⚠ 锚点那一刻手机**没有读数** ⇒ 口径对不齐 ⇒ **不参选**
                    //   ⇒ **宁可不融合，也不融合一个口径不对的数**。
                    null
                } else {
                    SourceCandidate(
                        source = phoneSource,
                        // ⚠ 手机链吐的是**本场增量**（级①自取基准）⇒ 再扣掉锚点那一刻的读数
                        //   ⇒ 与设备候选**同一区间、同一量纲** ✓。
                        value = steps - base,
                        measuredAtMs = null, // 手机链没有设备时钟 ⇒ 落库时间戳用手机接收时间
                        // ⚠ 接收时间取**仲裁时刻**：计步器的读数**只在迈步时变** ⇒ 上一条读数就是此刻的读数
                        //   ⇒ 站着不动的人**不该**因为「超时报到」被判掉线（否则融合时有时无）。
                        receivedAtMs = nowMs,
                    )
                }
            }
            phoneCandidate?.let {
                session.record(metric = MetricClass.STEPS, candidate = it)
            }
            // ⚠ 设备候选：**累计值 → 本场增量**（锚点扣减；与手机候选同区间，见类注释 ②）。
            val deviceValue = raw - anchor.deviceRaw
            session.submit(
                metric = MetricClass.STEPS,
                candidate = SourceCandidate(
                    source = source,
                    value = deviceValue,
                    measuredAtMs = sample.measuredAtMs,
                    receivedAtMs = sample.receivedAtMs,
                ),
                nowMs = nowMs,
            )
        }
        return AmbientStepResult(
            sample = outcome.toExitSample(),
            shouldPersist = outcome.shouldPersist(submittedSourceId = source.id),
        )
    }

    /** 当前候选集（测试 / 诊断用；顺序 = 提交顺序）。 */
    fun candidates(): List<SourceCandidate> = session.candidatesOf(MetricClass.STEPS)

    /** 当前生效源（测试 / 诊断用）。 */
    fun activeSource(): DataSourceRef? = session.activeSource(MetricClass.STEPS)
}

/**
 * 一次常态步数仲裁的**出口**。
 *
 * @property sample 出口样本（能力 + 值 + 来源 + 时刻）；**null = 没有可用值**（**绝不 0 冒充**）。
 * @property shouldPersist 这一条**该不该落库**（见 [shouldPersist]）。
 */
data class AmbientStepResult(
    val sample: HealthSample?,
    val shouldPersist: Boolean,
)

/**
 * 这次仲裁的出口**该不该落库**。
 *
 * ⚠ **规则**：出口的来源 == 刚提交的那个源 ⇒ 落；出口的来源是**融合（汇总）源** ⇒ 落；
 *   否则 ⇒ **不落**。
 * ⚠ **为什么**：手机计步器是**连续**上报的（一步一报）⇒ 若每次都把出口值灌进窗口聚合器 ⇒
 *   缺省策略（手表优先）下，窗口的「样本条数」会被手机的提交次数**灌水**（几百条），
 *   而值其实还是手表的值 ⇒ 白白污染落库行。
 */
private fun ArbitrationOutcome.shouldPersist(submittedSourceId: DataSourceId): Boolean {
    val source = values.firstOrNull()?.source ?: return false
    return source.id == submittedSourceId || source.id.isFused
}

/**
 * 仲裁出口 ⇒ **可落库的样本**（能力 + 值 + 来源两列）。
 *
 * ⚠ 值不可用 ⇒ **null**（不产出样本 ⇒ 绝不 0 冒充）。
 * ⚠ 来源两列一律用 `DataSourceRef.toSampleSource()`（**唯一出处**）⇒ `sourceId` 必然是
 *   仲裁层的 wire 串（`KIND|vendorId|deviceId|channel`）。
 */
private fun ArbitrationOutcome.toExitSample(): HealthSample? {
    val value = values.firstOrNull() ?: return null
    val v = value.value ?: return null
    val source = value.source ?: return null
    val sampleSource = source.toSampleSource()
    return HealthSample(
        capability = HealthCapability.STEPS,
        value = v,
        measuredAtMs = value.measuredAtMs,
        receivedAtMs = value.receivedAtMs,
        // ⚠ 出口**不声称**是实时流（保守取值；与常态落库现有口径一致）。
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = sampleSource.sourceId,
        sourceName = sampleSource.sourceName,
    )
}
