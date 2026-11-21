package com.gohiking.core.wearable.arbitration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 仲裁引擎（PRD §6.11.3 缺省规则表 + DEV §9.3 **D-99**）的行为断言。
 *
 * 覆盖：FALLBACK 选源与回退、滞回（[ArbitrationRule.switchDebounceMs] / [ArbitrationRule.minHoldMs]）、
 * MEDIAN_FUSE（中位数、不是算术平均）、EXCLUSIVE（不回退）、PER_DEVICE（不合并）、
 * freezeOnFirstValid（锁定后不回退）、以及 G4 红线（**绝不输出 0**）。
 *
 * ⚠ **睡眠不进数值仲裁**（走区间仲裁 `domain.mergeSleepNights`；PRD v1.68 ㊱③ / D-125 ①）
 *   ⇒ ⇒ **本文件不把睡眠喂进仲裁引擎**（审查修复：SPC-4-07 —— 原来那两条 EXCLUSIVE 用例
 *   用了 `MetricClass.SLEEP` ⇒ 把「规格明说不成立」的路径钉成了契约 ⇒ 已改成
 *   **显式构造的 EXCLUSIVE 规则 + 非睡眠数据类**）。
 *
 * ⚠ 时间全部由参数传入（`nowMs`）⇒ 用例完全确定。
 */
class ArbitrationEngineTest {

    private val engine = ArbitrationEngine()

    // ------------------------------------------------------------------ FALLBACK

    @Test
    fun `FALLBACK 按缺省优先级选源 气压手机优先`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE)
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(channel = "barometer")

        val outcome = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(
                candidate(watch, 1005.0, receivedAtMs = 1_000L),
                candidate(phone, 1013.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals(1013.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals(phone.id, outcome.values.single().source?.id)
    }

    @Test
    fun `缺省优先级按实际存在的源排序 手机没有该源时选设备`() {
        // 真机实测目标手机没有气压计 ⇒ 气压实际只有「设备」一个候选源
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE)
        val watch = wearableSource(channel = "barometer")

        val outcome = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(watch, 1005.0, receivedAtMs = 1_000L)),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals(watch.id, outcome.values.single().source?.id)
        assertEquals(1005.0, requireNotNull(outcome.values.single().value), 1e-9)
    }

    @Test
    fun `高优先级源掉线后回退到下一个`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE)
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(channel = "barometer")

        // 第一步：手机没报（没有气压计）⇒ 只有设备可选
        val first = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(watch, 1005.0, receivedAtMs = 0L)),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(watch.id, first.values.single().source?.id)

        // 第二步：设备掉线（40 s > 30 s 掉线阈值），手机上线 ⇒ 回退到手机
        val second = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(phone, 1013.0, receivedAtMs = 40_000L)),
            rule = rule,
            nowMs = 40_000L,
            state = first.state,
        )

        assertEquals(phone.id, second.values.single().source?.id)
        assertEquals(1013.0, requireNotNull(second.values.single().value), 1e-9)
        assertNotNull("切源应当留下切换事件", second.switchEvent)
        assertEquals(watch.id, second.switchEvent?.fromSourceId)
        assertEquals(phone.id, second.switchEvent?.toSourceId)
    }

    @Test
    fun `显式优先级优先于类别偏好`() {
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(channel = "barometer")
        val rule = customRule(
            metric = MetricClass.PRESSURE,
            priority = listOf(watch.id),
            sourcePreference = SourcePreference.PHONE_FIRST,
            switchDebounceMs = 30_000L,
            minHoldMs = 120_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(
                candidate(watch, 1005.0, receivedAtMs = 1_000L),
                candidate(phone, 1013.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals(watch.id, outcome.values.single().source?.id)
    }

    // ------------------------------------------------------------------ 滞回

    @Test
    fun `更优类别出现时立即切换 不被保持期压住`() {
        // 气压 = 手机优先（手表戴在手腕上会加热气压计 ⇒ 读数系统性偏高）
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE) // minHold 120 s
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(channel = "barometer")

        // 第一步：**只有设备**报了 ⇒ 先用它（此刻没有更好的候选）
        val first = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(watch, 1005.0, receivedAtMs = 0L)),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(watch.id, first.values.single().source?.id)

        // 第二步：手机 1 s 后上报 ⇒ **立即**改用手机
        // ⚠ 若这里被 120 s 保持期压住 ⇒ 「气压手机优先」在设备先报的那 1 秒里就失效了，
        // 用户会看到一段系统性偏高的读数（比数值抖一下更糟）。
        val second = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(
                candidate(watch, 1005.0, receivedAtMs = 0L),
                candidate(phone, 1013.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
            state = first.state,
        )
        assertEquals(phone.id, second.values.single().source?.id)
        assertEquals(1013.0, requireNotNull(second.values.single().value), 1e-9)
        assertNotNull("应当产生切源事件", second.switchEvent)
    }

    @Test
    fun `更劣类别出现时保持原源 不立即降级`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE)
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(channel = "barometer")

        // 手机生效（气压手机优先）
        val first = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(
                candidate(phone, 1013.0, receivedAtMs = 0L),
                candidate(watch, 1005.0, receivedAtMs = 0L),
            ),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(phone.id, first.values.single().source?.id)

        // 设备出现（更劣类别）⇒ **不**立刻降级：手机还没被判掉线（滞回管的就是这件事）
        val second = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(
                candidate(phone, 1013.0, receivedAtMs = 0L),
                candidate(watch, 1005.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
            state = first.state,
        )
        assertEquals(phone.id, second.values.single().source?.id)
        assertNull("不该产生切源事件", second.switchEvent)
    }

    @Test
    fun `短暂断流不切源 超过掉线阈值才切源`() {
        // ⚠⚠ **审查修复：STD-4-12** —— 这里测的是 **气压**（`MetricClass.PRESSURE`）
        //   ⇒ 它的**掉线判定 = 30 s**（PRD §6.11.3 缺省表：「气压 | 回退 | 手机 > 设备 | 30 s | 120 s | 否 | 关」）
        //   ⇒ ⚠ **别与「压力」（`MetricClass.STRESS`）搞混** —— 压力才是「掉线 120 s / 锁定 300 s」。
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE) // 气压：掉线判定 30 s
        val phone = phoneSource(channel = "barometer")
        val watch = wearableSource(channel = "barometer")

        val first = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(
                candidate(phone, 1013.0, receivedAtMs = 0L),
                candidate(watch, 1005.0, receivedAtMs = 0L),
            ),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(phone.id, first.values.single().source?.id)

        // 短暂断流：手机 20 s 没报（< 30 s 阈值）⇒ 不切源
        val brief = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(watch, 1005.0, receivedAtMs = 0L)),
            rule = rule,
            nowMs = 20_000L,
            state = first.state,
        )
        assertNull("短暂断流不应产生切换事件", brief.switchEvent)
        assertEquals("短暂断流不切源", phone.id, brief.state.activeSourceId)
        assertEquals(phone.id, brief.values.single().source?.id)
        assertNull("没有新鲜值就输出空 绝不是 0", brief.values.single().value)

        // 超过阈值：手机判定掉线 ⇒ 切到设备
        val later = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(watch, 1005.0, receivedAtMs = 40_000L)),
            rule = rule,
            nowMs = 40_000L,
            state = brief.state,
        )
        assertEquals(watch.id, later.values.single().source?.id)
        assertNotNull(later.switchEvent)
    }

    @Test
    fun `切换后立刻出现旧源数据不回切`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1", channel = "heart-rate")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1", channel = "heart-rate")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            priority = listOf(ring.id, watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        // 初始：戒指（优先级更高）生效
        val first = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 70.0, receivedAtMs = 0L),
                candidate(watch, 80.0, receivedAtMs = 0L),
            ),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(ring.id, first.values.single().source?.id)

        // 戒指掉线（20 s > 10 s）⇒ 切到手表
        val switched = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(candidate(watch, 80.0, receivedAtMs = 20_000L)),
            rule = rule,
            nowMs = 20_000L,
            state = first.state,
        )
        assertEquals(watch.id, switched.values.single().source?.id)
        assertNotNull(switched.switchEvent)

        // 戒指 1 s 后就回来了 ⇒ **不回切**（minHold 60 s 未到）
        val comeback = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 72.0, receivedAtMs = 21_000L),
                candidate(watch, 80.0, receivedAtMs = 20_000L),
            ),
            rule = rule,
            nowMs = 21_000L,
            state = switched.state,
        )
        assertEquals(watch.id, comeback.values.single().source?.id)
        assertEquals(80.0, requireNotNull(comeback.values.single().value), 1e-9)
        assertNull("保持期内不应切换", comeback.switchEvent)

        // 保持期过后 ⇒ 允许回切
        val afterHold = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 72.0, receivedAtMs = 90_000L),
                candidate(watch, 80.0, receivedAtMs = 90_000L),
            ),
            rule = rule,
            nowMs = 90_000L,
            state = comeback.state,
        )
        assertEquals(ring.id, afterHold.values.single().source?.id)
        assertNotNull("保持期过后允许回切", afterHold.switchEvent)
    }

    // ------------------------------------------------------------- MEDIAN_FUSE

    @Test
    fun `MEDIAN_FUSE 取中位数 不是算术平均`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val band = wearableSource(vendorId = "standard-hrs", deviceId = "band-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id, watch.id, band.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 70.0, receivedAtMs = 1_000L),
                candidate(band, 200.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        val value = requireNotNull(outcome.values.single().value)
        assertEquals("中位数是 70", 70.0, value, 1e-9)
        assertNotEquals("绝不能是算术平均 110", 110.0, value, 1e-9)
        // ⚠ 融合值**自成一个来源**（所有者裁定 2026-11-19：「这个汇总值也算是来源的一种」）
        //   ⇒ 不能再挂在某个贡献源名下（那会让界面把「3 个源的中位数」显示成「源 A 的值」）。
        assertEquals("融合值自成一个来源", FusedSource.ID, outcome.values.single().source?.id)
        assertNotEquals("不能挂在贡献源名下", ring.id, outcome.values.single().source?.id)
    }

    @Test
    fun `MEDIAN_FUSE 只有一源时退化为 FALLBACK`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(candidate(ring, 60.0, receivedAtMs = 1_000L)),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals(60.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals(ring.id, outcome.values.single().source?.id)
        assertNotEquals("单源没有融合 ⇒ 不是融合源", FusedSource.ID, outcome.values.single().source?.id)
    }

    @Test
    fun `融合缺省关 缺省规则不会融合`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val band = wearableSource(vendorId = "standard-hrs", deviceId = "band-1")
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)

        // 同类设备按稳定标识排序 ⇒ 手表（huawei-watch）排第一
        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 200.0, receivedAtMs = 1_000L),
                candidate(band, 70.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals("缺省是 FALLBACK ⇒ 取优先级最高的源", 200.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertNotEquals("绝不能是中位数 70", 70.0, requireNotNull(outcome.values.single().value), 1e-9)
    }

    @Test
    fun `禁止融合的数据类即使策略是 MEDIAN_FUSE 也不融合`() {
        val phone = phoneSource(channel = "gps")
        val watch = wearableSource(channel = "barometer")
        val rule = customRule(
            metric = MetricClass.STEPS,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(watch.id, phone.id),
            switchDebounceMs = 60_000L,
            minHoldMs = 60_000L,
            fusionAllowed = false,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = listOf(
                candidate(watch, 100.0, receivedAtMs = 1_000L),
                candidate(phone, 40.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals(100.0, requireNotNull(outcome.values.single().value), 1e-9)
    }

    // ------------------------------------------------ 融合源身份（2026-11-19 所有者裁定）

    @Test
    fun `融合时报出融合源身份 不是任何一个贡献源`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id, watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 80.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        val source = requireNotNull(outcome.values.single().source)
        assertEquals("值仍是中位数 70", 70.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertEquals("融合值自成一个来源", FusedSource.ID, source.id)
        assertEquals(SourceKind.FUSED, source.kind)
        assertNotEquals("不能挂在贡献源名下", ring.id, source.id)
        assertNotEquals("不能挂在贡献源名下", watch.id, source.id)
        assertNull("融合源不是任何一台设备", source.deviceId)
        assertNull("融合源没有设备自述名", source.deviceName)
    }

    @Test
    fun `融合源的显示名留空 本地化交给 UI 层`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id, watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 80.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        val source = requireNotNull(outcome.values.single().source)
        assertEquals("wearable 层不产出本地化文案", "", source.displayName)
        // 落库两列：sourceId = 融合 wire 串；sourceName = null（空串归一成 null ⇒ 绝不写空串）
        val sample = source.toSampleSource()
        assertEquals("FUSED|fused||median", sample.sourceId)
        assertNull("没有本地化名 ⇒ 不写显示名快照", sample.sourceName)
    }

    @Test
    fun `融合关闭时报出来源与既有语义完全一致`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id, watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
            fusionAllowed = false,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 80.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals("融合关闭 ⇒ 仍是 FALLBACK 的那个源", ring.id, outcome.values.single().source?.id)
        assertEquals(60.0, requireNotNull(outcome.values.single().value), 1e-9)
        assertNotEquals(FusedSource.ID, outcome.values.single().source?.id)
    }

    @Test
    fun `其它三种策略的报出来源一律不变`() {
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1", channel = "heart-rate")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1", channel = "heart-rate")
        val candidates = listOf(
            candidate(ring, 60.0, receivedAtMs = 1_000L),
            candidate(watch, 80.0, receivedAtMs = 1_000L),
        )

        val fallback = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = candidates,
            rule = customRule(
                metric = MetricClass.HEART_RATE,
                strategy = ArbitrationStrategy.FALLBACK,
                priority = listOf(ring.id),
                switchDebounceMs = 10_000L,
                minHoldMs = 60_000L,
            ),
            nowMs = 1_000L,
        )
        assertEquals("FALLBACK 不变", ring.id, fallback.values.single().source?.id)
        assertEquals(60.0, requireNotNull(fallback.values.single().value), 1e-9)

        val exclusive = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = candidates,
            rule = customRule(
                metric = MetricClass.HEART_RATE,
                strategy = ArbitrationStrategy.EXCLUSIVE,
                priority = listOf(ring.id),
                switchDebounceMs = 10_000L,
                minHoldMs = 60_000L,
            ),
            nowMs = 1_000L,
        )
        assertEquals("EXCLUSIVE 不变", ring.id, exclusive.values.single().source?.id)

        val perDevice = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = candidates,
            rule = customRule(
                metric = MetricClass.HEART_RATE,
                strategy = ArbitrationStrategy.PER_DEVICE,
                switchDebounceMs = 10_000L,
                minHoldMs = 60_000L,
            ),
            nowMs = 1_000L,
        )
        assertEquals(
            "PER_DEVICE 不变",
            setOf(ring.id, watch.id),
            perDevice.values.mapNotNull { it.source?.id }.toSet(),
        )
        perDevice.values.forEach { value ->
            assertNotEquals("其它策略绝不产出融合源", FusedSource.ID, value.source?.id)
        }
    }

    @Test
    fun `融合不改变内部状态 生效源仍是贡献源`() {
        // ⚠ 融合只改「对外报出来的来源」；选源 / 滞回 / 切源事件那条链**照旧走贡献源**
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id, watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 80.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals("内部生效源仍是贡献源", ring.id, outcome.state.activeSourceId)
        assertNotEquals(FusedSource.ID, outcome.state.activeSourceId)
    }

    @Test
    fun `首次锁定锁的是贡献源 不是融合身份`() {
        // ⚠ 融合身份**不是候选源** ⇒ 锁上去后 [frozenOutcome] 再也匹配不到任何候选
        //   ⇒ 整个记录期的值会被锁成空。（今天禁止融合的数据类走不到这里，但约束要写死。）
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")
        val watch = wearableSource(vendorId = "huawei-watch", deviceId = "watch-1")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.MEDIAN_FUSE,
            priority = listOf(ring.id, watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
            freezeOnFirstValid = true,
        )

        val first = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 60.0, receivedAtMs = 1_000L),
                candidate(watch, 80.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertEquals("锁定的是贡献源", ring.id, first.state.frozenSource?.id)
        assertNotEquals(FusedSource.ID, first.state.frozenSource?.id)

        // 锁定后仍能取到值（不会因为锁了融合身份而锁成空）
        val later = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(ring, 70.0, receivedAtMs = 2_000L),
                candidate(watch, 90.0, receivedAtMs = 2_000L),
            ),
            rule = rule,
            nowMs = 2_000L,
            state = first.state,
        )
        assertNotNull("锁定后不能锁成空", later.values.single().value)
        assertEquals(70.0, requireNotNull(later.values.single().value), 1e-9)
    }

    // --------------------------------------------------------------- EXCLUSIVE

    @Test
    fun `EXCLUSIVE 主源无值时输出空 不回退`() {
        // ⚠⚠ **审查修复：SPC-4-07** —— 原来这里用 `MetricClass.SLEEP` 把睡眠**喂进数值仲裁引擎**
        //   ⇒ ⇒ 把一条规格明说「**不成立**」的路径钉成了契约
        //   （PRD v1.68 ㊱③ / DEV §9.3 **D-125** ①：睡眠**压根不进仲裁引擎**）
        //   ⇒ ⇒ 现在改用**显式构造的 EXCLUSIVE 规则**测**策略本身**的行为。
        val watch = wearableSource(channel = "heart-rate")
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1", channel = "heart-rate")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.EXCLUSIVE,
            priority = listOf(watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(
                candidate(watch, null, receivedAtMs = 1_000L),
                candidate(ring, 70.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        assertNull("主源无值就输出空", outcome.values.single().value)
        assertNotNull("输出仍保留来源", outcome.values.single().source)
        assertEquals("不回退到别的源", watch.id, outcome.values.single().source?.id)
    }

    @Test
    fun `EXCLUSIVE 主源掉线后也不改用别的源`() {
        val watch = wearableSource(channel = "heart-rate")
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1", channel = "heart-rate")
        val rule = customRule(
            metric = MetricClass.HEART_RATE,
            strategy = ArbitrationStrategy.EXCLUSIVE,
            priority = listOf(watch.id),
            switchDebounceMs = 10_000L,
            minHoldMs = 60_000L,
        )

        val first = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(candidate(watch, 70.0, receivedAtMs = 0L)),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(watch.id, first.values.single().source?.id)

        val later = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(candidate(ring, 60.0, receivedAtMs = 10_000L)),
            rule = rule,
            nowMs = 10_000L,
            state = first.state,
        )

        assertNull("EXCLUSIVE 不回退", later.values.single().value)
        assertEquals(watch.id, later.values.single().source?.id)
    }

    // -------------------------------------------------------------- PER_DEVICE

    @Test
    fun `PER_DEVICE 两台设备各出各的 不合并`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.BATTERY)
        val watch = wearableSource(deviceId = "watch-1")
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")

        val outcome = engine.arbitrate(
            metric = MetricClass.BATTERY,
            candidates = listOf(
                candidate(watch, 80.0, receivedAtMs = 1_000L),
                candidate(ring, 30.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        val result = outcome.result as ArbitrationResult.PerDevice
        assertEquals("两台设备各一组", 2, result.groups.size)
        assertEquals(
            80.0,
            requireNotNull(result.groups.first { it.deviceKey == "watch-1" }.values.single().value),
            1e-9,
        )
        assertEquals(
            30.0,
            requireNotNull(result.groups.first { it.deviceKey == "ring-1" }.values.single().value),
            1e-9,
        )
        assertEquals("不合并成一条", 2, outcome.values.size)
        assertNull("PER_DEVICE 不产生切换事件", outcome.switchEvent)
    }

    @Test
    fun `PER_DEVICE 一台设备没电不影响另一台`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.BATTERY)
        val watch = wearableSource(deviceId = "watch-1")
        val ring = wearableSource(vendorId = "jring", deviceId = "ring-1")

        val outcome = engine.arbitrate(
            metric = MetricClass.BATTERY,
            candidates = listOf(
                candidate(watch, null, receivedAtMs = 1_000L),
                candidate(ring, 30.0, receivedAtMs = 1_000L),
            ),
            rule = rule,
            nowMs = 1_000L,
        )

        val result = outcome.result as ArbitrationResult.PerDevice
        assertNull(result.groups.first { it.deviceKey == "watch-1" }.values.single().value)
        assertEquals(
            30.0,
            requireNotNull(result.groups.first { it.deviceKey == "ring-1" }.values.single().value),
            1e-9,
        )
    }

    // ----------------------------------------------------- freezeOnFirstValid

    @Test
    fun `freezeOnFirstValid 锁定后主源掉线也不回退`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.STEPS)
        val watch = wearableSource(deviceId = "watch-1", channel = "step-counter")
        val phone = phoneSource(channel = "step-counter")

        // 首次：设备优先 ⇒ 选中设备并锁定
        val first = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = listOf(
                candidate(watch, 100.0, receivedAtMs = 0L),
                candidate(phone, 50.0, receivedAtMs = 0L),
            ),
            rule = rule,
            nowMs = 0L,
        )
        assertEquals(100.0, requireNotNull(first.values.single().value), 1e-9)
        assertEquals(watch.id, first.values.single().source?.id)
        assertEquals(watch.id, first.state.frozenSource?.id)

        // 设备掉线（100 s > 60 s 阈值），手机有值 ⇒ 仍然不回退
        val later = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = listOf(candidate(phone, 150.0, receivedAtMs = 100_000L)),
            rule = rule,
            nowMs = 100_000L,
            state = first.state,
        )
        assertNull("锁定后不回退到别的源", later.values.single().value)
        assertEquals("仍保留锁定源作为来源", watch.id, later.values.single().source?.id)
        assertNull("锁定期间不产生切换事件", later.switchEvent)
    }

    @Test
    fun `freezeOnFirstValid 锁定后该源恢复仍然用它`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.STEPS)
        val watch = wearableSource(deviceId = "watch-1", channel = "step-counter")
        val phone = phoneSource(channel = "step-counter")

        val first = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = listOf(
                candidate(watch, 100.0, receivedAtMs = 0L),
                candidate(phone, 50.0, receivedAtMs = 0L),
            ),
            rule = rule,
            nowMs = 0L,
        )

        val later = engine.arbitrate(
            metric = MetricClass.STEPS,
            candidates = listOf(
                candidate(watch, 220.0, receivedAtMs = 100_000L),
                candidate(phone, 150.0, receivedAtMs = 100_000L),
            ),
            rule = rule,
            nowMs = 100_000L,
            state = first.state,
        )

        assertEquals(220.0, requireNotNull(later.values.single().value), 1e-9)
        assertEquals(watch.id, later.values.single().source?.id)
    }

    // ------------------------------------------------------------ G4 红线

    @Test
    fun `候选源为空时输出空 绝不产出 0`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = emptyList(),
            rule = rule,
            nowMs = 1_000L,
        )

        assertNull("无候选源必须输出空", outcome.values.single().value)
        assertNull(outcome.values.single().source)
    }

    @Test
    fun `候选源没有值时输出空 绝不产出 0`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)
        val watch = wearableSource()

        val outcome = engine.arbitrate(
            metric = MetricClass.HEART_RATE,
            candidates = listOf(candidate(watch, null, receivedAtMs = 1_000L)),
            rule = rule,
            nowMs = 1_000L,
        )

        assertNull("设备没上报必须输出空", outcome.values.single().value)
        assertEquals(watch.id, outcome.values.single().source?.id)
    }

    @Test
    fun `所有策略下都不会产出 0`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)
        val watch = wearableSource()

        listOf(
            ArbitrationStrategy.FALLBACK,
            ArbitrationStrategy.MEDIAN_FUSE,
            ArbitrationStrategy.MAX_FUSE,
            ArbitrationStrategy.MIN_FUSE,
            ArbitrationStrategy.EXCLUSIVE,
            ArbitrationStrategy.PER_DEVICE,
        ).forEach { strategy ->
            val outcome = engine.arbitrate(
                metric = MetricClass.HEART_RATE,
                candidates = listOf(candidate(watch, null, receivedAtMs = 1_000L)),
                rule = rule.copy(strategy = strategy),
                nowMs = 1_000L,
            )
            outcome.values.forEach { value ->
                assertNull("$strategy 不该产出 0", value.value)
            }
        }
    }

    // ---------------------------------------------------------- 其它不变量

    @Test
    fun `输出永远带来源`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.PRESSURE)
        val phone = phoneSource(channel = "barometer")

        val outcome = engine.arbitrate(
            metric = MetricClass.PRESSURE,
            candidates = listOf(candidate(phone, 1013.0, receivedAtMs = 1_000L)),
            rule = rule,
            nowMs = 1_000L,
        )

        assertNotNull("输出必须带来源", outcome.values.single().source)
        assertEquals(phone.id, outcome.values.single().source?.id)
        assertEquals(1_000L, outcome.values.single().measuredAtMs)
        assertEquals(1_000L, outcome.values.single().receivedAtMs)
    }

    @Test
    fun `规则与数据类不匹配时立刻失败`() {
        val rule = DefaultArbitrationRules.ruleFor(MetricClass.HEART_RATE)
        try {
            engine.arbitrate(
                metric = MetricClass.PRESSURE,
                candidates = emptyList(),
                rule = rule,
                nowMs = 1_000L,
            )
            throw AssertionError("规则与数据类不匹配时应当抛异常")
        } catch (expected: IllegalArgumentException) {
            // 预期
        }
    }
}
