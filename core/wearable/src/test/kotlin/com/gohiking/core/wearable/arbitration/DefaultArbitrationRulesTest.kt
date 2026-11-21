package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **缺省规则表**（**PRD §6.11.3「缺省规则」表**）逐条断言。
 *
 * 缺省规则是「同一数据类有多个候选源时的**排序**」，**不是**「手机一定有该源」
 * ⇒ 断言的是 [ArbitrationRule.sourcePreference]（候选源**类别偏好**），不是写死的 deviceId。
 *
 * ## ⚠⚠ 「融合」的读法（审查修复：STD-4-06 / SPC-3-09）
 *
 * ⚠ PRD §6.11.3 缺省表里那一列「融合 = 关 / 禁止」说的是**缺省策略**（缺省一律**不融合**
 *   ⇒ 缺省策略 = `FALLBACK`）；[ArbitrationRule.fusionAllowed] 说的是**总闸**
 *   （PRD v1.54 ①：「`fusionAllowed` 仍是**总闸**（累加量默认禁止融合，用户显式选策略才打开）」）
 *   ⇒ ⇒ 二者**不是同一个开关**。
 * ⇒ ⇒ 所以这里的断言是**两条**：
 * 1. **可累加量 / 设备属性族** ⇒ `fusionAllowed = false`（**禁止**，双保险）；
 * 2. 其余数据类 ⇒ `fusionAllowed = true`（总闸开）**且** 缺省 `strategy = FALLBACK`
 *    ⇒ ⇒ **缺省仍然不融合**（G2 红线「融合默认关」）。
 */
class DefaultArbitrationRulesTest {

    @Test
    fun `缺省规则表覆盖全部数据类`() {
        assertEquals(MetricClass.entries.size, DefaultArbitrationRules.rules.size)
        MetricClass.entries.forEach { metric ->
            assertEquals(metric, DefaultArbitrationRules.ruleFor(metric).metric)
        }
    }

    // ---------------------------------------------------------------- R1 · 心率

    @Test
    fun `R1 心率 FALLBACK 设备 10s 掉线 60s 锁定 不首次锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(10_000L, rule.switchDebounceMs)
        assertEquals(60_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        // ⚠ 总闸是开的（⇒ 用户显式选融合策略时才生效）⇒ 但**缺省策略不是融合** ⇒ 缺省不融合
        assertTrue(rule.fusionAllowed)
        assertNull("缺省策略没有融合方法 ⇒ 缺省不融合", rule.strategy.fusionMethod)
    }

    // ---------------------------------------------------------------- R2 · 血氧

    @Test
    fun `R2 血氧 FALLBACK 设备 30s 掉线 120s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.SPO2)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(30_000L, rule.switchDebounceMs)
        assertEquals(120_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    // ------------------------------------------------------- R3 · 体温 / 压力 / 血压 / 睡眠

    @Test
    fun `R3 体温 FALLBACK 设备 60s 掉线 120s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.TEMPERATURE)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(60_000L, rule.switchDebounceMs)
        assertEquals(120_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    @Test
    fun `R3 压力 FALLBACK 设备 120s 掉线 300s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.STRESS)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(120_000L, rule.switchDebounceMs)
        assertEquals(300_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    @Test
    fun `R3 血压 FALLBACK 设备 120s 掉线 300s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.BLOOD_PRESSURE)

        // ⚠ 血压是「低频 + 按需测量」的生理量 ⇒ **逐项照抄压力（STRESS）那一行**（不自创）
        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(120_000L, rule.switchDebounceMs)
        assertEquals(300_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    @Test
    fun `血压的缺省规则与压力同形`() {
        // ⚠⚠ 血压**照抄**压力那一行 ⇒ 逐项比对（防将来两边漂移）
        val stress = DefaultArbitrationRules.ruleFor(MetricClass.STRESS)
        val bloodPressure = DefaultArbitrationRules.ruleFor(MetricClass.BLOOD_PRESSURE)

        assertEquals(stress.strategy, bloodPressure.strategy)
        assertEquals(stress.sourcePreference, bloodPressure.sourcePreference)
        assertEquals(stress.switchDebounceMs, bloodPressure.switchDebounceMs)
        assertEquals(stress.minHoldMs, bloodPressure.minHoldMs)
        assertEquals(stress.freezeOnFirstValid, bloodPressure.freezeOnFirstValid)
        assertEquals(stress.fusionAllowed, bloodPressure.fusionAllowed)
    }

    @Test
    fun `R3 睡眠 EXCLUSIVE 设备 不按时间过期 不锁定 禁止融合`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.SLEEP)

        // ⚠⚠ 睡眠**不参与数值仲裁**（走区间仲裁 `domain.mergeSleepNights`：区间切片 + 逐片择优）
        //   ⇒ 它这一行是**历史占位** ⇒ 标志位**保持原值**、**不生效**
        //   （睡眠压根不进仲裁引擎；改这些标志只会与族契约打架、也可能被界面格式测试钉住）。
        assertEquals(ArbitrationStrategy.EXCLUSIVE, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_ONLY, rule.sourcePreference)
        assertEquals(ArbitrationRule.NEVER_EXPIRES_MS, rule.switchDebounceMs)
        assertEquals(0L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
    }

    // ------------------------------------------------------- R4 · 设备属性族（PER_DEVICE）

    @Test
    fun `R4 设备电量 PER_DEVICE 不可配置 不按时间过期 禁止融合`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.BATTERY)

        assertEquals(ArbitrationStrategy.PER_DEVICE, rule.strategy)
        assertEquals(SourcePreference.NONE, rule.sourcePreference)
        assertEquals(ArbitrationRule.NEVER_EXPIRES_MS, rule.switchDebounceMs)
        assertEquals(0L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
    }

    @Test
    fun `R4 设备信息 PER_DEVICE 不可配置 不按时间过期 禁止融合`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.DEVICE_INFO)

        assertEquals(ArbitrationStrategy.PER_DEVICE, rule.strategy)
        assertEquals(SourcePreference.NONE, rule.sourcePreference)
        assertEquals(ArbitrationRule.NEVER_EXPIRES_MS, rule.switchDebounceMs)
        assertEquals(0L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
    }

    // ---------------------------------------------------------------- R6 · 气压

    @Test
    fun `R6 气压 FALLBACK 手机优先 30s 掉线 120s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.PHONE_FIRST, rule.sourcePreference)
        assertEquals(30_000L, rule.switchDebounceMs)
        assertEquals(120_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    // ---------------------------------------------------------------- R7 · 海拔

    @Test
    fun `R7 海拔 FALLBACK 手机优先 30s 掉线 120s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.ALTITUDE)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.PHONE_FIRST, rule.sourcePreference)
        assertEquals(30_000L, rule.switchDebounceMs)
        assertEquals(120_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    // ---------------------------------------------------------------- R8 · 爬升

    @Test
    fun `R8 爬升 FALLBACK 手机优先 60s 掉线 整个记录期锁定 首次锁定 禁止融合`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.ASCENT)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.PHONE_FIRST, rule.sourcePreference)
        assertEquals(60_000L, rule.switchDebounceMs)
        assertEquals(ArbitrationRule.HOLD_FOREVER_MS, rule.minHoldMs)
        assertTrue(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
    }

    // ---------------------------------------------------------------- R5 · 步数

    @Test
    fun `R5 步数 FALLBACK 设备优先 60s 掉线 整个记录期锁定 首次锁定 禁止融合`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.STEPS)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.WEARABLE_FIRST, rule.sourcePreference)
        assertEquals(60_000L, rule.switchDebounceMs)
        assertEquals(ArbitrationRule.HOLD_FOREVER_MS, rule.minHoldMs)
        assertTrue(rule.freezeOnFirstValid)
        assertFalse(rule.fusionAllowed)
    }

    // ------------------------------------------------------- R9 · 配速 / 速度

    @Test
    fun `R9 配速 FALLBACK 手机优先 30s 掉线 120s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PACE)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.PHONE_FIRST, rule.sourcePreference)
        assertEquals(30_000L, rule.switchDebounceMs)
        assertEquals(120_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    @Test
    fun `R9 速度 FALLBACK 手机优先 30s 掉线 120s 锁定 融合总闸开`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.SPEED)

        assertEquals(ArbitrationStrategy.FALLBACK, rule.strategy)
        assertEquals(SourcePreference.PHONE_FIRST, rule.sourcePreference)
        assertEquals(30_000L, rule.switchDebounceMs)
        assertEquals(120_000L, rule.minHoldMs)
        assertFalse(rule.freezeOnFirstValid)
        assertTrue(rule.fusionAllowed)
        assertNull(rule.strategy.fusionMethod)
    }

    // ------------------------------------------------------------------ 规律

    @Test
    fun `规律一 生理量只有设备侧候选`() {
        listOf(
            MetricClass.HEART_RATE,
            MetricClass.SPO2,
            MetricClass.TEMPERATURE,
            MetricClass.STRESS,
            // ⚠ 睡眠也在这条规律里（手机没有睡眠源 ⇒ 只有设备侧候选）
            //   —— 它的规则行是**历史占位**（不进数值仲裁），但这一条**事实**依然为真。
            MetricClass.SLEEP,
        ).forEach { metric ->
            assertEquals(
                "$metric 应当只有设备侧候选",
                SourcePreference.WEARABLE_ONLY,
                DefaultArbitrationRules.ruleFor(metric).sourcePreference,
            )
        }
    }

    @Test
    fun `规律二 环境量与GPS派生量手机优先`() {
        listOf(
            MetricClass.PRESSURE,
            MetricClass.ALTITUDE,
            MetricClass.ASCENT,
            MetricClass.PACE,
            MetricClass.SPEED,
        ).forEach { metric ->
            assertEquals(
                "$metric 应当手机优先",
                SourcePreference.PHONE_FIRST,
                DefaultArbitrationRules.ruleFor(metric).sourcePreference,
            )
        }
    }

    @Test
    fun `规律二之例外 步数设备优先`() {
        assertEquals(
            SourcePreference.WEARABLE_FIRST,
            DefaultArbitrationRules.ruleFor(MetricClass.STEPS).sourcePreference,
        )
    }

    @Test
    fun `规律三 累加量不可融合且必须锁定`() {
        // ⚠⚠ **审查修复：SPC-4-01** —— 原来只枚举 `STEPS, ASCENT`
        //   ⇒ ⇒ **活动距离**（`DISTANCE`）与**活动卡路里**（`CALORIES`）的可累加量规则**零断言**
        //   ⇒ ⇒ 现在补齐（规格：PRD **F-WEAR-46** ④ / **F-WEAR-47** ③
        //   「可累加量 ⇒ 与步数同规则（**设备优先 + 记录期冻结 + 禁止融合**）」）。
        listOf(
            MetricClass.STEPS,
            MetricClass.ASCENT,
            MetricClass.DISTANCE,
            MetricClass.CALORIES,
        ).forEach { metric ->
            val rule = DefaultArbitrationRules.ruleFor(metric)
            assertFalse("$metric 不可融合", rule.fusionAllowed)
            assertTrue("$metric 必须首次锁定", rule.freezeOnFirstValid)
            assertEquals("$metric 是可累加量", true, metric.isCumulative)
        }
    }

    @Test
    fun `规律三之补充 活动距离与活动卡路里与步数同规则`() {
        // ⚠ **设备优先**（不是手机优先 —— 设备侧计步 / 距离 / 卡路里是权威源）
        listOf(MetricClass.DISTANCE, MetricClass.CALORIES).forEach { metric ->
            val rule = DefaultArbitrationRules.ruleFor(metric)
            assertEquals("$metric 应当设备优先", SourcePreference.WEARABLE_FIRST, rule.sourcePreference)
        }
        // ⚠ **整个记录期冻结**（切源会让累计值跳变 ⇒ 记录期中途换源的累计值不可解释）
        listOf(MetricClass.DISTANCE, MetricClass.CALORIES).forEach { metric ->
            val rule = DefaultArbitrationRules.ruleFor(metric)
            assertEquals("$metric 应当整个记录期锁定", ArbitrationRule.HOLD_FOREVER_MS, rule.minHoldMs)
        }
        // ⚠ **禁止融合**（两源相加 = 重复计数）
        listOf(MetricClass.DISTANCE, MetricClass.CALORIES).forEach { metric ->
            val rule = DefaultArbitrationRules.ruleFor(metric)
            assertFalse("$metric 禁止融合", rule.fusionAllowed)
        }
    }

    @Test
    fun `融合总闸开着但缺省策略一律不融合`() {
        // ⚠⚠ **G2 红线「融合默认关」** 的真正落点（审查修复：STD-4-06）
        //   —— 缺省表里的「融合 = 关」说的是**缺省策略**（不是 `fusionAllowed`）。
        listOf(
            MetricClass.HEART_RATE,
            MetricClass.SPO2,
            MetricClass.TEMPERATURE,
            MetricClass.STRESS,
            MetricClass.PRESSURE,
            MetricClass.ALTITUDE,
            MetricClass.PACE,
            MetricClass.SPEED,
        ).forEach { metric ->
            val rule = DefaultArbitrationRules.ruleFor(metric)
            assertTrue("$metric 的融合总闸是开的", rule.fusionAllowed)
            assertEquals("$metric 的缺省策略是回退", ArbitrationStrategy.FALLBACK, rule.strategy)
            assertNull("$metric 的缺省策略没有融合方法", rule.strategy.fusionMethod)
        }
    }

    @Test
    fun `规律四 设备属性族不合并不回退`() {
        listOf(MetricClass.BATTERY, MetricClass.DEVICE_INFO).forEach { metric ->
            assertEquals(
                "$metric 应当按设备各自透传",
                ArbitrationStrategy.PER_DEVICE,
                DefaultArbitrationRules.ruleFor(metric).strategy,
            )
            assertEquals(MetricFamily.DEVICE_PROPERTY, metric.family)
        }
    }

    @Test
    fun `缺省规则不写死具体设备 只表达候选源类别偏好`() {
        // 真机实测目标手机没有气压计 ⇒ 缺省规则不能假定某个 deviceId 存在
        DefaultArbitrationRules.rules.values.forEach { rule ->
            assertTrue(
                "${rule.metric} 的缺省规则不应写死具体源",
                rule.priority.isEmpty(),
            )
        }
    }

    @Test
    fun `掉线判定按数据类的上报节奏 不统一`() {
        val debounces = MetricClass.entries.map { DefaultArbitrationRules.ruleFor(it).switchDebounceMs }.toSet()
        assertTrue("掉线阈值应当按数据类不同", debounces.size >= 4)
    }
}
