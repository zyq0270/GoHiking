package com.gohiking.feature.settings

import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.resources.R as CoreR
import com.gohiking.core.wearable.arbitration.ArbitrationRule
import com.gohiking.core.wearable.arbitration.ArbitrationStrategy
import com.gohiking.core.wearable.arbitration.DefaultArbitrationRules
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import com.gohiking.core.wearable.domain.UNKNOWN_SOURCE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「数据仲裁」页的**纯逻辑**单测（PRD `F-WEAR-39` / `F-WEAR-41`）。
 *
 * 钉死三件容易写错的事：
 * 1. **掉线判定的档位表**覆盖了缺省规则表里的全部取值（否则界面会把缺省值显示成「自定义」）；
 * 2. **「当前生效源」**只认真值（未连接 / 无来源 ⇒ 不列，绝不写「未知来源」）；
 * 3. **「点亮屏幕」提示**只在「连上了却一条数据都没有」时出现（不制造噪音）。
 */
class WearArbitrationFormatTest {

    // ---------------------------------------------------------------- 掉线判定档位

    @Test
    fun debounce_presetCoversEveryDefaultValue() {
        // ⚠ 缺省规则表里的每个取值都必须**正好落在某个档位上**
        //   ⇒ 否则界面会把缺省值显示成「自定义」（用户以为自己改过，其实没改）。
        val defaults = DefaultArbitrationRules.rules.values.map { it.switchDebounceMs }.toSet()
        defaults.forEach { ms ->
            assertNotNull(
                "缺省掉线判定 $ms 不在任何档位里",
                WearArbitrationFormat.debouncePresetRes(ms),
            )
        }
    }

    @Test
    fun debounce_presetOptionsContainAllDefaults() {
        val defaults = DefaultArbitrationRules.rules.values.map { it.switchDebounceMs }.toSet()
        assertTrue(
            "档位表没覆盖全部缺省值",
            WearArbitrationFormat.DEBOUNCE_OPTIONS.containsAll(defaults),
        )
    }

    @Test
    fun debounce_customValue_hasNoPreset() {
        // ⚠ 不在档位里的值 ⇒ **不硬凑**成最接近的档位（那是在替用户撒谎）。
        assertNull(WearArbitrationFormat.debouncePresetRes(45_000L))
        assertEquals(45, WearArbitrationFormat.debounceCustomSeconds(45_000L))
    }

    @Test
    fun debounce_neverExpires_hasNoSeconds() {
        assertNotNull(WearArbitrationFormat.debouncePresetRes(ArbitrationRule.NEVER_EXPIRES_MS))
        assertNull(WearArbitrationFormat.debounceCustomSeconds(ArbitrationRule.NEVER_EXPIRES_MS))
        assertNull(WearArbitrationFormat.debounceCustomSeconds(0L))
        assertNull(WearArbitrationFormat.debounceCustomSeconds(-1L))
    }

    // ---------------------------------------------------------------- 策略文案

    @Test
    fun strategy_eachStrategyHasItsOwnLabel() {
        // ⚠ 下拉里每个策略都要有**自己的**标签（重名 ⇒ 用户分不清选了哪个）
        val labels = ArbitrationStrategy.entries.map { WearArbitrationFormat.strategyLabelRes(it) }
        assertEquals("策略个数", ArbitrationStrategy.entries.size, labels.size)
        assertEquals("标签不能重名", labels.size, labels.toSet().size)
        labels.forEach { res ->
            assertTrue("标签资源 id 不能是 0", res != 0)
        }
    }

    @Test
    fun strategy_fusionStrategiesHaveTheirOwnLabels() {
        assertEquals(
            CoreR.string.wear_arb_strategy_median_fuse,
            WearArbitrationFormat.strategyLabelRes(ArbitrationStrategy.MEDIAN_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_max_fuse,
            WearArbitrationFormat.strategyLabelRes(ArbitrationStrategy.MAX_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_min_fuse,
            WearArbitrationFormat.strategyLabelRes(ArbitrationStrategy.MIN_FUSE),
        )
    }

    @Test
    fun strategy_fusionStrategiesHaveTheirOwnNote() {
        // ⚠ 三种融合策略都要**说清楚怎么合并**（尤其「取最大」是为「某个源不报数」准备的）
        assertEquals(
            CoreR.string.wear_arb_strategy_median_note,
            WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MEDIAN_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_max_note,
            WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MAX_FUSE),
        )
        assertEquals(
            CoreR.string.wear_arb_strategy_min_note,
            WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MIN_FUSE),
        )
        assertEquals(
            "三种说明文案不能重名",
            3,
            listOf(
                WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MEDIAN_FUSE),
                WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MAX_FUSE),
                WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.MIN_FUSE),
            ).toSet().size,
        )
    }

    @Test
    fun strategy_nonFusionStrategiesHaveNoNote() {
        // ⚠ 非融合策略**不显示**说明行（显示一句空解释比不显示更糟）
        assertNull(WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.FALLBACK))
        assertNull(WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.EXCLUSIVE))
        assertNull(WearArbitrationFormat.strategyNoteRes(ArbitrationStrategy.PER_DEVICE))
    }

    // ---------------------------------------------------------------- 当前生效源

    private fun sample(
        capability: HealthCapability,
        sourceId: String,
        sourceName: String? = null,
        receivedAtMs: Long = 0L,
    ) = HealthSample(
        capability = capability,
        value = 1.0,
        measuredAtMs = receivedAtMs,
        receivedAtMs = receivedAtMs,
        origin = SampleOrigin.DEVICE_STREAM,
        sourceId = sourceId,
        sourceName = sourceName,
    )

    @Test
    fun sources_notReady_isEmpty() {
        // ⚠ 未连接 / 断链时设备侧的值都不可信 ⇒ 来源同样不可信 ⇒ 一起清空。
        val sources = collectCurrentSources(
            state = DeviceConnectionState.IDLE,
            snapshot = HealthSnapshot(heartRateBpm = 72.0),
            history = mapOf(
                HealthCapability.HEART_RATE to listOf(sample(HealthCapability.HEART_RATE, "WEARABLE|v|w1|heart-rate")),
            ),
        )
        assertTrue(sources.isEmpty())
    }

    @Test
    fun sources_snapshotProvidesHeartRateSpo2Battery() {
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(
                heartRateBpm = 72.0,
                heartRateSource = SampleSource("WEARABLE|huawei|w1|heart-rate", "HUAWEI WATCH"),
                spo2Percent = 97.0,
                spo2Source = SampleSource("WEARABLE|huawei|w1|spo2", "HUAWEI WATCH"),
                batteryPercent = 80,
                batterySource = SampleSource("WEARABLE|huawei|w1|battery", "HUAWEI WATCH"),
            ),
            history = emptyMap(),
        )
        assertEquals("HUAWEI WATCH", sources[MetricClass.HEART_RATE]?.sourceName)
        assertEquals("HUAWEI WATCH", sources[MetricClass.SPO2]?.sourceName)
        assertEquals("HUAWEI WATCH", sources[MetricClass.BATTERY]?.sourceName)
    }

    @Test
    fun sources_historyUsesLatestSample() {
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(),
            history = mapOf(
                HealthCapability.STEPS to listOf(
                    sample(HealthCapability.STEPS, "WEARABLE|v|w1|steps", "旧设备", receivedAtMs = 100L),
                    sample(HealthCapability.STEPS, "WEARABLE|v|w2|steps", "新设备", receivedAtMs = 200L),
                ),
            ),
        )
        assertEquals("新设备", sources[MetricClass.STEPS]?.sourceName)
    }

    @Test
    fun sources_unknownSourceId_isNotListed() {
        // ⚠ 没有来源的样本 ⇒ **不列**（绝不写「未知来源」这种断言）。
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(),
            history = mapOf(
                HealthCapability.STEPS to listOf(sample(HealthCapability.STEPS, UNKNOWN_SOURCE_ID)),
            ),
        )
        assertTrue(sources.isEmpty())
    }

    @Test
    fun sources_snapshotWinsOverHistory() {
        // ⚠ 快照才是「此刻生效的那个源」⇒ 覆盖样本流里的旧来源。
        val sources = collectCurrentSources(
            state = DeviceConnectionState.READY,
            snapshot = HealthSnapshot(
                heartRateBpm = 72.0,
                heartRateSource = SampleSource("WEARABLE|v|w2|heart-rate", "新设备"),
            ),
            history = mapOf(
                HealthCapability.HEART_RATE to listOf(
                    sample(HealthCapability.HEART_RATE, "WEARABLE|v|w1|heart-rate", "旧设备", receivedAtMs = 100L),
                ),
            ),
        )
        assertEquals("新设备", sources[MetricClass.HEART_RATE]?.sourceName)
    }

    // ---------------------------------------------------------------- 点亮屏幕提示

    private fun connection(state: DeviceConnectionState) = HealthConnection(state = state)

    @Test
    fun wakeUp_connectedButNoData_showsHint() {
        assertTrue(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = listOf(HealthCapability.HEART_RATE),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_hasData_doesNotShowHint() {
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(heartRateBpm = 72.0),
                history = emptyMap(),
                capabilities = listOf(HealthCapability.HEART_RATE),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_hasSample_doesNotShowHint() {
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = mapOf(
                    HealthCapability.STEPS to listOf(sample(HealthCapability.STEPS, "WEARABLE|v|w1|steps")),
                ),
                capabilities = listOf(HealthCapability.STEPS),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_notConnected_doesNotShowHint() {
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.IDLE),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = listOf(HealthCapability.HEART_RATE),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_noSupportedMetric_doesNotShowHint() {
        // ⚠ 这台设备一项指标都不支持 ⇒ 「可用指标」那块已经说清楚了 ⇒ 不要再提示点亮屏幕。
        assertFalse(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = emptyList(),
                claimed = emptySet(),
            ),
        )
    }

    @Test
    fun wakeUp_claimedOnly_stillShowsHint() {
        // ⚠ **表息屏** ⇒ 业务命令一条都不回包 ⇒ 「已验证的」必然是空的
        //   ⇒ 只靠「设备声称支持的」（官方位图 / 厂商档案）也要把提示顶出来。
        assertTrue(
            wakeUpHintNeeded(
                connection = connection(DeviceConnectionState.READY),
                snapshot = HealthSnapshot(),
                history = emptyMap(),
                capabilities = emptyList(),
                claimed = setOf(HealthCapability.HEART_RATE),
            ),
        )
    }
}
