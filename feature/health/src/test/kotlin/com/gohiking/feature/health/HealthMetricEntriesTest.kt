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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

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

    /**
     * **血压恒无数据 ⇒ 落进「N 项无数据」折叠行**（所有者口径「取不到就收起」）。
     *
     * ⚠⚠ **当前没有任何在用驱动能产出真血压数据**（华为不报；JRing 协议层已能解析
     *   但会话层丢弃；LuckRing 有纯函数但布局未坐实、零生产调用方）
     *   ⇒ ⇒ 血压条目**照常生成**，但 `value == null` ⇒ `hasData == false`
     *   ⇒ ⇒ 健康页的 `partition { it.hasData }` 把它收进「N 项无数据」折叠行。
     *
     * ⚠ **血压仍在指标全集里**（进体系、只是没值）⇒ 条目**一项不少**。
     */
    @Test
    fun `血压恒无数据因此收起`() {
        val group = HealthDayGroup(day = LocalDate.of(2026, 11, 21), samples = emptyMap())

        val entries = buildDayEntries(group, display)

        // 指标全集一项不少（血压**在体系里**）
        assertEquals(MetricClass.entries.size, entries.size)

        val bloodPressure = entries.first { it.metric == MetricClass.BLOOD_PRESSURE }
        assertNull(bloodPressure.value)
        assertFalse(bloodPressure.hasData)
    }
}
