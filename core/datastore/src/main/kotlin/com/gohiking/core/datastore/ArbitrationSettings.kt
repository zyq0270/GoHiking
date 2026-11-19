package com.gohiking.core.datastore

/**
 * **仲裁设置的持久化模型**（PRD `F-WEAR-39` / `F-WEAR-41` / `F-WEAR-43`；DEV §9.3 **D-115** ⑧）。
 *
 * ## 它存什么
 *
 * 「**多源选取规则**」+「**输出颗粒度**」的可持久化形态：
 * - **两套场景**：`SPORT`（记录进行中）/ `AMBIENT`（常态采集）—— **各自独立**；
 * - 每项指标（15 项）可覆盖：**仲裁策略 / 优先级 / 滞回 / 记录期冻结 / 是否允许融合 / 输出颗粒度**；
 * - **输出颗粒度只有 1 分钟 / 30 分钟两档**（⚠ **没有「保留原始」** —— 原始行已不落库，`F-WEAR-42`）。
 *
 * ## ⚠ 为什么这里的值都是「原始串 / 数字 / 布尔」
 *
 * `:core:datastore` **不认识**仲裁层的类型（依赖方向：`core:datastore ← core:data ← core:wearable`
 * ⇒ 本模块**不能**依赖 `:core:wearable`）⇒ 持久化层只存**原始值**，
 * 由 `:core:data` 的映射层翻译成仲裁层的类型。
 *
 * ⚠ **认不出来的值一律落回缺省，绝不崩** —— 持久化内容可能来自老版本 / 手改 / 备份导入 ⇒ 不可信。
 *
 * ## ⚠ 「恢复缺省」= **删掉该项覆盖**
 *
 * 缺省 = `DefaultArbitrationRules` 的那张缺省表 ⇒ **不写一份「等于缺省」的值**，
 * 而是**删掉** ⇒ 缺省表改了以后，已恢复的项自动跟着新缺省走（不会留着一份过期副本）。
 *
 * @see ArbitrationSettingsKeys 键名口径（`arbitration_<指标>_<场景>_<字段>`）。
 */
data class ArbitrationSettings(

    /** 覆盖表：**指标键 → 场景键 → 覆盖项**（没覆盖的用缺省）。 */
    val overrides: Map<String, Map<String, ArbitrationOverrideEntry>> = emptyMap(),
) {

    /** 某指标在某场景下的覆盖项；**null = 没覆盖 ⇒ 用缺省**。 */
    fun entryOf(metricKey: String, scenarioKey: String): ArbitrationOverrideEntry? =
        overrides[metricKey]?.get(scenarioKey)

    /** 某指标在某场景下**是否被改过**（界面「已改」标记 / 「恢复缺省」是否可点）。 */
    fun isOverridden(metricKey: String, scenarioKey: String): Boolean =
        entryOf(metricKey, scenarioKey) != null

    /** 写一项覆盖（**整项替换**）。 */
    fun withEntry(
        metricKey: String,
        scenarioKey: String,
        entry: ArbitrationOverrideEntry,
    ): ArbitrationSettings {
        val next = overrides.toMutableMap()
        val perScenario = next[metricKey].orEmpty().toMutableMap()
        perScenario[scenarioKey] = entry
        next[metricKey] = perScenario
        return copy(overrides = next)
    }

    /**
     * **恢复缺省** = 删掉这一项（指标 × 场景）的覆盖。
     *
     * ⚠ 只删**这一格** ⇒ 同一指标的另一套场景、同一场景的其它指标**都不动**。
     */
    fun withoutEntry(metricKey: String, scenarioKey: String): ArbitrationSettings {
        val perScenario = overrides[metricKey] ?: return this
        val nextScenario = perScenario.toMutableMap()
        nextScenario.remove(scenarioKey)
        val next = overrides.toMutableMap()
        if (nextScenario.isEmpty()) next.remove(metricKey) else next[metricKey] = nextScenario
        return copy(overrides = next)
    }

    /** **一项都没改**（= 全是缺省）。 */
    val isDefault: Boolean get() = overrides.isEmpty()
}

/**
 * **一项覆盖**（持久化形态）。
 *
 * ⚠ **每个字段都可空** —— **null = 该字段沿用缺省**（不是「置空」）
 *   ⇒ 界面可以只改一栏（只改颗粒度不该顺手改掉策略）。
 *
 * ⚠ 字段值都是**原始串 / 数字 / 布尔**：枚举名（`"ONE_MINUTE"` / `"FALLBACK"` / `"WEARABLE_FIRST"`）、
 *   源 wire 串（`KIND|vendorId|deviceId|channel`）、毫秒数、布尔。
 */
data class ArbitrationOverrideEntry(
    /** 仲裁策略（`ArbitrationStrategy` 的枚举名）。 */
    val strategy: String? = null,

    /** 类别偏好（`SourcePreference` 的枚举名）。 */
    val sourcePreference: String? = null,

    /** 显式优先级（源 wire 串列表，逗号分隔存储）。 */
    val priority: List<String>? = null,

    /** 掉线判定时长（滞回，毫秒）。 */
    val switchDebounceMs: Long? = null,

    /** 切换后最少保持时长（毫秒）。 */
    val minHoldMs: Long? = null,

    /** 首次有效值后是否冻结该源。 */
    val freezeOnFirstValid: Boolean? = null,

    /** 是否允许融合。 */
    val fusionAllowed: Boolean? = null,

    /** 输出颗粒度（`Granularity` 的枚举名：`ONE_MINUTE` / `THIRTY_MINUTES`）。 */
    val granularity: String? = null,
) {

    /** 这一项**什么都没改**（⇒ 等同于没有这一项覆盖 ⇒ 可直接删掉）。 */
    val isEmpty: Boolean
        get() = strategy == null &&
            sourcePreference == null &&
            priority == null &&
            switchDebounceMs == null &&
            minHoldMs == null &&
            freezeOnFirstValid == null &&
            fusionAllowed == null &&
            granularity == null
}

/**
 * 仲裁设置的**键名口径**（与 [SettingsKeys] 同一套写法）。
 *
 * ## 键形状
 *
 * `arbitration_<指标>_<场景>_<字段>`
 * - 指标 / 场景：**小写枚举名**（`heart_rate` / `sport`）；
 * - 字段：见下面的常量。
 *
 * ⚠ **字段名与场景名都不含下划线** ⇒ 键可以**从右往左**无歧义地解
 *   （指标名里的下划线 —— `heart_rate` —— 不会跟字段名打架）。
 */
object ArbitrationSettingsKeys {

    /** 仲裁设置键名的前缀（⚠ 与其它设置键区分开 ⇒ 备份 / 恢复默认时能整体识别）。 */
    const val PREFIX = "arbitration_"

    /** 仲裁策略。 */
    const val FIELD_STRATEGY = "strategy"

    /** 类别偏好（缺省优先级）。 */
    const val FIELD_SOURCE_PREFERENCE = "preference"

    /** 显式优先级（源 wire 串，逗号分隔）。 */
    const val FIELD_PRIORITY = "priority"

    /** 掉线判定时长（滞回，毫秒）。 */
    const val FIELD_SWITCH_DEBOUNCE_MS = "debounce"

    /** 切换后最少保持时长（毫秒）。 */
    const val FIELD_MIN_HOLD_MS = "minhold"

    /** 首次有效值后是否冻结该源。 */
    const val FIELD_FREEZE_ON_FIRST_VALID = "freeze"

    /** 是否允许融合。 */
    const val FIELD_FUSION_ALLOWED = "fusion"

    /** 输出颗粒度。 */
    const val FIELD_GRANULARITY = "granularity"

    /** 全部字段名（读回时校验 ⇒ **认不出来的键直接忽略**，不崩）。 */
    val ALL_FIELDS: Set<String> = setOf(
        FIELD_STRATEGY,
        FIELD_SOURCE_PREFERENCE,
        FIELD_PRIORITY,
        FIELD_SWITCH_DEBOUNCE_MS,
        FIELD_MIN_HOLD_MS,
        FIELD_FREEZE_ON_FIRST_VALID,
        FIELD_FUSION_ALLOWED,
        FIELD_GRANULARITY,
    )

    /** 拼一个键：`arbitration_<指标>_<场景>_<字段>`。 */
    fun key(metricKey: String, scenarioKey: String, field: String): String =
        "$PREFIX${metricKey.lowercase()}_${scenarioKey.lowercase()}_$field"

    /**
     * 解一个键 ⇒ (指标键, 场景键, 字段)。
     *
     * @return 不是仲裁键 / 字段不认识 ⇒ **null**（调用方直接忽略，**不崩**）。
     */
    fun parse(key: String): ArbitrationKey? {
        if (!key.startsWith(PREFIX)) return null
        val parts = key.substring(PREFIX.length).split("_")
        // ⚠ 至少要有「指标 + 场景 + 字段」三段
        if (parts.size < 3) return null
        val field = parts.last()
        if (field !in ALL_FIELDS) return null
        val scenarioKey = parts[parts.size - 2]
        val metricKey = parts.dropLast(2).joinToString("_")
        if (metricKey.isEmpty()) return null
        // ⚠ 指标 / 场景统一成**枚举名大小写**（与仲裁层的枚举名一一对应）
        return ArbitrationKey(
            metricKey = metricKey.uppercase(),
            scenarioKey = scenarioKey.uppercase(),
            field = field,
        )
    }
}

/**
 * 一个仲裁设置键解出来的三元组（指标键 / 场景键 / 字段名）。
 *
 * @property metricKey 指标键（**枚举名大小写**，如 `HEART_RATE`）。
 * @property scenarioKey 场景键（**枚举名大小写**，如 `SPORT`）。
 * @property field 字段名（见 [ArbitrationSettingsKeys.ALL_FIELDS]）。
 */
data class ArbitrationKey(
    val metricKey: String,
    val scenarioKey: String,
    val field: String,
)
