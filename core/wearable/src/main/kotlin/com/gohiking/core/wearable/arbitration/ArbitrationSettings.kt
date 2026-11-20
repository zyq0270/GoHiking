package com.gohiking.core.wearable.arbitration

/**
 * **仲裁设置**（PRD v1.43 `F-WEAR-39` / `F-WEAR-41` / `F-WEAR-43`；DEV §9.3 **D-115** ⑧）。
 *
 * ## 它是什么
 *
 * 「**多源选取规则**」+「**输出颗粒度**」的**可持久化、可配置**形态：
 * 用户在「设置 → 健康设备 → 数据仲裁」里改的每一项，最终都落成一条 [ArbitrationOverride]
 * ⇒ 再由 [resolveArbitrationConfig] 解析成某个场景下的 [EffectiveArbitrationConfig]。
 *
 * ## ⚠ 哪些东西**不可改**
 *
 * - **设备属性族**（电量 / 设备信息 / 睡眠）⇒ 不可编辑（[ArbitrationOverride.isApplicable]）。
 *
 * ## 为什么放在仲裁层（而不是界面层）
 *
 * D-115 ①：颗粒度落在**仲裁出口**上 ⇒ `选源 → 按窗口聚合 → 输出` 是**同一条链路**，
 * 展示与落库**消费同一个出口** ⇒ 界面层**不做**二次加工（D-37「一份口径」的延续）。
 *
 * ## 纯逻辑、零 Android 依赖
 *
 * 本文件**不碰** Context / DataStore / 系统时钟 ⇒ 可 JVM 单测钉死（D-115 ⑨）。
 *
 * @see ArbitrationOverride 一项覆盖（持久化层与本层的对接形态）。
 * @see resolveArbitrationConfig 覆盖 + 缺省表 ⇒ 有效规则集（纯函数）。
 */
data class ArbitrationOverride(

    /** 覆盖哪项指标（数据类）。 */
    val metric: MetricClass,

    /**
     * 覆盖哪个**场景套**。
     *
     * ⚠ **两套场景各自独立**（PRD `F-WEAR-41` ③）：`SPORT`（记录进行中）/ `AMBIENT`（常态采集）
     *   ⇒ 改一套**不动**另一套。
     */
    val scenario: GranularityScenario,

    /** 仲裁策略；null ⇒ 沿用缺省。 */
    val strategy: ArbitrationStrategy? = null,

    /** 缺省优先级（**类别偏好**：设备优先 / 手机优先 / 只有设备 / 不排序）；null ⇒ 沿用缺省。 */
    val sourcePreference: SourcePreference? = null,

    /** **显式**优先级（具体源，按 wire 串排）；null ⇒ 沿用缺省（缺省表里全是「类别偏好」）。 */
    val priority: List<DataSourceId>? = null,

    /** 掉线判定时长（**滞回**，毫秒）；null ⇒ 沿用缺省。 */
    val switchDebounceMs: Long? = null,

    /** 切换后最少保持多久才允许回切（毫秒）；null ⇒ 沿用缺省。 */
    val minHoldMs: Long? = null,

    /** 首次拿到有效值后是否**冻结**该源（可累加量必须冻结）；null ⇒ 沿用缺省。 */
    val freezeOnFirstValid: Boolean? = null,

    /** 是否允许**融合**（多源中位数 / 最大值 / 最小值）；null ⇒ 沿用缺省。 */
    val fusionAllowed: Boolean? = null,

    /**
     * **输出颗粒度**；null ⇒ 沿用该场景的缺省档位。
     *
     * ⚠ **只有 1 分钟 / 30 分钟两档**（PRD `F-WEAR-43`）——**没有「保留原始」**：
     *   原始行已不落库（`F-WEAR-42`）⇒「原始」这一档**无处可取** ⇒ 给了也是假选项。
     */
    val granularity: Granularity? = null,
) {

    /**
     * 这条覆盖**能不能生效**。
     *
     * ⚠ **设备属性族不可编辑**（PRD `F-WEAR-39` ④：电量 / 设备信息「按设备各自显示，不合并」）
     *   ⇒ 界面层要挡住，**模型层也要挡住** ——
     *   否则手改持久化就能把 `PER_DEVICE` 改成回退策略 ⇒ **跨设备回退 = 谎报电量**。
     */
    val isApplicable: Boolean get() = metric.isEditable
}

/**
 * **某个场景下的有效规则集**（= 缺省规则表 + 该场景的覆盖 ⇒ 真正生效的值）。
 *
 * ⚠ 这是**唯一**的「生效口径」：界面显示、仲裁选源、窗口聚合**都读它**
 *   ⇒ 不会出现「界面显示的颗粒度」与「落库用的颗粒度」不一致（D-37）。
 *
 * @property scenario 这份配置属于哪个场景套。
 * @property rules 全部指标的有效规则（**每项都有值** ⇒ 界面不会空着）。
 * @property granularities 全部指标的有效输出颗粒度（**每项都有值**）。
 * @property overriddenMetrics 哪些指标**被用户改过**（界面显示「已改」标记 / 「恢复缺省」是否可点）。
 */
data class EffectiveArbitrationConfig(
    val scenario: GranularityScenario,
    val rules: Map<MetricClass, ArbitrationRule>,
    val granularities: Map<MetricClass, Granularity>,
    val overriddenMetrics: Set<MetricClass>,
) {

    /** 某指标的有效规则（缺省兜底 ⇒ 永远不会抛）。 */
    fun ruleOf(metric: MetricClass): ArbitrationRule =
        rules[metric] ?: DefaultArbitrationRules.ruleFor(metric)

    /** 某指标的**生效颗粒度**（缺省兜底 ⇒ 永远不会抛）。 */
    fun granularityOf(metric: MetricClass): Granularity =
        granularities[metric] ?: metric.defaultGranularityOf(scenario)

    /** 某指标**是否被用户改过**（⚠ 这是「已改」标记的**唯一**出处）。 */
    fun isOverridden(metric: MetricClass): Boolean = metric in overriddenMetrics

    /**
     * 折成 [GranularitySettings]（喂给 [WindowAggregator]）。
     *
     * ⚠ **只收录与缺省不同的档位** ⇒ [GranularitySettings.isOverridden] 仍表示「值偏离缺省」；
     *   「用户改过没有」以 [isOverridden] 为准（用户把值改回缺省**也算改过**）。
     */
    fun toGranularitySettings(): GranularitySettings =
        GranularitySettings.of(granularities, scenario)
}

/**
 * **纯函数**：持久化覆盖 + 缺省规则表 ⇒ 某场景下的**有效规则集**。
 *
 * ## 语义
 *
 * - **逐字段合并**：覆盖里为 null 的字段 ⇒ 沿用 [DefaultArbitrationRules] 的缺省值
 *   ⇒ 界面可以只改一栏（只改颗粒度不该动策略）；
 * - **按场景取**：只吃 `scenario` 匹配的覆盖 ⇒ **两套场景互不影响**（PRD `F-WEAR-41` ③）；
 * - **不可编辑项一律忽略**：设备属性族的覆盖**不生效**（PRD `F-WEAR-39` ④）；
 * - **缺省永远有值**：没覆盖的项 = 缺省表 ⇒ 界面永远不会显示空值。
 *
 * ⚠ **纯**：不读时钟、不读磁盘、不改入参 ⇒ 可 JVM 单测钉死（D-115 ⑨）。
 *
 * @param scenario 要解析的场景套。
 * @param overrides 持久化层解出来的覆盖（可为空 ⇒ 全是缺省）。
 */
fun resolveArbitrationConfig(
    scenario: GranularityScenario,
    overrides: List<ArbitrationOverride> = emptyList(),
): EffectiveArbitrationConfig {
    val rules = LinkedHashMap<MetricClass, ArbitrationRule>()
    val granularities = LinkedHashMap<MetricClass, Granularity>()
    val overridden = LinkedHashSet<MetricClass>()

    for (metric in MetricClass.entries) {
        val base = DefaultArbitrationRules.ruleFor(metric)
        // ⚠ 只吃**本场景**的覆盖；设备属性族（不可编辑）的覆盖**直接忽略**
        val override = overrides.firstOrNull {
            it.metric == metric && it.scenario == scenario && it.isApplicable
        }
        if (override != null) overridden += metric
        rules[metric] = base.copy(
            strategy = override?.strategy ?: base.strategy,
            sourcePreference = override?.sourcePreference ?: base.sourcePreference,
            priority = override?.priority ?: base.priority,
            switchDebounceMs = override?.switchDebounceMs ?: base.switchDebounceMs,
            minHoldMs = override?.minHoldMs ?: base.minHoldMs,
            freezeOnFirstValid = override?.freezeOnFirstValid ?: base.freezeOnFirstValid,
            fusionAllowed = override?.fusionAllowed ?: base.fusionAllowed,
        )
        // ⚠ 颗粒度只有两档 ⇒ 覆盖里给不出第三档（解析层已把非法值丢成 null）
        granularities[metric] = override?.granularity ?: metric.defaultGranularityOf(scenario)
    }
    return EffectiveArbitrationConfig(
        scenario = scenario,
        rules = rules,
        granularities = granularities,
        overriddenMetrics = overridden,
    )
}

/**
 * 解析持久化里的**颗粒度**原始串。
 *
 * ⚠ **认不出来 ⇒ null（⇒ 落回缺省），绝不抛异常** ——
 *   持久化内容不可信（老版本 / 手改 / 备份导入）⇒ 崩掉会让整个 App 起不来。
 */
fun parseGranularity(raw: String?): Granularity? =
    Granularity.entries.firstOrNull { it.name == raw }

/** 解析持久化里的**仲裁策略**原始串（认不出来 ⇒ null ⇒ 落回缺省）。 */
fun parseArbitrationStrategy(raw: String?): ArbitrationStrategy? =
    ArbitrationStrategy.entries.firstOrNull { it.name == raw }

/** 解析持久化里的**类别偏好**原始串（认不出来 ⇒ null ⇒ 落回缺省）。 */
fun parseSourcePreference(raw: String?): SourcePreference? =
    SourcePreference.entries.firstOrNull { it.name == raw }

/**
 * 该数据类的**持久化键**（= 枚举名）。
 *
 * ⚠ `:core:datastore` **不认识** [MetricClass]（依赖方向：`core:datastore ← core:data ← core:wearable`
 *   ⇒ 持久化层**不能**依赖仲裁层）⇒ 持久化层只能用**字符串键**
 *   ⇒ 这里给出**唯一**的键口径（两边都按它拼 / 解，不各写一份）。
 */
val MetricClass.storageKey: String get() = name

/** 由持久化键还原数据类（认不出来 ⇒ null ⇒ 落回缺省，**不崩**）。 */
fun metricClassOfStorageKey(key: String): MetricClass? =
    MetricClass.entries.firstOrNull { it.name == key }

/** 场景套的**持久化键**（= 枚举名）。 */
val GranularityScenario.storageKey: String get() = name

/** 由持久化键还原场景套（认不出来 ⇒ null ⇒ 跳过该项，**不崩**）。 */
fun granularityScenarioOfStorageKey(key: String): GranularityScenario? =
    GranularityScenario.entries.firstOrNull { it.name == key }
