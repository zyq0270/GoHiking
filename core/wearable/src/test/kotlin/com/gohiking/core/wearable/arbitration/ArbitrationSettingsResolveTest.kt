package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **仲裁设置的解析**（PRD `F-WEAR-39` / `F-WEAR-41` / `F-WEAR-43`；DEV §9.3 **D-115** ⑧）。
 *
 * 覆盖：缺省表逐项相等、覆盖只影响一项、恢复缺省、两套场景互不影响、
 * 颗粒度只有两档（非法值落回缺省）、设备属性族不可编辑。
 *
 * ⚠ 纯逻辑 ⇒ JVM 单测即可（不碰 Android / 不碰 DataStore）。
 */
class ArbitrationSettingsResolveTest {

    // ------------------------------------------------------------------ 缺省

    @Test
    fun `没有覆盖时 有效规则集逐项等于缺省表`() {
        for (scenario in GranularityScenario.entries) {
            val config = resolveArbitrationConfig(scenario)

            assertEquals(MetricClass.entries.size, config.rules.size)
            for (metric in MetricClass.entries) {
                assertEquals(
                    "规则不一致：$metric / $scenario",
                    DefaultArbitrationRules.ruleFor(metric),
                    config.ruleOf(metric),
                )
                assertEquals(
                    "颗粒度不一致：$metric / $scenario",
                    metric.defaultGranularityOf(scenario),
                    config.granularityOf(metric),
                )
            }
            // ⚠ 一项都没改 ⇒ 没有「已改」标记
            assertTrue(config.overriddenMetrics.isEmpty())
        }
    }

    @Test
    fun `缺省规则表覆盖全部指标`() {
        assertEquals(MetricClass.entries.size, DefaultArbitrationRules.rules.size)
        for (metric in MetricClass.entries) {
            assertEquals(metric, DefaultArbitrationRules.ruleFor(metric).metric)
        }
    }

    // ------------------------------------------------------------------ 覆盖

    @Test
    fun `覆盖一项 只有那一项变 其余逐项不变`() {
        val config = resolveArbitrationConfig(
            GranularityScenario.AMBIENT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.HEART_RATE,
                    scenario = GranularityScenario.AMBIENT,
                    granularity = Granularity.ONE_MINUTE,
                ),
            ),
        )

        assertEquals(Granularity.ONE_MINUTE, config.granularityOf(MetricClass.HEART_RATE))
        // ⚠ 只改颗粒度**不该顺手改掉策略**
        assertEquals(
            DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE),
            config.ruleOf(MetricClass.HEART_RATE),
        )
        // ⚠ 其余指标逐项不变
        for (metric in MetricClass.entries - MetricClass.HEART_RATE) {
            assertEquals(DefaultArbitrationRules.ruleFor(metric), config.ruleOf(metric))
            assertEquals(
                metric.defaultGranularityOf(GranularityScenario.AMBIENT),
                config.granularityOf(metric),
            )
        }
        // ⚠ 「已改」标记只标在被改的那一项
        assertTrue(config.isOverridden(MetricClass.HEART_RATE))
        assertFalse(config.isOverridden(MetricClass.STEPS))
    }

    @Test
    fun `覆盖策略与优先级逐字段生效`() {
        val source = DataSourceId(
            kind = SourceKind.WEARABLE,
            vendorId = "huawei-watch",
            deviceId = "dev-1",
            channel = "heart-rate",
        )
        val config = resolveArbitrationConfig(
            GranularityScenario.SPORT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.HEART_RATE,
                    scenario = GranularityScenario.SPORT,
                    strategy = ArbitrationStrategy.MEDIAN_FUSE,
                    priority = listOf(source),
                    switchDebounceMs = 5_000L,
                    minHoldMs = 30_000L,
                    freezeOnFirstValid = true,
                    fusionAllowed = false,
                ),
            ),
        )

        val rule = config.ruleOf(MetricClass.HEART_RATE)
        assertEquals(ArbitrationStrategy.MEDIAN_FUSE, rule.strategy)
        assertEquals(listOf(source), rule.priority)
        assertEquals(5_000L, rule.switchDebounceMs)
        assertEquals(30_000L, rule.minHoldMs)
        assertTrue(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
    }

    // ------------------------------------------------------------------ 恢复缺省

    @Test
    fun `恢复缺省 回到缺省表`() {
        val changed = resolveArbitrationConfig(
            GranularityScenario.AMBIENT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.HEART_RATE,
                    scenario = GranularityScenario.AMBIENT,
                    granularity = Granularity.ONE_MINUTE,
                    switchDebounceMs = 999L,
                ),
            ),
        )
        assertEquals(Granularity.ONE_MINUTE, changed.granularityOf(MetricClass.HEART_RATE))
        assertEquals(999L, changed.ruleOf(MetricClass.HEART_RATE).switchDebounceMs)

        // ⚠ 「恢复缺省」= **删掉该项覆盖** ⇒ 解析结果与缺省表逐项相等
        val restored = resolveArbitrationConfig(GranularityScenario.AMBIENT, emptyList())
        assertEquals(DefaultArbitrationRules.rules, restored.rules)
        assertEquals(Granularity.THIRTY_MINUTES, restored.granularityOf(MetricClass.HEART_RATE))
        assertTrue(restored.overriddenMetrics.isEmpty())
    }

    // ------------------------------------------------------------------ 两套场景

    @Test
    fun `两套场景互不影响`() {
        val overrides = listOf(
            ArbitrationOverride(
                metric = MetricClass.HEART_RATE,
                scenario = GranularityScenario.SPORT,
                granularity = Granularity.ONE_MINUTE,
                switchDebounceMs = 999L,
            ),
        )

        val sport = resolveArbitrationConfig(GranularityScenario.SPORT, overrides)
        val ambient = resolveArbitrationConfig(GranularityScenario.AMBIENT, overrides)

        // ⚠ SPORT 吃自己的覆盖
        assertEquals(999L, sport.ruleOf(MetricClass.HEART_RATE).switchDebounceMs)
        // ⚠ AMBIENT **完全不吃** SPORT 的覆盖 ⇒ 仍是自己的缺省
        assertEquals(
            DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE).switchDebounceMs,
            ambient.ruleOf(MetricClass.HEART_RATE).switchDebounceMs,
        )
        assertEquals(
            MetricClass.HEART_RATE.defaultGranularityOf(GranularityScenario.AMBIENT),
            ambient.granularityOf(MetricClass.HEART_RATE),
        )
        assertFalse(ambient.isOverridden(MetricClass.HEART_RATE))
    }

    // ------------------------------------------------------------------ 颗粒度两档

    @Test
    fun `颗粒度只有两档 非法值落回缺省不崩`() {
        // ⚠ PRD F-WEAR-43：只有 1 分钟 / 30 分钟（**没有「保留原始」**）
        assertEquals(2, Granularity.entries.size)
        assertEquals(60_000L, Granularity.ONE_MINUTE.windowMs)
        assertEquals(1_800_000L, Granularity.THIRTY_MINUTES.windowMs)

        // ⚠ 认不出来的原始串 ⇒ null（**不抛异常**）⇒ 落回缺省
        assertNull(parseGranularity("FIVE_MINUTES"))
        assertNull(parseGranularity("原始"))
        assertNull(parseGranularity(""))
        assertNull(parseGranularity(null))
        assertEquals(Granularity.ONE_MINUTE, parseGranularity("ONE_MINUTE"))
        assertEquals(Granularity.THIRTY_MINUTES, parseGranularity("THIRTY_MINUTES"))

        val config = resolveArbitrationConfig(
            GranularityScenario.AMBIENT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.HEART_RATE,
                    scenario = GranularityScenario.AMBIENT,
                    // ⚠ 非法值在解析层被丢成 null ⇒ 落回缺省
                    granularity = parseGranularity("FIVE_MINUTES"),
                ),
            ),
        )
        assertEquals(Granularity.THIRTY_MINUTES, config.granularityOf(MetricClass.HEART_RATE))
    }

    @Test
    fun `非法的策略与偏好同样落回缺省`() {
        assertNull(parseArbitrationStrategy("MAGIC"))
        assertNull(parseSourcePreference("MAGIC"))
        assertEquals(ArbitrationStrategy.FALLBACK, parseArbitrationStrategy("FALLBACK"))
        assertEquals(SourcePreference.WEARABLE_FIRST, parseSourcePreference("WEARABLE_FIRST"))
    }

    // ------------------------------------------------------------------ 不可编辑

    @Test
    fun `设备属性族不可编辑 覆盖被忽略`() {
        val override = ArbitrationOverride(
            metric = MetricClass.BATTERY,
            scenario = GranularityScenario.AMBIENT,
            strategy = ArbitrationStrategy.FALLBACK,
            fusionAllowed = true,
            granularity = Granularity.THIRTY_MINUTES,
        )
        // ⚠ 模型层就要能表达「不可编辑」
        assertFalse(override.isApplicable)
        assertFalse(MetricClass.BATTERY.isEditable)
        assertTrue(MetricClass.HEART_RATE.isEditable)

        val config = resolveArbitrationConfig(GranularityScenario.AMBIENT, listOf(override))
        // ⚠ 缺省的 `PER_DEVICE` 不被改掉（跨设备回退 = 谎报电量）
        assertEquals(ArbitrationStrategy.PER_DEVICE, config.ruleOf(MetricClass.BATTERY).strategy)
        assertFalse(config.ruleOf(MetricClass.BATTERY).fusionAllowed)
        assertEquals(Granularity.ONE_MINUTE, config.granularityOf(MetricClass.BATTERY))
        assertFalse(config.isOverridden(MetricClass.BATTERY))
    }

    // ------------------------------------------------------------------ 折回颗粒度设置

    @Test
    fun `有效配置能折回颗粒度设置`() {
        val config = resolveArbitrationConfig(
            GranularityScenario.AMBIENT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.HEART_RATE,
                    scenario = GranularityScenario.AMBIENT,
                    granularity = Granularity.ONE_MINUTE,
                ),
            ),
        )

        val settings = config.toGranularitySettings()
        assertEquals(
            Granularity.ONE_MINUTE,
            settings.granularityOf(MetricClass.HEART_RATE, GranularityScenario.AMBIENT),
        )
        // ⚠ 没改的项仍走缺省
        assertEquals(Granularity.THIRTY_MINUTES, settings.granularityOf(MetricClass.STEPS, GranularityScenario.AMBIENT))
    }

    // ------------------------------------------------------------------ 持久化键

    @Test
    fun `持久化键与枚举名一一对应`() {
        for (metric in MetricClass.entries) {
            assertEquals(metric, metricClassOfStorageKey(metric.storageKey))
        }
        for (scenario in GranularityScenario.entries) {
            assertEquals(scenario, granularityScenarioOfStorageKey(scenario.storageKey))
        }
        // ⚠ 认不出来的键 ⇒ null（**不崩**）
        assertNull(metricClassOfStorageKey("NOT_A_METRIC"))
        assertNull(granularityScenarioOfStorageKey("NOT_A_SCENARIO"))
    }
}
