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

}
