package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * **三种融合策略**（取中位数 / 取最大值 / 取最小值）的行为断言。
 *
 * ## 为什么要有这个文件（所有者 2026-11-19 裁定 + 真机实证）
 *
 * 真机：步数开了「多源取中位数」后 ⇒ 手机在桌上**没动、报 0 步** ⇒ 只有 2 个源时
 * **中位数 == 平均值** ⇒ 融合值 ≈ **手表的一半**（15:30 手表 28 → 融合 14；
 * 16:30 手表 265 → 融合 132.5）⇒ **数字偏小一半**。
 * ⇒ 「取所有源中最大值」正好解决：**手机报 0 时取手表那个真实值**。
 *
 * ⚠ 三种融合策略**共用同一条选源链** ⇒ 差别只在「最后那一步怎么合并」+「报出哪个融合身份」。
 * ⚠ 时间全部由参数传入（`nowMs`）⇒ 用例完全确定。
 */
class ArbitrationFusionStrategyTest {

    private val engine = ArbitrationEngine()

    /** 手表（真实值 116 步）。 */
    private val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1", channel = "steps")

    /** 手机（**放在桌上没动 ⇒ 报 0 步**）。 */
    private val phone = phoneSource(channel = "step-counter")

    /** 两源（手表 116 / 手机 0）。 */
    private val candidates = listOf(
        candidate(watch, 116.0, receivedAtMs = 1_000L),
        candidate(phone, 0.0, receivedAtMs = 1_000L),
    )

    /** 手工规则（步数 + 指定策略 + 手表优先）。 */
    private fun rule(
        strategy: ArbitrationStrategy,
        fusionAllowed: Boolean = true,
        freezeOnFirstValid: Boolean = false,
    ) = customRule(
        metric = MetricClass.STEPS,
        strategy = strategy,
        priority = listOf(watch.id, phone.id),
        switchDebounceMs = 60_000L,
        minHoldMs = 60_000L,
        freezeOnFirstValid = freezeOnFirstValid,
        fusionAllowed = fusionAllowed,
    )

    // ------------------------------------------------------------- 取最大值

    @Test
    fun `MAX_FUSE 取所有源里的最大值 手机报 0 时取手表那个真实值`() {
        val outcome = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.MAX_FUSE),
            nowMs = 1_000L,
        )

        // ⚠ 手机报 0 ⇒ **不能**把真实值拉下来（取中位数会得到 58 ≈ 一半）
        assertEquals("取最大 ⇒ 116", 116.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals(
            "来源是「取最大值」的融合身份",
            "FUSED|fused||max",
            outcome.values.single().source?.id?.wire,
        )
        assertEquals(SourceKind.FUSED, outcome.values.single().source?.kind)
    }

    @Test
    fun `MAX_FUSE 不是算术平均`() {
        val outcome = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.MAX_FUSE),
            nowMs = 1_000L,
        )

        assertNotEquals("绝不能是平均值 58", 58.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals(
            "来源是「取最大值」的融合身份",
            "FUSED|fused||max",
            outcome.values.single().source?.id?.wire,
        )
    }

    @Test
    fun `MAX_FUSE 取的是最大值 不是优先级最高的那个源的值`() {
        // ⚠ 优先级最高的源报 0，**另一个**源报 116 ⇒ 取最大 ⇒ 值 = 116（**不是** 0）
        //   ⇒ 这条钉死「值真的来自『取最大』，而不是来自选中的那个源」。
        val outcome = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = customRule(
                metric = MetricClass.STEPS,
                strategy = ArbitrationStrategy.MAX_FUSE,
                priority = listOf(phone.id, watch.id),
                switchDebounceMs = 60_000L,
                minHoldMs = 60_000L,
            ),
            nowMs = 1_000L,
        )

        assertEquals("取最大 ⇒ 116（不是优先级最高的源的 0）", 116.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals(
            "来源是「取最大值」的融合身份",
            "FUSED|fused||max",
            outcome.values.single().source?.id?.wire,
        )
    }

    // ------------------------------------------------------------- 取最小值

    @Test
    fun `MIN_FUSE 取所有源里的最小值`() {
        val outcome = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.MIN_FUSE),
            nowMs = 1_000L,
        )

        // ⚠ 取最小 = 取**最保守**的那个（这里手机报 0 ⇒ 0）
        assertEquals("取最小 ⇒ 0", 0.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals(
            "来源是「取最小值」的融合身份",
            "FUSED|fused||min",
            outcome.values.single().source?.id?.wire,
        )
        assertEquals(SourceKind.FUSED, outcome.values.single().source?.kind)
    }

    // ------------------------------------------------------------- 中位数不变

    @Test
    fun `MEDIAN_FUSE 仍是中位数 融合 wire 串一个字都不许改`() {
        val outcome = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.MEDIAN_FUSE),
            nowMs = 1_000L,
        )

        assertEquals("中位数 = (116 + 0) / 2 = 58", 58.0, requireNotNull(outcome.values.single().value), 1e-9)
        // ⚠⚠ 老数据的来源列就是这一串 ⇒ **一个字都不许改**
        assertEquals(
            "median 的融合身份不变",
            "FUSED|fused||median",
            outcome.values.single().source?.id?.wire,
        )
    }

    // --------------------------------------------------------- 单源 ⇒ 不融合

    @Test
    fun `三种融合策略在单源时都退化成按优先级取`() {
        listOf(
            ArbitrationStrategy.MEDIAN_FUSE,
            ArbitrationStrategy.MAX_FUSE,
            ArbitrationStrategy.MIN_FUSE,
        ).forEach { strategy ->
            val outcome = engine.arbitrate(
                metric = MetricClass.STEPS,
                candidates = listOf(candidate(watch, 116.0, receivedAtMs = 1_000L)),
                rule = rule(strategy),
                nowMs = 1_000L,
            )

            assertEquals("$strategy 单源 ⇒ 值就是那个源的值", 116.0, requireNotNull(outcome.values.single().value), 1e-9)
            assertEquals("$strategy 单源 ⇒ 来源是那个源", watch.id, outcome.values.single().source?.id)
            assertNotEquals("$strategy 单源 ⇒ 不是融合源", SourceKind.FUSED, outcome.values.single().source?.kind)
        }
    }

    // ----------------------------------------------------- 融合开关关掉 ⇒ 不融合

    @Test
    fun `融合开关关掉时三种策略都不融合`() {
        listOf(
            ArbitrationStrategy.MEDIAN_FUSE,
            ArbitrationStrategy.MAX_FUSE,
            ArbitrationStrategy.MIN_FUSE,
        ).forEach { strategy ->
            val outcome = engine.arbitrate(
                metric = MetricClass.STEPS,
                candidates = candidates,
                rule = rule(strategy, fusionAllowed = false),
                nowMs = 1_000L,
            )

            // ⚠ 融合关 ⇒ 走「按优先级取第一个有数据的」⇒ 手表 116
            assertEquals("$strategy 融合关 ⇒ 按优先级取", 116.0, requireNotNull(outcome.values.single().value), 1e-9)
            assertEquals("$strategy 融合关 ⇒ 来源是选中的源", watch.id, outcome.values.single().source?.id)
            assertNotEquals("$strategy 融合关 ⇒ 不是融合源", SourceKind.FUSED, outcome.values.single().source?.kind)
        }
    }

    // ------------------------------------------- 其它三种策略的行为逐字不变

    @Test
    fun `FALLBACK EXCLUSIVE PER_DEVICE 的行为逐字不变`() {
        val fallback = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.FALLBACK),
            nowMs = 1_000L,
        )
        assertEquals("FALLBACK ⇒ 按优先级取手表", 116.0, requireNotNull(fallback.values.single().value), 1e-9)
        assertEquals("FALLBACK ⇒ 来源是手表", watch.id, fallback.values.single().source?.id)

        val exclusive = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.EXCLUSIVE),
            nowMs = 1_000L,
        )
        assertEquals("EXCLUSIVE ⇒ 只用主源", 116.0, requireNotNull(exclusive.values.single().value), 1e-9)
        assertEquals("EXCLUSIVE ⇒ 来源是主源", watch.id, exclusive.values.single().source?.id)

        val perDevice = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.PER_DEVICE),
            nowMs = 1_000L,
        )
        assertEquals("PER_DEVICE ⇒ 两台设备各出各的", 2, perDevice.values.size)
        perDevice.values.forEach { value ->
            assertNotEquals("PER_DEVICE 绝不产出融合源", SourceKind.FUSED, value.source?.kind)
        }
    }

    // ------------------------------------------------- 内部状态：仍然锁贡献源

    @Test
    fun `融合不改变内部生效源 仍然锁贡献源`() {
        // ⚠ 融合身份**不是候选源** ⇒ 锁上去后 [frozenOutcome] 再也匹配不到任何候选
        //   ⇒ 整个记录期的值会被锁成空（另一条 lane 已经修过这条，别改回去）。
        listOf(
            ArbitrationStrategy.MEDIAN_FUSE,
            ArbitrationStrategy.MAX_FUSE,
            ArbitrationStrategy.MIN_FUSE,
        ).forEach { strategy ->
            val outcome = engine.arbitrate(
                metric = MetricClass.STEPS,
                candidates = candidates,
                rule = rule(strategy, freezeOnFirstValid = true),
                nowMs = 1_000L,
            )

            assertEquals("$strategy 内部生效源仍是贡献源", watch.id, outcome.state.activeSourceId)
            assertEquals("$strategy 首次锁定锁的是贡献源", watch.id, outcome.state.frozenSource?.id)
            assertNotEquals("$strategy 绝不能锁成融合身份", SourceKind.FUSED, outcome.state.frozenSource?.kind)
        }
    }

    @Test
    fun `锁定后仍能取到值 不会因为锁了融合身份而锁成空`() {
        val first = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = candidates,
            rule = rule(ArbitrationStrategy.MAX_FUSE, freezeOnFirstValid = true),
            nowMs = 1_000L,
        )
        assertEquals("锁的是手表", watch.id, first.state.frozenSource?.id)

        val later = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = listOf(
                candidate(watch, 200.0, receivedAtMs = 2_000L),
                candidate(phone, 0.0, receivedAtMs = 2_000L),
            ),
            rule = rule(ArbitrationStrategy.MAX_FUSE, freezeOnFirstValid = true),
            nowMs = 2_000L,
            state = first.state,
        )

        assertNotNull("锁定后不能锁成空", later.values.single().value)
        assertEquals("锁定后取手表那个源的值", 200.0, requireNotNull(later.values.single().value), 1e-9)
        assertEquals("锁定后来源仍是手表", watch.id, later.values.single().source?.id)
    }

    // ---------------------------------------------------------- 三个身份互不相同

    @Test
    fun `三个融合方法的身份互不相同`() {
        assertEquals("FUSED|fused||median", FusedSource.REF.id.wire)
        assertEquals("FUSED|fused||max", FusedSource.MAX_REF.id.wire)
        assertEquals("FUSED|fused||min", FusedSource.MIN_REF.id.wire)

        assertNotEquals(FusedSource.ID, FusedSource.MAX_ID)
        assertNotEquals(FusedSource.ID, FusedSource.MIN_ID)
        assertNotEquals(FusedSource.MAX_ID, FusedSource.MIN_ID)
    }
}
