package com.gohiking.core.data.arbitration

import com.gohiking.core.datastore.ArbitrationOverrideEntry
import com.gohiking.core.datastore.ArbitrationSettings
import com.gohiking.core.datastore.SettingsRepository
import com.gohiking.core.wearable.arbitration.ArbitrationOverride
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.EffectiveArbitrationConfig
import com.gohiking.core.wearable.arbitration.Granularity
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.granularityScenarioOfStorageKey
import com.gohiking.core.wearable.arbitration.isEditable
import com.gohiking.core.wearable.arbitration.metricClassOfStorageKey
import com.gohiking.core.wearable.arbitration.parseArbitrationStrategy
import com.gohiking.core.wearable.arbitration.parseGranularity
import com.gohiking.core.wearable.arbitration.parseSourcePreference
import com.gohiking.core.wearable.arbitration.resolveArbitrationConfig
import com.gohiking.core.wearable.arbitration.storageKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * **仲裁设置的桥接层**（`:core:data` 编排层；PRD `F-WEAR-39` / `F-WEAR-41`；DEV §9.3 **D-115** ⑧）。
 *
 * ## 为什么桥接在这一层
 *
 * ⚠ 依赖方向是 `core:datastore ← core:data ← core:wearable`：
 *   - `:core:datastore` **不认识**仲裁层的类型 ⇒ 持久化层只存**原始串**；
 *   - `:core:wearable` **不认识**持久化层 ⇒ 仲裁层只认**类型化**的覆盖。
 *   ⇒ **只有 `:core:data` 同时看得见两边** ⇒ 翻译放在这里（**别处不要再写一份**）。
 *
 * ## ⚠ 认不出来的值一律落回缺省（**绝不崩**）
 *
 * 持久化内容不可信（老版本 / 手改 / 备份导入）⇒ 解析失败就当「没这一项」
 * ⇒ 由 [resolveArbitrationConfig] 用缺省表兜底。
 */

/**
 * 持久化设置 ⇒ **类型化覆盖**（⚠ 认不出来的指标 / 场景 / 枚举值一律丢掉 ⇒ 落回缺省）。
 */
fun ArbitrationSettings.toOverrides(): List<ArbitrationOverride> {
    val result = mutableListOf<ArbitrationOverride>()
    for ((metricKey, perScenario) in overrides) {
        // ⚠ 认不出来的指标 ⇒ 跳过（不猜、不硬塞给某个数据类）
        val metric = metricClassOfStorageKey(metricKey) ?: continue
        for ((scenarioKey, entry) in perScenario) {
            val scenario = granularityScenarioOfStorageKey(scenarioKey) ?: continue
            result += ArbitrationOverride(
                metric = metric,
                scenario = scenario,
                strategy = parseArbitrationStrategy(entry.strategy),
                sourcePreference = parseSourcePreference(entry.sourcePreference),
                // ⚠ 认不出来的源 wire 串丢掉；全丢光 ⇒ 空列表（显式清空优先级）
                priority = entry.priority?.mapNotNull { DataSourceId.fromWire(it) },
                switchDebounceMs = entry.switchDebounceMs,
                minHoldMs = entry.minHoldMs,
                freezeOnFirstValid = entry.freezeOnFirstValid,
                fusionAllowed = entry.fusionAllowed,
                // ⚠ **只有两档**（1 分钟 / 30 分钟）：认不出来的 ⇒ null ⇒ 落回缺省
                granularity = parseGranularity(entry.granularity),
            )
        }
    }
    return result
}

/** **类型化覆盖** ⇒ 持久化覆盖项（枚举存**名字**、源存 **wire 串**）。 */
fun ArbitrationOverride.toEntry(): ArbitrationOverrideEntry = ArbitrationOverrideEntry(
    strategy = strategy?.name,
    sourcePreference = sourcePreference?.name,
    priority = priority?.map { it.wire },
    switchDebounceMs = switchDebounceMs,
    minHoldMs = minHoldMs,
    freezeOnFirstValid = freezeOnFirstValid,
    fusionAllowed = fusionAllowed,
    granularity = granularity?.name,
)

/**
 * 某场景下的**生效仲裁配置**（读得到 ⇒ 界面与落库都用它）。
 *
 * ⚠ 每次设置变化都会重算 ⇒ 界面拿到的永远是**当前生效**的那份。
 */
fun SettingsRepository.arbitrationConfig(
    scenario: GranularityScenario,
): Flow<EffectiveArbitrationConfig> =
    settings
        .map { it.arbitration.toOverrides() }
        .map { overrides -> resolveArbitrationConfig(scenario, overrides) }
        .distinctUntilChanged()

/**
 * 写一项覆盖（类型化）。
 *
 * ⚠ **设备属性族不写**（PRD `F-WEAR-39` ④：不可编辑）—— 模型层也挡一道，
 *   免得绕过界面把「按设备各自显示」改成跨设备回退。
 */
suspend fun SettingsRepository.setArbitrationOverride(override: ArbitrationOverride) {
    if (!override.metric.isEditable) return
    setArbitrationEntry(
        metricKey = override.metric.storageKey,
        scenarioKey = override.scenario.storageKey,
        entry = override.toEntry(),
    )
}

/**
 * **只改输出颗粒度**（界面下拉选档调用；⚠ 其余各栏**不动**）。
 *
 * ⚠ 设备属性族不可编辑 ⇒ 直接忽略。
 */
suspend fun SettingsRepository.setArbitrationGranularity(
    metric: MetricClass,
    scenario: GranularityScenario,
    granularity: Granularity,
) {
    if (!metric.isEditable) return
    val current = settings.first().arbitration
        .entryOf(metric.storageKey, scenario.storageKey) ?: ArbitrationOverrideEntry()
    setArbitrationEntry(
        metricKey = metric.storageKey,
        scenarioKey = scenario.storageKey,
        entry = current.copy(granularity = granularity.name),
    )
}

/**
 * **恢复缺省** = 删掉这一项（指标 × 场景）的覆盖。
 *
 * ⚠ 只删这一格 ⇒ 同一指标的另一套场景**不动**（两套场景互不影响）。
 */
suspend fun SettingsRepository.resetArbitrationOverride(
    metric: MetricClass,
    scenario: GranularityScenario,
) = resetArbitrationEntry(metric.storageKey, scenario.storageKey)
