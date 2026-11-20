package com.gohiking.core.wearable.arbitration

import com.gohiking.core.wearable.domain.HealthCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **睡眠不参与数值仲裁、走区间仲裁**（所有者裁定 2026-11-20 / 架构复审）的契约断言。
 *
 * ## 钉死的是「为什么」与「边界」
 *
 * - **为什么**：数值仲裁的 `EXCLUSIVE`（独占）语义 =「只有 priority[0] 有数据才有输出」
 *   ⇒ **第二个来源的睡眠会被丢掉** ⇒ 与「多源睡眠要融合」（区间切片 + 逐片择优，
 *   `domain.mergeSleepNights`）**直接冲突** ⇒ ⇒ 睡眠**不进**数值仲裁。
 * - **边界**：睡眠的**族归属不变**（仍是设备属性族：库里存的是**每源**的夜），
 *   它的规则行是**历史占位**（标志位**保持原值**、**不生效**），
 *   其它数据类的规则**一个字都不许被顺手改掉**。
 */
class SleepIntervalArbitrationTest {

    // ------------------------------------------------ ① 睡眠不在数值仲裁输出里

    @Test
    fun `睡眠是设备属性 数值仲裁的落库出口会把它整批丢掉`() {
        // ⚠⚠ 「睡眠不进数值仲裁」在**本层**看得见的那道闸门 = **设备属性族**
        //   （`HealthArbitrationSession.toHealthSamples()` 把 DEVICE_PROPERTY 整批过滤掉
        //   ⇒ 睡眠**不会**出现在数值仲裁的样本输出里）。
        assertTrue("睡眠属设备属性族", MetricClass.SLEEP.isDeviceProperty)
        assertEquals(MetricFamily.DEVICE_PROPERTY, MetricClass.SLEEP.family)
        // ⚠ 设备属性族**只有**睡眠是例外（可跨源融合）；电量 / 设备信息不是
        assertTrue(MetricClass.BATTERY.isDeviceProperty)
        assertTrue(MetricClass.DEVICE_INFO.isDeviceProperty)
    }

    @Test
    fun `睡眠的能力映射仍在 但聚合语义是不切窗口`() {
        // ⚠ 映射**保留**（睡眠有自己的通道：`sleep_night` / `sleep_segment` + `SleepRepository`）
        assertEquals(MetricClass.SLEEP, HealthCapability.SLEEP.toMetricClass())
        assertEquals(HealthCapability.SLEEP, MetricClass.SLEEP.toHealthCapability())
        assertEquals("sleep", MetricClass.SLEEP.deviceChannel)
        // ⚠ 睡眠是「一段」而非连续流 ⇒ 窗口聚合**不切它**
        assertEquals(AggregationMode.NONE, MetricClass.SLEEP.aggregationMode)
    }

    @Test
    fun `睡眠的规则行是历史占位 标志位保持原值`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.SLEEP)

        // ⚠⚠ 架构复审：睡眠**压根不进仲裁引擎** ⇒ 那一行只是**历史占位**
        //   ⇒ 标志位**保持原值**、**不生效**（改它会与族契约打架、也可能被界面格式测试钉住）。
        assertEquals(ArbitrationStrategy.EXCLUSIVE, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(ArbitrationRule.NEVER_EXPIRES_MS, rule.switchDebounceMs)
        assertEquals(0L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
        // ⚠ 缺省表一律不写死具体源
        assertTrue(rule.priority.isEmpty())
    }

    // ------------------------------------------- ② 族归属没变（仍是设备属性族）

    @Test
    fun `睡眠的族归属仍是设备属性族 例外只对它生效`() {
        // ⚠ 族归属**不改**：睡眠「每台设备各出各的」在**落库侧**依然成立
        //   （库里存的是**每源**的夜；融合夜是区间仲裁**另外**产出的一行，自成一个来源）。
        assertEquals(MetricFamily.DEVICE_PROPERTY, MetricClass.SLEEP.family)
        // ⚠ 族契约的**例外只对睡眠生效**：电量 / 设备信息仍然不合并、不回退
        listOf(MetricClass.BATTERY, MetricClass.DEVICE_INFO).forEach { metric ->
            assertEquals(
                "$metric 应当仍是设备属性族",
                MetricFamily.DEVICE_PROPERTY,
                metric.family,
            )
            assertEquals(
                "$metric 应当按设备各自透传",
                ArbitrationStrategy.PER_DEVICE,
                DefaultArbitrationRules.ruleFor(metric).strategy,
            )
            assertFalse("$metric 不可融合", DefaultArbitrationRules.ruleFor(metric).fusionAllowed)
        }
    }

    // --------------------------------------------- ③ 其它数据类的规则未被误改

    @Test
    fun `其它数据类的规则逐字未变`() {
        // ⚠ 心率：FALLBACK + 设备优先 + 允许融合（缺省表里的主力口径）
        val heartRate = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)
        assertEquals(ArbitrationStrategy.FALLBACK, heartRate.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, heartRate.sourcePreference)
        assertEquals(10_000L, heartRate.switchDebounceMs)
        assertEquals(60_000L, heartRate.minHoldMs)
        assertFalse(heartRate.freezeOnFirstValid)
        assertTrue(heartRate.fusionAllowed)

        // ⚠ 步数：可累加量 ⇒ 设备优先 + 整个记录期锁定 + **禁止融合**（两源相加 = 重复计数）
        val steps = DefaultArbitrationRules.ruleFor(MetricClass.STEPS)
        assertEquals(ArbitrationStrategy.FALLBACK, steps.strategy)
        assertEquals(SourcePreference.WEARABLE_FIRST, steps.sourcePreference)
        assertEquals(60_000L, steps.switchDebounceMs)
        assertEquals(ArbitrationRule.HOLD_FOREVER_MS, steps.minHoldMs)
        assertTrue(steps.freezeOnFirstValid)
        assertFalse(steps.fusionAllowed)

        // ⚠ 气压 / 海拔 / 配速 / 速度：手机优先（手表戴手腕上会加热气压计 ⇒ 读数系统性偏高）
        listOf(
            MetricClass.PRESSURE,
            MetricClass.ALTITUDE,
            MetricClass.PACE,
            MetricClass.SPEED,
        ).forEach { metric ->
            assertEquals("$metric 应当手机优先", SourcePreference.PHONE_FIRST, DefaultArbitrationRules.ruleFor(metric).sourcePreference)
            assertEquals("$metric 应当 FALLBACK", ArbitrationStrategy.FALLBACK, DefaultArbitrationRules.ruleFor(metric).strategy)
        }
    }

    // ------------------------------------------------------ ruleFor 的既有契约

    @Test
    fun `ruleFor 仍然覆盖全部数据类 睡眠查得到`() {
        // ⚠ `ruleFor` 的契约 =「表覆盖全部数据类」（缺项 ⇒ `NoSuchElementException`）
        //   ⇒ 睡眠**必须留在表里**（表外的调用方会**逐项问**每个数据类：
        //   界面选源口径 `pickEffectiveEntry` / 设置的缺省解析 `resolveArbitrationConfig`）。
        assertEquals(MetricClass.entries.size, DefaultArbitrationRules.rules.size)
        MetricClass.entries.forEach { metric ->
            assertEquals(metric, DefaultArbitrationRules.ruleFor(metric).metric)
        }
    }

    @Test
    fun `设置解析层不会改掉睡眠的历史占位行`() {
        // ⚠ 睡眠是设备属性族 ⇒ 不可编辑 ⇒ 覆盖**整条忽略**
        //   （`isApplicable` 为 false ⇒ 连策略都不改）。
        val config = resolveArbitrationConfig(
            GranularityScenario.AMBIENT,
            listOf(
                ArbitrationOverride(
                    metric = MetricClass.SLEEP,
                    scenario = GranularityScenario.AMBIENT,
                    strategy = ArbitrationStrategy.FALLBACK,
                    fusionAllowed = true,
                ),
            ),
        )

        assertFalse(config.isOverridden(MetricClass.SLEEP))
        assertEquals(
            DefaultArbitrationRules.ruleFor(MetricClass.SLEEP),
            config.ruleOf(MetricClass.SLEEP),
        )
        assertNull(config.ruleOf(MetricClass.SLEEP).priority.firstOrNull())
    }
}
