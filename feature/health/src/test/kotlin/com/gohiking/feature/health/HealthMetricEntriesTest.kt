package com.gohiking.feature.health

import com.gohiking.core.data.repository.HealthConnection
import com.gohiking.core.data.repository.HealthSnapshot
import com.gohiking.core.wearable.arbitration.DataSourceId
import com.gohiking.core.wearable.arbitration.MetricClass
import com.gohiking.core.wearable.arbitration.SampleSource
import com.gohiking.core.wearable.arbitration.SourceKind
import com.gohiking.core.wearable.domain.DeviceConnectionState
import com.gohiking.core.wearable.domain.HealthCapability
import com.gohiking.core.wearable.domain.HealthSample
import com.gohiking.core.wearable.domain.SampleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 健康页指标组装纯函数单测（`F-WEAR-36` / 页面 `P-25`）。
 *
 * 覆盖四条红线：
 * 1. **指标全集**：13 项一个不少，顺序与 `MetricClass.entries` 一致（少一项 = 用户以为设备不支持）；
 * 2. **非 READY ⇒ 全部 null**：断链后的冻结值绝不能显示（PRD §9.0.4）；
 * 3. **READY + 快照**：心率有值且来源名正确（来源与落库口径同源）；
 * 4. **步数只来自样本流**，且带来源名（快照里没有步数）。
 */
class HealthMetricEntriesTest {

    private val display = MetricDisplay(
        heartRateUnit = "bpm",
        spo2Unit = "%",
        batteryUnit = "%",
        stepsUnit = "steps",
        heartRateSource = "HUAWEI WATCH GT 3 Pro",
        spo2Source = "HUAWEI WATCH GT 3 Pro",
        batterySource = "HUAWEI WATCH GT 3 Pro",
        stepsSource = "本机计步器",
    )

    private fun readyConnection() = HealthConnection(DeviceConnectionState.READY)

    private fun deviceSource(): SampleSource = SampleSource(
        sourceId = DataSourceId(
            kind = SourceKind.WEARABLE,
            vendorId = "huawei-watch",
            deviceId = "dev-1",
            channel = "heart-rate",
        ).wire,
        sourceName = "HUAWEI WATCH GT 3 Pro",
    )

    private fun stepsSample(value: Double = 1234.0): HealthSample = HealthSample(
        capability = HealthCapability.STEPS,
        value = value,
        measuredAtMs = 1_000L,
        receivedAtMs = 1_100L,
        origin = SampleOrigin.DEVICE_STREAM,
        sourceId = DataSourceId(
            kind = SourceKind.PHONE_SENSOR,
            vendorId = "phone",
            deviceId = null,
            channel = "step-counter",
        ).wire,
        sourceName = "本机计步器",
    )

    @Test
    fun entries_coverAllMetricsInMetricClassOrder() {
        val entries = buildWearMetricEntries(
            connection = HealthConnection(DeviceConnectionState.IDLE),
            snapshot = HealthSnapshot(),
            latestSamples = emptyMap(),
            display = display,
        )

        // ⚠ 指标全集 **15 项**（D-118：新增「活动距离 / 活动卡路里」⇒ 13 → 15）
        assertEquals("必须覆盖指标全集 15 项", MetricClass.entries.size, entries.size)
        assertEquals(MetricClass.entries.size, entries.size)
        assertEquals(
            "条目顺序必须与 MetricClass.entries（= PRD 表格顺序）一致",
            MetricClass.entries.toList(),
            entries.map { it.metric },
        )
    }

    @Test
    fun notReady_nullsEveryDeviceValueEvenWhenSnapshotIsStale() {
        // 断链后快照仍留着最后一个值（实现如此）——这正是「冻结值」，绝不能显示
        val staleSnapshot = HealthSnapshot(
            heartRateBpm = 72.0,
            spo2Percent = 98.0,
            batteryPercent = 80,
            heartRateSource = deviceSource(),
            spo2Source = deviceSource(),
            batterySource = deviceSource(),
        )
        val notReadyStates = listOf(
            DeviceConnectionState.IDLE,
            DeviceConnectionState.CONNECTING,
            DeviceConnectionState.SYNCING_CLOCK,
            DeviceConnectionState.RECONNECTING,
            DeviceConnectionState.UNAVAILABLE,
        )
        notReadyStates.forEach { state ->
            val entries = buildWearMetricEntries(
                connection = HealthConnection(state),
                snapshot = staleSnapshot,
                latestSamples = mapOf(HealthCapability.STEPS to stepsSample()),
                display = display,
            )
            assertTrue(
                "非 READY（$state）时所有值必须为 null，实际：${entries.map { it.metric to it.value }}",
                entries.all { it.value == null },
            )
            assertTrue(
                "没有值就不该有来源（来源描述的是「这个数哪来的」）",
                entries.all { it.source == null },
            )
        }
    }

    @Test
    fun ready_heartRateCarriesValueUnitAndDeviceSource() {
        val entries = buildWearMetricEntries(
            connection = readyConnection(),
            snapshot = HealthSnapshot(
                heartRateBpm = 72.6, // 取整显示 73，不把小数丢给用户
                heartRateSource = deviceSource(),
            ),
            latestSamples = emptyMap(),
            display = display,
        )
        val heartRate = entries.single { it.metric == MetricClass.HEART_RATE }

        assertEquals("73", heartRate.value)
        assertEquals("bpm", heartRate.unit)
        assertEquals("HUAWEI WATCH GT 3 Pro", heartRate.source)
        assertTrue(heartRate.hasData)
    }

    @Test
    fun ready_untrackedMetricsStayNullAndCarryNoSource() {
        val entries = buildWearMetricEntries(
            connection = readyConnection(),
            snapshot = HealthSnapshot(heartRateBpm = 72.0, heartRateSource = deviceSource()),
            latestSamples = emptyMap(),
            display = display,
        )
        // 当前没有数据来源的 9 项：绝不编造数值（温度 36.5 / 气压 1013 这类假数比空白更有害）
        val noSourceMetrics = listOf(
            MetricClass.TEMPERATURE,
            MetricClass.STRESS,
            MetricClass.SLEEP,
            MetricClass.DEVICE_INFO,
            MetricClass.PRESSURE,
            MetricClass.ALTITUDE,
            MetricClass.ASCENT,
            MetricClass.STEPS,
            MetricClass.PACE,
            MetricClass.SPEED,
        )
        noSourceMetrics.forEach { metric ->
            val entry = entries.single { it.metric == metric }
            assertNull("$metric 当前无数据来源，必须为 null", entry.value)
            assertNull("$metric 没有值就不该显示来源", entry.source)
        }
    }

    @Test
    fun ready_stepsComeOnlyFromSampleStreamAndCarrySourceName() {
        // 没有样本 ⇒ 步数「无数据」（快照里本来就没有步数字段，不允许从别处猜）
        val withoutSample = buildWearMetricEntries(
            connection = readyConnection(),
            snapshot = HealthSnapshot(),
            latestSamples = emptyMap(),
            display = display,
        ).single { it.metric == MetricClass.STEPS }
        assertNull(withoutSample.value)

        val withSample = buildWearMetricEntries(
            connection = readyConnection(),
            snapshot = HealthSnapshot(),
            latestSamples = mapOf(HealthCapability.STEPS to stepsSample(1234.0)),
            display = display,
        ).single { it.metric == MetricClass.STEPS }

        assertEquals("1234", withSample.value)
        assertEquals("steps", withSample.unit)
        assertEquals("本机计步器", withSample.source)
    }

    @Test
    fun ready_batteryUsesSnapshotIntAndPercentUnit() {
        val battery = buildWearMetricEntries(
            connection = readyConnection(),
            snapshot = HealthSnapshot(batteryPercent = 80, batterySource = deviceSource()),
            latestSamples = emptyMap(),
            display = display,
        ).single { it.metric == MetricClass.BATTERY }

        assertEquals("80", battery.value)
        assertEquals("%", battery.unit)
        assertEquals("HUAWEI WATCH GT 3 Pro", battery.source)
    }
}
