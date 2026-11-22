package com.gohiking.core.data.arbitration

import com.gohiking.core.wearable.arbitration.ArbitrationOverride
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.DataSourceRef
import com.gohiking.core.wearable.arbitration.GranularityScenario
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.arbitration.resolveArbitrationConfig
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **常态链的步数仲裁**（PRD `F-WEAR-44` ⑫ 的前提：常态流程里要有**第二个源**）的单测。
 *
 * 覆盖：
 * - 手机计步样本进仲裁 ⇒ 候选集里有**两个来源**；
 * - 缺省策略（`FALLBACK`）⇒ 输出仍是**手表**的值（行为不变）；
 * - 「多源融合」（`MEDIAN_FUSE`）⇒ 输出 = **中位数**、来源 = **融合（汇总）源**；
 * - 手机链**不可用**（`-1`）⇒ **不提交候选**、**不产出 0**。
 *
 * 纯逻辑（零 Android 依赖、时间由参数传入）⇒ 可 JVM 单测。
 */
class AmbientStepArbitrationTest {

    /** 固定基准时刻（纯逻辑可复现；不依赖当前时间）。 */
    private val t0 = 1_758_240_723_000L

    /** 手机计步器的源身份（`PHONE_SENSOR|phone||step-counter`）。 */
    private val phoneSource = DataSourceRef(
        kind = SourceKind.PHONE_SENSOR,
        vendorId = "phone",
        deviceId = null,
        deviceName = null,
        channel = "step-counter",
        displayName = "本机计步器",
    )

    /** 可穿戴设备的步数源身份（`WEARABLE|huawei-watch|watch-1|steps`）。 */
    private val deviceSource = DataSourceRef(
        kind = SourceKind.WEARABLE,
        vendorId = "huawei-watch",
        deviceId = "watch-1",
        deviceName = "HUAWEI WATCH GT 3 Pro",
        channel = "steps",
        displayName = "HUAWEI WATCH GT 3 Pro",
    )

    /** 一条设备步数样本（**累计值**，与真机驱动交上来的一样）。 */
    private fun deviceSample(value: Double?, atMs: Long = t0) = HealthSample(
        capability = HealthCapability.STEPS,
        value = value,
        measuredAtMs = atMs,
        receivedAtMs = atMs,
        origin = SampleOrigin.DEVICE_SNAPSHOT,
        sourceId = deviceSource.id.wire,
        sourceName = deviceSource.displayName,
    )

    /** 缺省规则（`FALLBACK`，设备优先）。 */
    private fun fallbackRules() = ambientArbitrationRules(
        resolveArbitrationConfig(GranularityScenario.AMBIENT),
    )

    /** 「多源融合」规则（设置里把「步数」的策略改成融合 ⇒ 与界面写进持久化的一模一样）。 */
    private fun medianFuseRules() = ambientArbitrationRules(
        resolveArbitrationConfig(
            scenario = GranularityScenario.AMBIENT,
            overrides = listOf(
                ArbitrationOverride(
                    metric = MetricClass.STEPS,
                    scenario = GranularityScenario.AMBIENT,
                    strategy = ArbitrationStrategy.MEDIAN_FUSE,
                    // ⚠ 界面选了「取中位数」时**同时**打开融合开关（否则用户选了却不生效）。
                    fusionAllowed = true,
                ),
            ),
        ),
    )

    // ————————————————————————— 候选集 —————————————————————————

    @Test
    fun `手机计步样本进仲裁后候选里有两个来源`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(120)
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)

        val wires = arbitration.candidates().map { it.source.id.wire }
        assertEquals("候选集里有两个来源", 2, wires.size)
        assertTrue(wires.contains("PHONE_SENSOR|phone||step-counter"))
        assertTrue(wires.contains("WEARABLE|huawei-watch|watch-1|steps"))
    }

    @Test
    fun `手机链不可用时不提交候选`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        // ⚠ `-1` = 该链不可用（无传感器 / 无权限 / 设备重启回退）
        arbitration.recordPhoneSteps(-1)
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)

        val wires = arbitration.candidates().map { it.source.id.wire }
        assertEquals("不可用的链不进候选集", 1, wires.size)
        assertEquals("WEARABLE|huawei-watch|watch-1|steps", wires.single())
    }

    @Test
    fun `手机链中途失效后候选池里立刻没有它`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(120)
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        assertEquals(2, arbitration.candidates().size)

        // ⚠ 手机重启 ⇒ 累计值倒退 ⇒ 链报 `-1` ⇒ **立刻移走**（不能留着它之前提交的值去融合）
        arbitration.recordPhoneSteps(-1)
        assertEquals(1, arbitration.candidates().size)
        assertEquals(
            "WEARABLE|huawei-watch|watch-1|steps",
            arbitration.candidates().single().source.id.wire,
        )
    }

    // ————————————————————————— 缺省策略：设备优先 —————————————————————————

    @Test
    fun `缺省策略下输出仍是手表的值`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(120)
        // 第一条：建立**本场基准**（累计值 → 本场增量）
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        // 第二条：手表累计 5300 ⇒ 本场增量 300
        val result = arbitration.submitDeviceSample(
            deviceSample(5_300.0, t0 + 60_000),
            deviceSource,
            t0 + 60_000,
        )

        val sample = requireNotNull(requireNotNull(result).sample)
        assertEquals("来源还是手表", "WEARABLE|huawei-watch|watch-1|steps", sample.sourceId)
        assertEquals("值是手表的（不是手机的 120）", 300.0, requireNotNull(sample.value), 1e-9)
        assertTrue("手表赢了 ⇒ 应当落库", result.shouldPersist)
    }

    @Test
    fun `缺省策略下手机赢不了手表`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(9_999)
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        // ⚠ 锚点之后手机又走了 5000 步（口径对齐后它的候选 = 5000，**比手表大得多**）
        arbitration.recordPhoneSteps(14_999)
        val result = arbitration.submitDeviceSample(
            deviceSample(5_300.0, t0 + 60_000),
            deviceSource,
            t0 + 60_000,
        )
        assertEquals(
            "手表优先 ⇒ 手机再大也轮不上",
            "WEARABLE|huawei-watch|watch-1|steps",
            requireNotNull(requireNotNull(result).sample).sourceId,
        )
        assertEquals(300.0, requireNotNull(requireNotNull(result.sample).value), 1e-9)
    }

    // ————————————————————————— 多源融合：中位数 —————————————————————————

    @Test
    fun `多源融合时输出是中位数且来源是融合源`() {
        val arbitration = AmbientStepArbitration(phoneSource, medianFuseRules())
        // ⚠ 手机链在**锚点之前**报过一次（= 锚点那一刻手机的读数 = 120）
        arbitration.recordPhoneSteps(120)
        // 第一条：建立**锚点**（设备累计 5000 ⇒ 增量 0；手机基准 = 120）
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        // 锚点之后：手机又走了 120 步（240 − 120 = 120）；手表累计 5300 ⇒ 增量 300
        arbitration.recordPhoneSteps(240)
        val result = arbitration.submitDeviceSample(
            deviceSample(5_300.0, t0 + 60_000),
            deviceSource,
            t0 + 60_000,
        )

        val sample = requireNotNull(requireNotNull(result).sample)
        // ⚠ 两个候选是**同一区间**的步数 ⇒ 中位数 = (120 + 300) / 2 = 210
        assertEquals("值 = 两源的中位数", 210.0, requireNotNull(sample.value), 1e-9)
        assertNotEquals("来源不能是手表", deviceSource.id.wire, sample.sourceId)
        assertNotEquals("来源不能是手机", phoneSource.id.wire, sample.sourceId)
        // ⚠ 融合源是**独立身份**（`FUSED|fused||median`；`core:wearable` 的 `FusedSource`）
        assertEquals("FUSED|fused||median", sample.sourceId)
        assertTrue("融合值要落库（否则图例里没有「汇总」）", result.shouldPersist)
    }

    @Test
    fun `两个候选是同一区间的步数（口径对齐）`() {
        val arbitration = AmbientStepArbitration(phoneSource, medianFuseRules())
        arbitration.recordPhoneSteps(120) // 锚点那一刻手机的读数 = 120
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        arbitration.recordPhoneSteps(240)
        arbitration.submitDeviceSample(deviceSample(5_300.0, t0 + 60_000), deviceSource, t0 + 60_000)

        val byWire = arbitration.candidates().associateBy { it.source.id.wire }
        // ⚠ 设备候选 = 累计 5300 − 锚点 5000 = **300 步（自锚点起）**
        assertEquals(300.0, requireNotNull(byWire.getValue("WEARABLE|huawei-watch|watch-1|steps").value), 1e-9)
        // ⚠ 手机候选 = 240 − 锚点的 120 = **120 步（自同一锚点起）** ⇒ 与设备**同一区间**
        assertEquals(120.0, requireNotNull(byWire.getValue("PHONE_SENSOR|phone||step-counter").value), 1e-9)
    }

    @Test
    fun `锚点那一刻手机没读数则手机不参选（宁可不融合）`() {
        val arbitration = AmbientStepArbitration(phoneSource, medianFuseRules())
        // ⚠ 设备的首次上报发生在**手机出数之前** ⇒ 锚点的手机基准 = null
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        // 手机后来才有读数 ⇒ ⚠ 但锚点已经定了 ⇒ 口径对不齐 ⇒ 手机**不参选**
        arbitration.recordPhoneSteps(240)
        arbitration.submitDeviceSample(deviceSample(5_300.0, t0 + 60_000), deviceSource, t0 + 60_000)

        val wires = arbitration.candidates().map { it.source.id.wire }
        assertEquals("口径对不齐 ⇒ 手机不参选", 1, wires.size)
        assertEquals("WEARABLE|huawei-watch|watch-1|steps", wires.single())
    }

    @Test
    fun `只有一源时不融合（退化成缺省策略）`() {
        val arbitration = AmbientStepArbitration(phoneSource, medianFuseRules())
        arbitration.recordPhoneSteps(-1) // 手机链不可用
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        val result = arbitration.submitDeviceSample(
            deviceSample(5_300.0, t0 + 60_000),
            deviceSource,
            t0 + 60_000,
        )

        val sample = requireNotNull(requireNotNull(result).sample)
        assertEquals("单源 ⇒ 就是那个源的值", 300.0, requireNotNull(sample.value), 1e-9)
        assertEquals("WEARABLE|huawei-watch|watch-1|steps", sample.sourceId)
    }

    // ————————————————————————— 绝不 0 冒充 —————————————————————————

    @Test
    fun `手机链不可用时绝不产出零`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(-1)
        arbitration.submitDeviceSample(deviceSample(5_000.0), deviceSource, t0)
        val result = arbitration.submitDeviceSample(
            deviceSample(5_300.0, t0 + 60_000),
            deviceSource,
            t0 + 60_000,
        )

        val sample = requireNotNull(requireNotNull(result).sample)
        assertEquals("值是手表的 300（不是手机那条链的 0）", 300.0, requireNotNull(sample.value), 1e-9)
    }

    @Test
    fun `设备没报值时不产出任何样本`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(120)
        val result = arbitration.submitDeviceSample(deviceSample(null), deviceSource, t0)
        // ⚠ 设备没报值 ⇒ 不提交候选 ⇒ 没有出口（**绝不 0 冒充**）
        assertEquals(null, result)
    }

    @Test
    fun `认不出来源时不参与仲裁`() {
        val arbitration = AmbientStepArbitration(phoneSource, fallbackRules())
        arbitration.recordPhoneSteps(120)
        val result = arbitration.submitDeviceSample(deviceSample(5_000.0), null, t0)
        assertEquals(null, result)
    }

    // ————————————————————————— 规则跟着设置走 —————————————————————————

    @Test
    fun `常态链不冻结源（否则融合永远不发生）`() {
        val rules = fallbackRules()
        assertEquals(
            "常态链的步数不冻结源",
            false,
            rules.getValue(MetricClass.STEPS).freezeOnFirstValid,
        )
        // ⚠ 其余指标**一条都不动**（爬升缺省就是冻结 ⇒ 仍是冻结）
        assertEquals(
            true,
            rules.getValue(MetricClass.ASCENT).freezeOnFirstValid,
        )
        assertEquals(
            false,
            rules.getValue(MetricClass.HEART_RATE).freezeOnFirstValid,
        )
    }
}
