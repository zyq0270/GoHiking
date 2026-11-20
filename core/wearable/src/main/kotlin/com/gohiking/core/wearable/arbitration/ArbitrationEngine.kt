package com.gohiking.core.wearable.arbitration

/**
 * 仲裁引擎（§4 / §5）—— **纯逻辑、零 Android 依赖**（不 import `android.*`，不依赖 `core:location`）。
 *
 * ## 时间一律由参数传入
 * 引擎内部**绝不**调用 `System.currentTimeMillis()` ⇒ 单测完全确定。
 *
 * ## 引擎只做「选源」，不碰任何计算公式
 * 既有链（`StepSourcePlan` / `AltitudeFuser` / GPS 速度配速链…）的**输出**作为「手机侧候选源」
 * 送进来（§0）⇒ 口径的唯一性由既有链保证，仲裁只保证「对外只有一个值」。
 *
 * ## 三条硬红线
 * - **G2 绝不做数值平均**：融合只允许**中位数 / 最大值 / 最小值**（且默认关）——
 *   三者**都不是算术平均**（中位数是统计学中位数，最大 / 最小是「择优」，不是「求和除以个数」）。
 *   ⚠ 融合产出的值**自成一个来源**（[FusedSource]）⇒ 界面图例能把「汇总」单列一条。
 * - **G4 无源可用时输出空**：**绝不 0 冒充**。
 * - **G7 规则按数据类独立生效**：一个类切源不牵动别的类（每个数据类各持一份 [ArbitrationState]）。
 */
class ArbitrationEngine {

    /**
     * 仲裁一次。
     *
     * ⚠ **睡眠不经过本引擎**（所有者裁定 2026-11-20）：睡眠走**区间仲裁**
     *   （`domain.mergeSleepNights`：区间切片 + 逐片择优 ⇒ 多源可融合）
     *   ⇒ 数值仲裁的 EXCLUSIVE（独占）语义**会丢掉第二个来源** ⇒ 与「多源睡眠要融合」直接冲突
     *   ⇒ ⇒ 缺省表里睡眠那一行是**历史占位**（它的标志位不生效）。
     *
     * @param metric 本次仲裁的数据类。
     * @param candidates 该数据类**当前实际存在**的候选源取值（可为空 ⇒ 输出空值）。
     * @param rule 规则（缺省取 [DefaultArbitrationRules]）。
     * @param nowMs 当前时刻（手机侧时间；**由调用方传入**，引擎不读系统时钟）。
     * @param state 上一次的状态（首次调用可省略）。
     * @return 仲裁结果 + **下一次**要用的状态 + 本次是否发生源切换。
     */
    fun arbitrate(
        metric: MetricClass,
        candidates: List<SourceCandidate>,
        rule: ArbitrationRule,
        nowMs: Long,
        state: ArbitrationState = ArbitrationState(),
    ): ArbitrationOutcome {
        require(rule.metric == metric) {
            "规则与数据类不匹配：rule.metric=${rule.metric}，metric=$metric"
        }

        // 锁定优先：freezeOnFirstValid 一旦锁定，整个记录期不回退（PER_DEVICE 不涉及锁定）
        val frozen = state.frozenSource
        if (rule.strategy != ArbitrationStrategy.PER_DEVICE &&
            rule.freezeOnFirstValid &&
            frozen != null
        ) {
            return frozenOutcome(metric, candidates, rule, nowMs, state, frozen)
        }

        return when (rule.strategy) {
            ArbitrationStrategy.PER_DEVICE -> perDeviceOutcome(metric, candidates, state)
            ArbitrationStrategy.EXCLUSIVE -> exclusiveOutcome(metric, candidates, rule, nowMs, state)
            // ⚠ 三种融合策略（取中位数 / 取最大值 / 取最小值）走**同一条**选源链
            //   ⇒ 差别只在「最后那一步怎么合并」（见 [sharedOutcome] 里的 fuse 分支）。
            ArbitrationStrategy.FALLBACK,
            ArbitrationStrategy.MEDIAN_FUSE,
            ArbitrationStrategy.MAX_FUSE,
            ArbitrationStrategy.MIN_FUSE,
            ->
                sharedOutcome(metric, candidates, rule, nowMs, state)
        }
    }

    // ---------------------------------------------------------------- 锁定

    /**
     * 已锁定（[ArbitrationRule.freezeOnFirstValid]）：只看锁定源，**不回退**。
     *
     * 锁定源掉线 ⇒ 输出**空值**（null），但仍保留锁定源作为来源（G4：不 0 冒充）。
     */
    private fun frozenOutcome(
        metric: MetricClass,
        candidates: List<SourceCandidate>,
        rule: ArbitrationRule,
        nowMs: Long,
        state: ArbitrationState,
        frozen: DataSourceRef,
    ): ArbitrationOutcome {
        val usable = candidates
            .firstOrNull { it.source.id == frozen.id }
            ?.takeIf { it.isUsable(rule.switchDebounceMs, nowMs) }
        val out = ArbitratedValue(
            metric = metric,
            value = usable?.value,
            source = frozen,
            measuredAtMs = usable?.measuredAtMs,
            receivedAtMs = usable?.receivedAtMs ?: nowMs,
        )
        val nextState = state.copy(
            activeSource = frozen,
            activeSourceLastDataAtMs = usable?.receivedAtMs ?: state.activeSourceLastDataAtMs,
        )
        return ArbitrationOutcome(ArbitrationResult.Single(out), nextState, switchEvent = null)
    }

    // ------------------------------------------------------- 设备属性（PER_DEVICE）

    /**
     * 设备属性族：**不合并、不回退**，每台设备各出各的（§3.3 / R4）。
     *
     * 「手表没电 ≠ 戒指有电」⇒ 跨设备回退等于谎报；两台设备的电量也**不可比**⇒ 不能融合。
     */
    private fun perDeviceOutcome(
        metric: MetricClass,
        candidates: List<SourceCandidate>,
        state: ArbitrationState,
    ): ArbitrationOutcome {
        val values = LinkedHashMap<String, MutableList<ArbitratedValue>>()
        val names = LinkedHashMap<String, String?>()
        candidates.forEach { candidate ->
            val key = candidate.source.deviceId ?: candidate.source.vendorId
            values.getOrPut(key) { mutableListOf() } += ArbitratedValue(
                metric = metric,
                value = candidate.value,
                source = candidate.source,
                measuredAtMs = candidate.measuredAtMs,
                receivedAtMs = candidate.receivedAtMs,
            )
            names.putIfAbsent(key, candidate.source.deviceName)
        }
        val groups = values.map { (key, groupValues) ->
            DeviceValueGroup(deviceKey = key, deviceName = names[key], values = groupValues)
        }
        return ArbitrationOutcome(ArbitrationResult.PerDevice(groups), state, switchEvent = null)
    }

    // ------------------------------------------------------------- 独占（EXCLUSIVE）

    /**
     * 独占：只有 priority[0] 有值才有输出，**不回退**。
     *
     * 「不回退」的含义：主源没值 ⇒ 输出 **null**，**不会**改用别的源。
     * 没有显式 priority 时沿用**已生效的源**（避免主源掉线后偷偷换成另一台设备）。
     */
    private fun exclusiveOutcome(
        metric: MetricClass,
        candidates: List<SourceCandidate>,
        rule: ArbitrationRule,
        nowMs: Long,
        state: ArbitrationState,
    ): ArbitrationOutcome {
        val ordered = orderCandidates(candidates, rule)
        val primaryId = rule.priority.firstOrNull()
            ?: state.activeSourceId
            ?: ordered.firstOrNull()?.source?.id
        val usable = candidates
            .firstOrNull { it.source.id == primaryId }
            ?.takeIf { it.isUsable(rule.switchDebounceMs, nowMs) }
        val source = candidates.firstOrNull { it.source.id == primaryId }?.source ?: state.activeSource
        val out = ArbitratedValue(
            metric = metric,
            value = usable?.value,
            source = source,
            measuredAtMs = usable?.measuredAtMs,
            receivedAtMs = usable?.receivedAtMs ?: nowMs,
        )
        val nextState = state.copy(activeSource = source ?: state.activeSource)
        return ArbitrationOutcome(ArbitrationResult.Single(out), nextState, switchEvent = null)
    }

    // ------------------------- 共享量（FALLBACK / MEDIAN_FUSE / MAX_FUSE / MIN_FUSE）

    /**
     * 共享量：按优先级取第一个**有值**且**未判定掉线**的源。
     *
     * 滞回（对外无感的关键）：
     * - [ArbitrationRule.switchDebounceMs]：连续无数据超过该时长才判定掉线 ⇒ 短暂断流**不切源**；
     * - [ArbitrationRule.minHoldMs]：切换后最少保持这么久才允许回切 ⇒ 旧源数据立刻回来也**不回切**
     *   （当前源已判定掉线时豁免保持时长，否则会被一个死源卡住）。
     */
    private fun sharedOutcome(
        metric: MetricClass,
        candidates: List<SourceCandidate>,
        rule: ArbitrationRule,
        nowMs: Long,
        state: ArbitrationState,
    ): ArbitrationOutcome {
        val ordered = orderCandidates(candidates, rule)
        val usable = ordered.filter { it.isUsable(rule.switchDebounceMs, nowMs) }

        val active = state.activeSource
        val activeCandidate = ordered.firstOrNull { it.source.id == active?.id }
        val activeLastDataAt = maxOf(
            state.activeSourceLastDataAtMs ?: Long.MIN_VALUE,
            activeCandidate?.receivedAtMs ?: Long.MIN_VALUE,
        )
        // 「掉线」判定：连续无数据超过 switchDebounceMs（G8：按数据类的上报节奏，不写死统一值）
        val activeOffline = active != null && nowMs - activeLastDataAt > rule.switchDebounceMs
        val holdElapsed = state.lastSwitchAtMs == null || nowMs - state.lastSwitchAtMs >= rule.minHoldMs

        val target = usable.firstOrNull()

        var chosen: SourceCandidate? = null
        var switched = false
        when {
            // 首次选源
            active == null -> {
                chosen = target
                switched = target != null
            }
            // 当前源仍然可用 ⇒ 保持
            target != null && target.source.id == active.id -> {
                chosen = target
            }
            // 需要换源：先过「掉线判定」，再过「最少保持时长」
            else -> {
                // ⚠ **类别偏好是「常驻的质量判定」，不是一次性抢跑判定** ⇒ 它**不受保持期限制**。
                // 滞回（minHoldMs）是为「**同类别**的两个源交错上报」设计的（防数值来回跳变）；
                // 而 SourcePreference 表达的是**谁更准**（手表戴在手腕上会加热气压计 ⇒ 手机气压计
                // 系统性更准）⇒ 更优类别一出现就应当立即生效。
                // ⚠ 不这样区分的后果：设备先报 1 秒 ⇒ 气压会被压住 120 s ⇒ 「手机优先」形同虚设，
                // 用户看到的是一段**系统性偏高**的读数（比抖一下更糟）。
                val preferred = target != null && preferenceRank(target.source, rule.sourcePreference) >
                    preferenceRank(active, rule.sourcePreference)
                val allowed = preferred || activeOffline || holdElapsed
                if (allowed) {
                    chosen = target
                    switched = target != null
                } else {
                    // 保持原源（此刻可能没有新鲜值 ⇒ 输出空值，绝不 0 冒充）
                    chosen = activeCandidate
                }
            }
        }

        val chosenUsable = chosen?.takeIf { it.isUsable(rule.switchDebounceMs, nowMs) }

        // 融合：默认关；开启时按**策略**取各源当前值的
        //   **中位数（MEDIAN_FUSE）/ 最大值（MAX_FUSE）/ 最小值（MIN_FUSE）**；
        //   不足 2 源 ⇒ 退化为「按优先级取」；⚠ 绝不做算术平均（G2）
        val fusedValues = usable.mapNotNull { it.value }
        val method = rule.strategy.fusionMethod
        val fuse = method != null && rule.fusionAllowed && fusedValues.size >= 2
        // ⚠ 融合结果（**值 + 身份**）**一起**算出来 ⇒ 值与来源**永远配得上对**
        //   （值走中位数 / 最大值 / 最小值，身份走同一个方法的融合源）。
        // ⚠⚠ 融合值**可以是 0**（例如手机报 0 步时取最小值）⇒ 用 **null** 判断
        //   「有没有融合值」，**绝不用 truthy / `== 0`**（那会把 0 当成「没融合」）。
        val fusedValue: Double? = if (fuse) method?.combineOf(fusedValues) else null
        val fusedSource: DataSourceRef? = if (fuse) method?.fusedSource else null
        val value = fusedValue ?: chosenUsable?.value

        // 报出的来源：优先是选中的源；选中源此刻无新鲜值时**保留它**（最后一次成功的源），
        // 不改报别的候选源（否则「对外只有一个源」的口径会被悄悄换掉）；
        // 连生效源都没有时，报**优先级最高的那个候选源**（它在，只是还没报值）
        val reportedCandidate = when {
            chosenUsable != null -> chosenUsable
            fuse -> usable.firstOrNull()
            else -> null
        }
        // ⚠⚠ **融合时报出的是「融合源」这个独立身份**（[FusedSource]），不是某一个贡献源：
        //   合并出来的那个数是**几个源共同产出的** ⇒ 挂在某个贡献源名下就是谎报来源
        //   （界面会把「3 个源的中位数」显示成「源 A 的值」⇒ 图例没法把「汇总」单列一条；
        //    所有者裁定 2026-11-19：「这个汇总值也算是来源的一种」）。
        //   ⚠ **身份跟着方法走**：中位数 = `FUSED|fused||median`（⚠ 已落库 ⇒ 一个字都不许改）、
        //     最大值 = `FUSED|fused||max`、最小值 = `FUSED|fused||min`。
        // ⚠ **只有 fuse 分支改**：FALLBACK / EXCLUSIVE / PER_DEVICE 的报出来源**一律不变**
        //   （融合身份**不是候选源**，绝不会进入选源 / 滞回 / 锁定那条链）。
        val reported = fusedSource
            ?: reportedCandidate?.source
                ?: chosen?.source
                ?: state.activeSource
                ?: ordered.firstOrNull()?.source
        val out = ArbitratedValue(
            metric = metric,
            value = value,
            source = reported,
            measuredAtMs = reportedCandidate?.measuredAtMs,
            receivedAtMs = reportedCandidate?.receivedAtMs ?: nowMs,
        )

        val nextActive = chosenUsable?.source ?: state.activeSource
        val nextLastDataAt = if (chosenUsable != null) {
            maxOf(state.activeSourceLastDataAtMs ?: Long.MIN_VALUE, chosenUsable.receivedAtMs)
        } else {
            state.activeSourceLastDataAtMs
        }
        var nextState = state.copy(
            activeSource = nextActive,
            activeSourceLastDataAtMs = nextLastDataAt,
            lastSwitchAtMs = if (switched) nowMs else state.lastSwitchAtMs,
            previousSource = if (switched) state.activeSource else state.previousSource,
        )
        // 首次锁定：第一次拿到有效值就把该源锁住（整个记录期不回退）
        // ⚠ 锁定的必须是**贡献源**（真实候选），不能是融合身份：
        //   融合身份**不是候选源** ⇒ 锁上去后 [frozenOutcome] 再也匹配不到任何候选
        //   ⇒ 整个记录期的值会被锁成空。
        //   （今天所有「首次锁定」的数据类都禁止融合 ⇒ 走不到这里；但这条约束要写死，
        //    别等哪天放开融合时踩坑。）
        val freezeTarget = chosenUsable?.source ?: reportedCandidate?.source
        if (rule.freezeOnFirstValid && state.frozenSource == null && value != null && freezeTarget != null) {
            nextState = nextState.copy(frozenSource = freezeTarget, frozenAtMs = nowMs)
        }

        val switchEvent = if (switched) {
            SourceSwitchEvent(
                metric = metric,
                fromSourceId = state.activeSourceId,
                toSourceId = chosen?.source?.id,
                atMs = nowMs,
            )
        } else {
            null
        }
        return ArbitrationOutcome(ArbitrationResult.Single(out), nextState, switchEvent)
    }

    // ------------------------------------------------------------------ 排序

    /**
     * 把候选源排成优先级序。
     *
     * - 显式 [ArbitrationRule.priority] 里的源**排最前**（按列表顺序）；
     * - 其余的按 [ArbitrationRule.sourcePreference] 的**类别偏好**排序
     *   ⇒ **不假定手机一定有某个源**（真机实测目标手机没有气压计）。
     *
     * 同一类别内按稳定标识排序 ⇒ 同样的输入永远得到同样的顺序（可测）。
     */
    internal fun orderCandidates(
        candidates: List<SourceCandidate>,
        rule: ArbitrationRule,
    ): List<SourceCandidate> {
        if (rule.priority.isEmpty()) {
            return sortByPreference(candidates, rule.sourcePreference)
        }
        val rest = LinkedHashMap<DataSourceId, SourceCandidate>()
        candidates.forEach { rest.putIfAbsent(it.source.id, it) }
        val ordered = ArrayList<SourceCandidate>(candidates.size)
        rule.priority.forEach { id -> rest.remove(id)?.let { ordered += it } }
        ordered += sortByPreference(rest.values.toList(), rule.sourcePreference)
        return ordered
    }

    /** 类别偏好排序（WEARABLE_ONLY 会**排除**手机侧候选：生理量的手机侧本就不是候选源）。 */
    private fun sortByPreference(
        candidates: List<SourceCandidate>,
        preference: SourcePreference,
    ): List<SourceCandidate> {
        val wearables = candidates.filter { it.source.kind == SourceKind.WEARABLE }.sortedBy { it.source.id.wire }
        val phones = candidates.filter { it.source.kind == SourceKind.PHONE_SENSOR }.sortedBy { it.source.id.wire }
        return when (preference) {
            SourcePreference.NONE -> candidates
            SourcePreference.WEARABLE_ONLY -> wearables
            SourcePreference.WEARABLE_FIRST -> wearables + phones
            SourcePreference.PHONE_FIRST -> phones + wearables
        }
    }

    /**
     * 源在当前**类别偏好**下的等级（数值越大越优先）。
     *
     * ## 为什么要有「等级」这个概念
     *
     * 规则里有两件**不同**的事，各自管不同的场景：
     *
     * - **[SourcePreference]（类别偏好）= 谁更准**（静态的质量判定）。
     *   气压 / 海拔 / 配速 / 速度 = 手机优先，理由是**手表戴在手腕上会加热气压计 ⇒ 读数系统性偏高**
     *   ⇒ 这是「哪个数是对的」，**不是**「谁先到」。
     * - **[ArbitrationRule.minHoldMs]（最小保持时长）= 同类别两个源交错上报时的防抖**。
     *   戒指与手表的心率上报周期错开 ⇒ 没有滞回就会数值来回跳变。
     *
     * ⇒ 二者的适用面不同：**滞回管同类别竞争，类别偏好管跨类别择优**。
     * 若把类别偏好也压上滞回，则「设备先报 1 秒」就能让手机优先失效 120 s
     * ⇒ 用户看到的是一段**系统性偏高**的读数（比数值抖一下更糟）。
     *
     * ⚠ `WEARABLE_ONLY` 下手机侧候选**根本不会进入排序**（见 [sortByPreference]）⇒ 这里的
     * 「0 分」只用于兜底，实际不会产生跨类别提升。
     */
    private fun preferenceRank(source: DataSourceRef, preference: SourcePreference): Int =
        when (preference) {
            SourcePreference.NONE -> 0
            SourcePreference.WEARABLE_ONLY -> if (source.kind == SourceKind.WEARABLE) 2 else 0
            SourcePreference.WEARABLE_FIRST -> if (source.kind == SourceKind.WEARABLE) 2 else 1
            SourcePreference.PHONE_FIRST -> if (source.kind == SourceKind.PHONE_SENSOR) 2 else 1
        }

    // ------------------------------------------------------------------ 工具

    /**
     * 该候选此刻**是否可用**：有值，且没被判定掉线。
     *
     * 掉线判定用 [ArbitrationRule.switchDebounceMs]（**按数据类的上报节奏**）。
     */
    private fun SourceCandidate.isUsable(switchDebounceMs: Long, nowMs: Long): Boolean {
        if (value == null) return false
        if (switchDebounceMs == ArbitrationRule.NEVER_EXPIRES_MS) return true
        return nowMs - receivedAtMs <= switchDebounceMs
    }

    /**
     * 中位数（**不是算术平均**，G2）。
     *
     * 偶数个值时取中间两个的均值 —— 这是**统计学中位数**的定义，不是「多源平均」。
     */
    private fun medianOf(values: List<Double>): Double {
        val sorted = values.sorted()
        val size = sorted.size
        return if (size % 2 == 1) {
            sorted[size / 2]
        } else {
            (sorted[size / 2 - 1] + sorted[size / 2]) / 2.0
        }
    }

    /**
     * 按**融合方法**取合并值（⚠ 三个方法**都不是算术平均**，G2）。
     *
     * - [FusionMethod.MEDIAN]：中位数（既有口径）；
     * - [FusionMethod.MAX]：最大值 ⇒ **某个源不报数 / 报 0 时取那个真实值**
     *   （真机实证 2026-11-19：手机放桌上报 0 步 ⇒ 中位数 == 平均值 ⇒ 融合值 ≈ 手表的一半）；
     * - [FusionMethod.MIN]：最小值 ⇒ 取**最保守**的那个。
     *
     * ⚠ 调用方保证列表**非空**（融合只在可用源 ≥ 2 时发生）⇒ 这里不会抛异常。
     */
    private fun FusionMethod.combineOf(values: List<Double>): Double = when (this) {
        FusionMethod.MEDIAN -> medianOf(values)
        FusionMethod.MAX -> values.max()
        FusionMethod.MIN -> values.min()
    }
}
